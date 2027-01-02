import CoreGraphics
import OpenCineAppKitApple
import OpenCineApple
import OpenCineStreaming
import UIKit

/// Live streaming's host values: the keychain service, the route (`liveStreamRoute`), the live
/// picture's size and the clean picture tap fed from `publishNativeFrame`. Nothing here sends a
/// camera command.
extension NativeAppModel {
    func makeLiveStream() -> LiveStreamCoordinator {
        var host = LiveStreamHost(
            keychainService: "com.opencapture.openzcine.live-stream",
            route: { [weak self] in self?.liveStreamRoute },
            source: { [weak self] in self?.liveStreamSource },
            attachPicture: { [weak self] tap in self?.attachLiveStreamTap(tap) },
            microphoneAccess: { [weak self] in
                guard let self else { return false }
                return await self.authorizeLiveStreamPicture {
                    self.voiceControl.disarm()
                    return await LiveStreamHost.systemMicrophoneAccess()
                }
            })
        // The picture owner includes the HDMI generation and the actual camera session.
        var selected: (owner: NativePictureOwner, id: String)?
        host.sourceID = { [weak self] in
            guard let owner = self?.liveStreamOwner else {
                selected = nil
                return nil
            }
            if let selected, owner.matches(selected.owner) { return selected.id }
            let id = UUID().uuidString
            selected = (owner, id)
            return id
        }
        return LiveStreamCoordinator(host: host)
    }

    /// One Go live, including time spent waiting for microphone permission. A replacement
    /// session can have exactly the same route, dimensions and camera name.
    @MainActor final class LiveStreamPicture {
        typealias Submit = @MainActor (CGImage, MonitorImageEffects) -> Void
        let owner: NativePictureOwner
        fileprivate var submit: Submit?

        init(owner: NativePictureOwner) { self.owner = owner }
    }

    func authorizeLiveStreamPicture(request: @MainActor () async -> Bool) async -> Bool {
        guard let owner = liveStreamOwner else { return false }
        let pending = LiveStreamPicture(owner: owner)
        liveStreamPicture = pending
        let granted = await request()
        guard liveStreamPicture === pending else { return false }
        guard !Task.isCancelled, granted, owner.matches(liveStreamOwner) else {
            liveStreamPicture = nil
            return false
        }
        return true
    }

    private func attachLiveStreamTap(_ tap: MonitorCleanPictureTap?) {
        guard let tap else {
            liveStreamPicture = nil
            return
        }
        attachLiveStreamPicture { image, effects in
            tap.submit(image, effects: effects, timeNs: nil)
        }
    }

    func attachLiveStreamPicture(_ submit: @escaping LiveStreamPicture.Submit) {
        guard let binding = liveStreamPicture, binding.owner.matches(liveStreamOwner) else {
            return
        }
        binding.submit = submit
    }

    func endLiveStream() {
        liveStreamPicture = nil
        liveStream?.stop()
    }

    func submitLiveStreamPicture(_ clean: UIImage, owner: NativePictureOwner) {
        guard let binding = liveStreamPicture, let submit = binding.submit else { return }
        guard owner.matches(binding.owner), owner.matches(liveStreamOwner) else {
            endLiveStream()
            return
        }
        if let picture = clean.cgImage { submit(picture, liveStreamEffects) }
    }

    /// The picture as it arrives: the live view JPEG (up to 1024x768) or the capture card's frame.
    /// Neither states a rate.
    var liveStreamSource: StreamSourceFormat? {
        guard liveStreamRoute != nil, nativeInspectorFrame != nil else { return nil }
        return streamSourceFormat
    }

    /// The monitor's look for the clean picture: its LUT when the LUT tool is on, with the signal
    /// mapping the LUT reads. The tap ignores every assist.
    var liveStreamEffects: MonitorImageEffects {
        var effects = MonitorImageEffects()
        let mapping = exposureSignalMapping
        effects.transfer = mapping.curve.monitorTransfer
        effects.clipByte = mapping.clipByte
        if let armed = armedLUT(
            selection: liveLUTSelection(visibleTools: renderedLiveAssistTools),
            exposure: lutInputExposure(mapping: exposureSignalMapping))
        {
            let packed = Self.packedForRenderer(armed)
            effects.lutDimension = packed.size
            effects.lutRGBA = packed.rgba
        }
        return effects
    }
}
