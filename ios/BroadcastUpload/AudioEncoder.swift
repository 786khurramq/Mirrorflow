import Foundation
import AVFoundation
import CoreMedia

/// Encodes ReplayKit app audio (.audioApp) to AAC-LC for the receiver. ReplayKit can deliver big-endian
/// 16-bit PCM, so samples are byte-swapped to native order before conversion.
final class AudioEncoder {
    var onConfig: ((_ sampleRate: Int, _ channels: Int, _ asc: Data) -> Void)?
    var onFrame: ((_ data: Data, _ ptsUs: Int64) -> Void)?

    private var converter: AVAudioConverter?
    private var inFormat: AVAudioFormat?
    private var outFormat: AVAudioFormat?
    private var swap = false

    func encode(_ sample: CMSampleBuffer) {
        guard let desc = CMSampleBufferGetFormatDescription(sample),
              let asbdPtr = CMAudioFormatDescriptionGetStreamBasicDescription(desc) else { return }
        var asbd = asbdPtr.pointee
        let bigEndian = asbd.mFormatFlags & kAudioFormatFlagIsBigEndian != 0
        if bigEndian { asbd.mFormatFlags &= ~kAudioFormatFlagIsBigEndian }
        if inFormat == nil || inFormat!.sampleRate != asbd.mSampleRate || inFormat!.channelCount != asbd.mChannelsPerFrame || swap != bigEndian {
            guard setup(&asbd, bigEndian: bigEndian) else { return }
        }
        guard let converter, let inFormat, let outFormat else { return }

        let frames = AVAudioFrameCount(CMSampleBufferGetNumSamples(sample))
        guard frames > 0, let pcm = AVAudioPCMBuffer(pcmFormat: inFormat, frameCapacity: frames) else { return }
        pcm.frameLength = frames
        guard CMSampleBufferCopyPCMDataIntoAudioBufferList(sample, at: 0, frameCount: Int32(frames), into: pcm.mutableAudioBufferList) == noErr else { return }
        if swap, inFormat.commonFormat == .pcmFormatInt16 {
            let abl = UnsafeMutableAudioBufferListPointer(pcm.mutableAudioBufferList)
            for buf in abl {
                guard let data = buf.mData else { continue }
                let p = data.assumingMemoryBound(to: UInt16.self)
                for i in 0..<Int(buf.mDataByteSize) / 2 { p[i] = p[i].byteSwapped }
            }
        }

        let ptsUs = Int64(CMTimeGetSeconds(CMSampleBufferGetPresentationTimeStamp(sample)) * 1_000_000)
        var fed = false
        while true {
            let out = AVAudioCompressedBuffer(format: outFormat, packetCapacity: 8, maximumPacketSize: max(converter.maximumOutputPacketSize, 1536))
            var error: NSError?
            let status = converter.convert(to: out, error: &error) { _, inputStatus in
                if fed { inputStatus.pointee = .noDataNow; return nil }
                fed = true; inputStatus.pointee = .haveData; return pcm
            }
            if status == .error { return }
            for i in 0..<Int(out.packetCount) {
                guard let d = out.packetDescriptions?[i] else { continue }
                let bytes = Data(bytes: out.data.advanced(by: Int(d.mStartOffset)), count: Int(d.mDataByteSize))
                onFrame?(bytes, ptsUs)
            }
            if status != .haveData { break }
        }
    }

    private func setup(_ asbd: inout AudioStreamBasicDescription, bigEndian: Bool) -> Bool {
        guard let input = AVAudioFormat(streamDescription: &asbd) else { return false }
        let rate = asbd.mSampleRate
        let channels = min(2, max(1, Int(asbd.mChannelsPerFrame)))
        var outDesc = AudioStreamBasicDescription(mSampleRate: rate, mFormatID: kAudioFormatMPEG4AAC, mFormatFlags: UInt32(MPEG4ObjectID.AAC_LC.rawValue),
                                                  mBytesPerPacket: 0, mFramesPerPacket: 1024, mBytesPerFrame: 0,
                                                  mChannelsPerFrame: UInt32(channels), mBitsPerChannel: 0, mReserved: 0)
        guard let output = AVAudioFormat(streamDescription: &outDesc), let conv = AVAudioConverter(from: input, to: output) else { return false }
        conv.bitRate = 128_000
        conv.downmix = true
        converter = conv; inFormat = input; outFormat = output; swap = bigEndian
        onConfig?(Int(rate), channels, Self.audioSpecificConfig(sampleRate: Int(rate), channels: channels))
        return true
    }

    /// AAC-LC AudioSpecificConfig (ISO 14496-3): 5 bits object type, 4 bits frequency index, 4 bits channels.
    static func audioSpecificConfig(sampleRate: Int, channels: Int) -> Data {
        let rates = [96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350]
        let idx = UInt8(rates.firstIndex(of: sampleRate) ?? 3)
        let objectType: UInt8 = 2
        return Data([objectType << 3 | idx >> 1, (idx & 1) << 7 | UInt8(channels) << 3])
    }
}
