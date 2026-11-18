import Foundation
import VideoToolbox
import CoreMedia
import CoreVideo

/// Hardware H.264 encoding of ReplayKit frames with VideoToolbox, tuned for real-time, low-latency streaming.
/// Frames are scaled with VTPixelTransferSession to fit the receiver's limits (keeps memory well under the
/// extension's ~50 MB cap) and emitted as Annex-B access units.
final class VideoEncoder {
    struct Limits { var maxLong: Int; var maxShort: Int; var fps: Int; var bitrate: Int; var minBitrate: Int; var maxBitrate: Int }

    var onConfig: ((_ csd: Data, _ width: Int, _ height: Int) -> Void)?
    var onFrame: ((_ data: Data, _ ptsUs: Int64, _ key: Bool) -> Void)?

    private let limits: Limits
    private var session: VTCompressionSession?
    private var transfer: VTPixelTransferSession?
    private var pool: CVPixelBufferPool?
    private(set) var width = 0
    private(set) var height = 0
    private var sourceSize = (0, 0)
    private var landscape = false
    private var lastCsd = Data()
    private var forceKey = true
    private(set) var bitrate: Int
    private let lock = NSLock()

    init(limits: Limits) {
        self.limits = limits
        self.bitrate = limits.bitrate
    }

    deinit { invalidate() }

    func requestKeyframe() { lock.lock(); forceKey = true; lock.unlock() }

    func setBitrate(_ b: Int) {
        let nb = max(limits.minBitrate, min(limits.maxBitrate, b))
        guard nb != bitrate, let s = session else { return }
        bitrate = nb
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_AverageBitRate, value: nb as CFNumber)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_DataRateLimits, value: [nb / 8 * 3 / 2, 1] as CFArray)
    }

    /// [displayLandscape]: whether the picture is landscape *as shown on the TV* (after rotation).
    func encode(_ source: CVPixelBuffer, pts: CMTime, displayLandscape: Bool) {
        let sw = CVPixelBufferGetWidth(source), sh = CVPixelBufferGetHeight(source)
        if session == nil || sourceSize != (sw, sh) || landscape != displayLandscape {
            setup(sourceWidth: sw, sourceHeight: sh, displayLandscape: displayLandscape)
        }
        guard let session, let transfer, let pool else { return }
        var scaled: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(nil, pool, &scaled)
        guard let scaled, VTPixelTransferSessionTransferImage(transfer, from: source, to: scaled) == noErr else { return }

        lock.lock(); let key = forceKey; forceKey = false; lock.unlock()
        let props: CFDictionary? = key ? [kVTEncodeFrameOptionKey_ForceKeyFrame: kCFBooleanTrue] as CFDictionary : nil
        VTCompressionSessionEncodeFrame(session, imageBuffer: scaled, presentationTimeStamp: pts, duration: .invalid,
                                        frameProperties: props, infoFlagsOut: nil) { [weak self] status, _, sample in
            guard status == noErr, let sample, let self else { return }
            self.emit(sample)
        }
    }

    private func setup(sourceWidth sw: Int, sourceHeight sh: Int, displayLandscape: Bool) {
        invalidate()
        sourceSize = (sw, sh); landscape = displayLandscape
        // Fit the frame into the TV's box. ReplayKit buffers stay portrait when the phone rotates, so the box is
        // transposed when the picture will be rotated on the TV.
        let long = max(sw, sh), short = min(sw, sh)
        let (capLong, capShort) = displayLandscape ? (limits.maxLong, limits.maxShort) : (limits.maxShort, limits.maxLong)
        let scale = min(1.0, Double(capLong) / Double(long), Double(capShort) / Double(max(short, 1)))
        func align(_ v: Double) -> Int { max(64, Int(v) / 16 * 16) }
        width = align(Double(sw) * scale); height = align(Double(sh) * scale)

        let attrs: [CFString: Any] = [
            kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange,
            kCVPixelBufferWidthKey: width, kCVPixelBufferHeightKey: height,
            kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary,
        ]
        CVPixelBufferPoolCreate(nil, [kCVPixelBufferPoolMinimumBufferCountKey: 3] as CFDictionary, attrs as CFDictionary, &pool)
        VTPixelTransferSessionCreate(allocator: nil, pixelTransferSessionOut: &transfer)
        if let transfer { VTSessionSetProperty(transfer, key: kVTPixelTransferPropertyKey_ScalingMode, value: kVTScalingMode_Normal) }

        var s: VTCompressionSession?
        let spec = [kVTVideoEncoderSpecification_EnableHardwareAcceleratedVideoEncoder: kCFBooleanTrue] as CFDictionary
        guard VTCompressionSessionCreate(allocator: nil, width: Int32(width), height: Int32(height), codecType: kCMVideoCodecType_H264,
                                         encoderSpecification: spec, imageBufferAttributes: nil, compressedDataAllocator: nil,
                                         outputCallback: nil, refcon: nil, compressionSessionOut: &s) == noErr, let s else { return }
        func set(_ k: CFString, _ v: CFTypeRef) { VTSessionSetProperty(s, key: k, value: v) }
        set(kVTCompressionPropertyKey_RealTime, kCFBooleanTrue)
        set(kVTCompressionPropertyKey_ProfileLevel, kVTProfileLevel_H264_High_AutoLevel)
        set(kVTCompressionPropertyKey_AllowFrameReordering, kCFBooleanFalse)
        set(kVTCompressionPropertyKey_ExpectedFrameRate, limits.fps as CFNumber)
        set(kVTCompressionPropertyKey_MaxKeyFrameInterval, (limits.fps * 2) as CFNumber)
        set(kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, 2 as CFNumber)
        set(kVTCompressionPropertyKey_AverageBitRate, bitrate as CFNumber)
        set(kVTCompressionPropertyKey_DataRateLimits, [bitrate / 8 * 3 / 2, 1] as CFArray)
        if #available(iOS 14.5, *) { set(kVTCompressionPropertyKey_PrioritizeEncodingSpeedOverQuality, kCFBooleanTrue) }
        VTCompressionSessionPrepareToEncodeFrames(s)
        session = s
        lastCsd = Data()
        requestKeyframe()
    }

    func invalidate() {
        if let session { VTCompressionSessionCompleteFrames(session, untilPresentationTimeStamp: .invalid); VTCompressionSessionInvalidate(session) }
        session = nil; transfer.map { VTPixelTransferSessionInvalidate($0) }; transfer = nil; pool = nil
    }

    private static let startCode = Data([0, 0, 0, 1])

    private func emit(_ sample: CMSampleBuffer) {
        let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[CFString: Any]]
        let key = !(attachments?.first?[kCMSampleAttachmentKey_NotSync] as? Bool ?? false)

        if key, let fmt = CMSampleBufferGetFormatDescription(sample) {
            var csd = Data()
            var count = 0
            CMVideoFormatDescriptionGetH264ParameterSetAtIndex(fmt, parameterSetIndex: 0, parameterSetPointerOut: nil, parameterSetSizeOut: nil, parameterSetCountOut: &count, nalUnitHeaderLengthOut: nil)
            for i in 0..<count {
                var ptr: UnsafePointer<UInt8>?; var size = 0
                if CMVideoFormatDescriptionGetH264ParameterSetAtIndex(fmt, parameterSetIndex: i, parameterSetPointerOut: &ptr, parameterSetSizeOut: &size, parameterSetCountOut: nil, nalUnitHeaderLengthOut: nil) == noErr, let ptr {
                    csd.append(Self.startCode); csd.append(ptr, count: size)
                }
            }
            if !csd.isEmpty && csd != lastCsd { lastCsd = csd; onConfig?(csd, width, height) }
        }

        // AVCC (4-byte big-endian lengths) -> Annex-B start codes.
        guard let block = CMSampleBufferGetDataBuffer(sample) else { return }
        var length = 0; var ptr: UnsafeMutablePointer<CChar>?
        guard CMBlockBufferGetDataPointer(block, atOffset: 0, lengthAtOffsetOut: nil, totalLengthOut: &length, dataPointerOut: &ptr) == noErr, let ptr else { return }
        var out = Data(capacity: length + 16)
        var offset = 0
        ptr.withMemoryRebound(to: UInt8.self, capacity: length) { bytes in
            while offset + 4 <= length {
                let nalLen = Int(bytes[offset]) << 24 | Int(bytes[offset + 1]) << 16 | Int(bytes[offset + 2]) << 8 | Int(bytes[offset + 3])
                offset += 4
                guard nalLen > 0, offset + nalLen <= length else { break }
                out.append(Self.startCode)
                out.append(bytes + offset, count: nalLen)
                offset += nalLen
            }
        }
        let pts = CMSampleBufferGetPresentationTimeStamp(sample)
        let ptsUs = pts.isValid ? Int64(CMTimeGetSeconds(pts) * 1_000_000) : 0
        onFrame?(out, ptsUs, key)
    }
}
