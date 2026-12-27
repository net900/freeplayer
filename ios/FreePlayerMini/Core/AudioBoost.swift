import AVFoundation
import AudioToolbox
import MediaToolbox

/// Live gain state shared with an `MTAudioProcessingTap` process callback.
final class AudioBoostBox {
    var gainDb: Int = 0
    var isFloat: Bool = true
    var tap: MTAudioProcessingTap?
}

/// Applies the Android-equivalent +4 dB / +8 dB playback gain to AVPlayer
/// items using a MediaToolbox audio processing tap. A single box per item lets
/// setting changes take effect without rebuilding the player item.
enum AudioBoostProcessor {
    private static let boxes = NSMapTable<AVPlayerItem, AudioBoostBox>.weakToStrongObjects()

    static func apply(to item: AVPlayerItem, gainDb: Int) {
        guard gainDb > 0 else {
            remove(from: item)
            return
        }
        if let existing = boxes.object(forKey: item) {
            existing.gainDb = gainDb
            return
        }
        let tracks = item.asset.tracks(withMediaType: .audio)
        guard let track = tracks.first else { return }
        let box = AudioBoostBox()
        box.gainDb = gainDb
        let clientInfo = Unmanaged.passRetained(box).toOpaque()
        var callbacks = MTAudioProcessingTapCallbacks(
            version: kMTAudioProcessingTapCallbacksVersion_0,
            clientInfo: clientInfo,
            init: { _, info, storageOut in
                storageOut.pointee = info
            },
            finalize: { tap in
                let storage = MTAudioProcessingTapGetStorage(tap)
                Unmanaged<AudioBoostBox>.fromOpaque(storage).release()
            },
            prepare: { tap, _, format in
                let storage = MTAudioProcessingTapGetStorage(tap)
                let box = Unmanaged<AudioBoostBox>.fromOpaque(storage).takeUnretainedValue()
                let f = format.pointee
                box.isFloat = f.mFormatID == kAudioFormatLinearPCM
                    && (f.mFormatFlags & kAudioFormatFlagIsFloat) != 0
                    && f.mBitsPerChannel == 32
            },
            unprepare: { _ in },
            process: { tap, frames, _, bufferList, framesOut, flagsOut in
                let storage = MTAudioProcessingTapGetStorage(tap)
                let box = Unmanaged<AudioBoostBox>.fromOpaque(storage).takeUnretainedValue()
                let status = MTAudioProcessingTapGetSourceAudio(
                    tap, frames, bufferList, flagsOut, nil, framesOut
                )
                guard status == noErr, box.isFloat, box.gainDb > 0 else { return }
                let gain = Float(pow(10.0, Double(box.gainDb) / 20.0))
                guard gain > 1.0001 else { return }
                let list = UnsafeMutableAudioBufferListPointer(bufferList)
                for buffer in list {
                    guard let data = buffer.mData else { continue }
                    let count = Int(buffer.mDataByteSize) / MemoryLayout<Float32>.size
                    guard count > 0 else { continue }
                    let samples = data.bindMemory(to: Float32.self, capacity: count)
                    for index in 0..<count {
                        let boosted = samples[index] * gain
                        samples[index] = max(-1, min(1, boosted))
                    }
                }
            }
        )
        var created: Unmanaged<MTAudioProcessingTap>?
        let status = MTAudioProcessingTapCreate(
            kCFAllocatorDefault, &callbacks,
            kMTAudioProcessingTapCreationFlag_PostEffects, &created
        )
        guard status == noErr, let created else {
            Unmanaged<AudioBoostBox>.fromOpaque(clientInfo).release()
            return
        }
        let tap = created.takeRetainedValue()
        box.tap = tap
        let parameters = AVMutableAudioMixInputParameters(track: track)
        parameters.audioTapProcessor = tap
        let mix = AVMutableAudioMix()
        mix.inputParameters = [parameters]
        boxes.setObject(box, forKey: item)
        item.audioMix = mix
    }

    static func remove(from item: AVPlayerItem) {
        boxes.removeObject(forKey: item)
        if item.audioMix != nil { item.audioMix = nil }
    }
}
