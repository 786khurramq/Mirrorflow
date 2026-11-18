import ReplayKit
import CoreMedia
import ImageIO

/// ReplayKit Broadcast Upload Extension: receives the system-wide screen (and app audio) while the user's
/// broadcast is running, encodes it on the device's hardware encoder and streams it over TLS to the
/// MirrorFlow receiver the app paired with. Starting/stopping is controlled by iOS (Control Center or the
/// broadcast picker); an app cannot start screen capture of other apps silently.
final class SampleHandler: RPBroadcastSampleHandler {
    private var connection: MFConnection?
    private var video: VideoEncoder?
    private let audio = AudioEncoder()
    private let work = DispatchQueue(label: "mirrorflow.broadcast", qos: .userInteractive)
    private var live = false
    private var audioEnabled = true
    private var rotation = 0
    private var lastVideoConfig: Data?
    private var lastAudioConfig: Data?
    private var lastFrameTime = CMTime.zero
    private var minFrameInterval = CMTime(value: 1, timescale: 60)
    private var lastSource: CVPixelBuffer?
    private var lastSourceAt = Date.distantPast
    private var idleTimer: DispatchSourceTimer?
    private var statsTimer: DispatchSourceTimer?
    private var sentBytes = 0, sentFrames = 0, droppedForCongestion = false, rtt = 0
    private var waitingForKey = false
    private var baselineRtt = -1, stableSecs = 0
    private var session: SharedStore.ActiveSession?

    // MARK: lifecycle

    override func broadcastStarted(withSetupInfo setupInfo: [String: NSObject]?) {
        guard let s = SharedStore.session else {
            return finish("Open MirrorFlow and connect to a TV first, then start the broadcast again.")
        }
        session = s
        let q = SharedStore.quality
        audioEnabled = q.audio
        let fps = min(q.frameRate, s.maxFps)
        minFrameInterval = CMTime(value: 1, timescale: CMTimeScale(fps))
        let short = min(q.shortSide, s.maxHeight)
        let maxBitrate = min(q.bitrate, s.maxBitrate)
        let enc = VideoEncoder(limits: .init(maxLong: min(short * 16 / 9, s.maxWidth), maxShort: short, fps: fps,
                                             bitrate: maxBitrate * 7 / 10, minBitrate: 1_500_000, maxBitrate: maxBitrate))
        // VideoToolbox calls back on its own thread; hop to our serial queue.
        enc.onConfig = { [weak self] csd, w, h in self?.work.async { self?.sendVideoConfig(csd: csd, width: w, height: h) } }
        enc.onFrame = { [weak self] data, pts, key in self?.work.async { self?.sendVideo(data, pts: pts, key: key) } }
        video = enc
        audio.onConfig = { [weak self] rate, ch, asc in
            guard let self else { return }
            let f = MF.audioConfig(sampleRate: rate, channels: ch, asc: asc)
            self.lastAudioConfig = f
            if self.live { self.connection?.sendRaw(f) }
        }
        audio.onFrame = { [weak self] data, pts in
            guard let self, self.live, self.audioEnabled, (self.connection?.pendingBytes ?? 0) < 400_000 else { return }
            self.connection?.sendRaw(MF.audioFrame(ptsUs: pts, data: data))
        }
        status("starting", "Connecting to \(s.receiverName)…")
        connect(s, attempt: 0)
        startTimers()
    }

    private func connect(_ s: SharedStore.ActiveSession, attempt: Int) {
        let c = MFConnection(host: s.host, port: s.port, name: s.receiverName, fingerprint: s.fingerprint)
        connection = c
        // Resume token (no prompt on the TV) first; a trusted device token works too if the session expired.
        let useTrusted = attempt > 0 && s.deviceToken != nil
        let auth: [String: Any] = useTrusted ? ["mode": "trusted", "deviceToken": s.deviceToken!] : ["mode": "resume", "resumeToken": s.resumeToken]
        c.onState = { [weak self] st in
            guard let self else { return }
            self.work.async {
                switch st {
                case .connected:
                    self.onWelcome(c)
                case .failed(let msg, let code):
                    self.live = false
                    if code == "expired" && attempt == 0 && s.deviceToken != nil { self.connect(s, attempt: 1); return }
                    if code == "expired" { return self.finish("The TV session expired. Open MirrorFlow, reconnect to \(s.receiverName), then start the broadcast again.") }
                    if code == "network" && attempt < 5 {
                        self.status("starting", "Reconnecting to \(s.receiverName)…")
                        self.work.asyncAfter(deadline: .now() + Double(1 << attempt) * 0.5) { self.connect(s, attempt: attempt + 1) }
                        return
                    }
                    self.finish(msg)
                case .awaitingApproval:
                    self.status("starting", "Accept the request on the TV")
                default: break
                }
            }
        }
        c.onMessage = { [weak self] msg in
            guard let self else { return }
            if msg["t"] as? String == "keyframe" { self.video?.requestKeyframe() }
        }
        c.onRtt = { [weak self] ms in self?.work.async { self?.rtt = ms } }
        c.start(hello: MF.hello(deviceId: SharedStore.deviceId, deviceName: SharedStore.deviceName, purpose: "mirror", auth: auth))
    }

    private func onWelcome(_ c: MFConnection) {
        if var s = session, let token = c.welcome?["resumeToken"] as? String {
            s.resumeToken = token; s.updated = Date(); SharedStore.session = s; session = s
        }
        let enc = video
        c.send(["t": "mirror.start", "width": enc?.width ?? 0, "height": enc?.height ?? 0, "fps": Int(minFrameInterval.timescale),
                "bitrate": enc?.bitrate ?? 0, "codec": 1, "audio": audioEnabled])
        if let v = lastVideoConfig { c.sendRaw(v) }
        if let a = lastAudioConfig { c.sendRaw(a) }
        live = true
        waitingForKey = true
        video?.requestKeyframe()
        status("live", "Mirroring to \(session?.receiverName ?? "TV")")
    }

    override func broadcastPaused() { status("live", "Paused") }
    override func broadcastResumed() { video?.requestKeyframe() }

    override func broadcastFinished() {
        work.sync {
            live = false
            connection?.send(["t": "mirror.stop"])
            connection?.cancel(reason: "Broadcast stopped")
            idleTimer?.cancel(); statsTimer?.cancel()
            video?.invalidate()
            status("stopped", "Broadcast ended")
        }
    }

    private func finish(_ message: String) {
        status("error", message)
        idleTimer?.cancel(); statsTimer?.cancel()
        finishBroadcastWithError(NSError(domain: "MirrorFlow", code: 1, userInfo: [NSLocalizedDescriptionKey: message]))
    }

    // MARK: samples

    override func processSampleBuffer(_ sampleBuffer: CMSampleBuffer, with type: RPSampleBufferType) {
        switch type {
        case .video:
            guard let pb = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
            let pts = CMSampleBufferGetPresentationTimeStamp(sampleBuffer)
            if CMTimeCompare(CMTimeSubtract(pts, lastFrameTime), minFrameInterval) < 0 { return } // frame-rate cap
            lastFrameTime = pts
            let orientation = (CMGetAttachment(sampleBuffer, key: RPVideoSampleOrientationKey as CFString, attachmentModeOut: nil) as? NSNumber)?.uint32Value ?? 1
            work.async { self.encode(pb, pts: pts, orientation: orientation) }
        case .audioApp:
            guard audioEnabled else { return }
            work.async { self.audio.encode(sampleBuffer) }
        case .audioMic:
            break // Microphone is never captured.
        @unknown default: break
        }
    }

    private func encode(_ pb: CVPixelBuffer, pts: CMTime, orientation: UInt32) {
        // EXIF/CGImagePropertyOrientation -> clockwise rotation the TV applies.
        let rot: Int
        switch CGImagePropertyOrientation(rawValue: orientation) ?? .up {
        case .right, .rightMirrored: rot = 90
        case .down, .downMirrored: rot = 180
        case .left, .leftMirrored: rot = 270
        default: rot = 0
        }
        if rot != rotation {
            rotation = rot
            video?.requestKeyframe()
            if let v = lastVideoConfigPayload { sendVideoConfig(csd: v.csd, width: v.w, height: v.h) }
        }
        let w = CVPixelBufferGetWidth(pb), h = CVPixelBufferGetHeight(pb)
        let displayLandscape = (w > h) != (rotation % 180 != 0)
        lastSource = pb; lastSourceAt = Date()
        video?.encode(pb, pts: pts, displayLandscape: displayLandscape)
    }

    private var lastVideoConfigPayload: (csd: Data, w: Int, h: Int)?

    private func sendVideoConfig(csd: Data, width: Int, height: Int) {
        lastVideoConfigPayload = (csd, width, height)
        let f = MF.videoConfig(codec: .h264, width: width, height: height, rotation: rotation, csd: csd)
        lastVideoConfig = f
        if live { connection?.sendRaw(f) }
    }

    /// Congestion control: if more than ~300 ms of video is queued in the socket, drop delta frames until the
    /// next key frame and lower the bitrate.
    private func sendVideo(_ data: Data, pts: Int64, key: Bool) {
        guard live, let c = connection, let enc = video else { return }
        let limit = max(200_000, enc.bitrate / 8 * 3 / 10)
        if waitingForKey && !key { return }
        if !key && c.pendingBytes + data.count > limit {
            waitingForKey = true; droppedForCongestion = true
            enc.requestKeyframe()
            return
        }
        waitingForKey = false
        if key, let cfg = lastVideoConfig { c.sendRaw(cfg) } // parameter sets ahead of every key frame
        c.sendRaw(MF.videoFrame(ptsUs: pts, key: key, data: data))
        sentBytes += data.count; sentFrames += 1
    }

    private func startTimers() {
        // ReplayKit stops delivering frames while the screen is static; re-encode the last frame so receivers
        // that join or ask for a key frame still get a picture.
        let idle = DispatchSource.makeTimerSource(queue: work)
        idle.schedule(deadline: .now() + 1, repeating: 0.5)
        idle.setEventHandler { [weak self] in
            guard let self, self.live, let pb = self.lastSource, Date().timeIntervalSince(self.lastSourceAt) > 0.5 else { return }
            let w = CVPixelBufferGetWidth(pb), h = CVPixelBufferGetHeight(pb)
            let now = CMClockGetTime(CMClockGetHostTimeClock())
            self.video?.encode(pb, pts: now, displayLandscape: (w > h) != (self.rotation % 180 != 0))
        }
        idle.resume(); idleTimer = idle

        let stats = DispatchSource.makeTimerSource(queue: work)
        stats.schedule(deadline: .now() + 1, repeating: 1)
        stats.setEventHandler { [weak self] in
            guard let self, let enc = self.video else { return }
            // AIMD bitrate: back off on congestion or rising RTT, creep up when clean.
            if self.rtt > 0 { self.baselineRtt = self.baselineRtt < 0 ? self.rtt : min(self.baselineRtt, self.rtt) }
            if self.droppedForCongestion || (self.baselineRtt > 0 && self.rtt > self.baselineRtt + 80) {
                enc.setBitrate(enc.bitrate * 7 / 10); self.stableSecs = 0
            } else {
                self.stableSecs += 1
                if self.stableSecs >= 4 { enc.setBitrate(enc.bitrate * 108 / 100); self.stableSecs = 2 }
            }
            self.droppedForCongestion = false
            if self.live {
                SharedStore.broadcast = .init(state: "live", message: "Mirroring to \(self.session?.receiverName ?? "TV")", width: enc.width, height: enc.height,
                                              fps: Double(self.sentFrames), kbps: self.sentBytes * 8 / 1000, rttMs: self.rtt, updated: Date())
            }
            self.sentBytes = 0; self.sentFrames = 0
        }
        stats.resume(); statsTimer = stats
    }

    private func status(_ state: String, _ message: String) {
        SharedStore.broadcast = .init(state: state, message: message, width: video?.width ?? 0, height: video?.height ?? 0, fps: 0, kbps: 0, rttMs: rtt, updated: Date())
    }
}
