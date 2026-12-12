import CoreImage
import OpenCineApple
import OpenZCineCore
import UIKit

// HDMI/UVC capture glue. The capture source itself (`UVCVideoSource`, its states and the
// format choice) lives in OpenCineCore's OpenCineApple and lends each frame as a
// `DecodedFrameLease`; this app keeps the operator copy and the render into `UIImage`.

/// A frame handed from a background renderer to the main actor.
///
/// `UIImage` is not formally `Sendable`. The instance inside is created off the main actor,
/// never read or mutated there again, and delivered exactly once — the same one-way transfer
/// `FrameDecoder.decode`'s `sending` return performs on the camera's own live-view path.
struct UVCFrameHandoff: @unchecked Sendable {
    let image: UIImage
}

/// Operator copy for the capture states OpenCineApple reports.
extension UVCVideoSourceState {
    /// Operator-facing one-liner. Deliberately says what to *do*, not what went wrong internally.
    var message: String {
        switch self {
        case .unsupportedDevice:
            "HDMI capture needs an iPad. iOS doesn't expose USB capture devices to apps."
        case .permissionDenied:
            "Allow camera access in Settings so the app can read the capture device."
        case .waitingForDevice:
            #if targetEnvironment(macCatalyst)
                "Choose the HDMI / USB input in Operator Setup > Link, and connect the camera output."
            #else
                "Connect the HDMI capture device and the camera's HDMI output."
            #endif
        case .starting:
            "Starting HDMI capture…"
        case .streaming(let deviceName, let format):
            format.map { "HDMI capture streaming from \(deviceName) at \($0)." }
                ?? localized("HDMI capture streaming from \(deviceName).")
        case .failed(let reason):
            reason
        }
    }

    /// Short form for a settings row, where `message` would wrap to three lines.
    var shortStatus: String {
        switch self {
        case .unsupportedDevice: localized("iPad only")
        case .permissionDenied: localized("No camera access")
        case .waitingForDevice: localized("Not connected")
        case .starting: localized("Starting…")
        case .streaming(let deviceName, let format):
            format.map { "\(deviceName) · \($0)" } ?? deviceName
        case .failed: localized("Failed")
        }
    }
}

/// Renders HDMI capture leases into the bitmaps the monitor's consumers expect.
///
/// ## Why frames become CGImage-backed `UIImage`s
///
/// The monitor's downstream consumers already assume a real bitmap: the scope tap in particular
/// hard-guards on `image.cgImage` (`LiveFrameProcessor.swift:176`) and silently produces nothing
/// without one. A `UIImage(ciImage:)` would render on screen and quietly kill every scope, so each
/// frame is rendered through a `CIContext` to a `CGImage`, the same shape the JPEG path produces.
///
/// ## Why the render is `LiveFrameDecoding`
///
/// The bitmap holds the camera's own R'G'B' code values, as the camera's JPEG live view does,
/// because every look, scope and exposure tool reads them as they are. A plain
/// `CIImage(cvPixelBuffer:)` is colour managed from the colour space the iPad's capture pipeline
/// writes onto the frame's IOSurface (BT.709 primaries, SMPTE 240M transfer), which re-encoded
/// the signal before the look saw it: code 128 showed as 138.5 through the dongle.
///
/// ## Capture calibration
///
/// Each frame decodes with OpenCine's HDMI capture correction (`CaptureCalibration.forDevice`),
/// which applies to every UVC capture device: the camera's YCbCr HDMI through a USB-C dongle loses
/// about 1.8 codes of positive Cb and Cr against in-camera recordings (negative chroma about
/// none), which desaturates flat log pictures most, and every dongle tried showed the same tint.
/// The measured per-channel Y'CbCr curves run on the code values inside the same render. The USB
/// identity `UVCVideoSource` reads from the device is passed along for the readout and for a
/// known-good exception, should a device ever measure clean.
///
/// ponytail: one GPU to CGImage render per frame. That is the honest cost of matching the existing
/// `liveFrameImage: UIImage?` contract, and it replaces a JPEG decode rather than adding to it. If
/// 1080p60 proves too heavy on hardware, the upgrade is to route the `CVPixelBuffer` straight into
/// `MetalFeedFrameBaker` and leave `liveFrameImage` for the scope tap alone.
///
/// Leases arrive as YCbCr carrying the matrix OpenCineApple decided (BT.709 for an HD signal
/// whose dongle reports none or the UVC class default); `CIImage(cvPixelBuffer:)` decodes with
/// that attachment, so this render is where the HDMI picture becomes RGB.
///
/// An actor so the render runs off the main actor, one frame at a time, inside the consumer's
/// serial loop. Frames the newest-wins stream drops are never rendered.
actor UVCFrameRenderer {
    /// Intermediates are never reused across frames here, so caching them only grows the
    /// working set on a path that already runs alongside the Metal feed baker's own context.
    private let renderContext = CIContext(options: [.cacheIntermediates: false])

    /// Renders `lease`, captured from `device`, and releases it, returning the capture buffer to
    /// its pool. Nil when the lease was already released or the render failed.
    func image(from lease: DecodedFrameLease, device: CaptureDeviceIdentity?) -> UVCFrameHandoff? {
        defer { lease.release() }
        let calibration = CaptureCalibration.forDevice(device)
        guard let pixelBuffer = lease.pixelBuffer,
            let rendered = autoreleasepool(invoking: {
                LiveFrameDecoding.cgImage(
                    pixelBuffer, context: renderContext, calibration: calibration)
            })
        else { return nil }
        return UVCFrameHandoff(image: UIImage(cgImage: rendered))
    }
}

// MARK: - HDMI pill (S10-013)

/// The HDMI pill on the monitor: whether the picture is HDMI, at a glance, since latency and
/// quality differ from the camera's own live view.
enum HDMIPillState: Equatable {
    case off, starting, on

    init(source: VideoSourceKind, capture: UVCVideoSourceState) {
        guard source == .hdmiCapture else {
            self = .off
            return
        }
        switch capture {
        case .streaming: self = .on
        case .starting: self = .starting
        case .unsupportedDevice, .permissionDenied, .waitingForDevice, .failed: self = .off
        }
    }

    var label: String {
        switch self {
        case .off: localized("OFF")
        case .starting: localized("STARTING")
        case .on: localized("ON")
        }
    }

    /// The pill shows while a capture device is attached, and while HDMI is the source so the
    /// operator can always switch back; otherwise it stays off the toolbar.
    static func isShown(supportedHardware: Bool, deviceAttached: Bool, source: VideoSourceKind)
        -> Bool
    {
        supportedHardware && (deviceAttached || source == .hdmiCapture)
    }
}

/// What a tap on the HDMI pill does: switch between the camera's live view and HDMI when the
/// session offers a source switch, else open the HDMI settings (a capture-only monitor has no
/// camera picture to switch to).
enum HDMIPillTap: Equatable {
    case switchTo(VideoSourceKind)
    case openSettings

    init(source: VideoSourceKind, canSwitch: Bool) {
        guard canSwitch else {
            self = .openSettings
            return
        }
        self = .switchTo(source == .hdmiCapture ? .cameraLiveView : .hdmiCapture)
    }
}

// MARK: - Signal loss (S10-017, S14-006)

extension UVCVideoSourceState {
    /// Operator copy while capture restarts after a live picture stopped.
    static let signalLostMessage =
        "HDMI signal lost. Restarting capture until it returns…"

    /// Whether `next` is capture coming back after a live picture stopped: a streaming source
    /// that restarts, and every restart after it until a frame arrives.
    static func isRecoveringSignal(
        previous: UVCVideoSourceState, next: UVCVideoSourceState, wasRecovering: Bool
    ) -> Bool {
        guard case .starting = next else { return false }
        return previous.isStreaming || wasRecovering
    }
}

// MARK: - Capture device and mode choice (S10-014)

extension UVCCaptureMode {
    /// The mode as the operator reads it: `1080p 59.94`, `2160p 30`, or the size for anything
    /// that is not a 16:9 broadcast size (`4096×2160 24`).
    var operatorLabel: String {
        let broadcast =
            [2160, 1080, 720].contains(height)
            && UVCCaptureFormatPolicy.isBroadcastShaped(
                width: width, height: height)
        let size = broadcast ? "\(height)p" : "\(width)×\(height)"
        let rate = (framesPerSecond * 100).rounded() / 100
        let rateText =
            rate == rate.rounded()
            ? "\(Int(rate))"
            : String(format: "%.2f", rate).replacingOccurrences(
                of: #"0$"#, with: "", options: .regularExpression)
        return "\(size) \(rateText)"
    }
}

/// The capture mode the operator chose for each capture device, remembered across launches.
/// No entry is Automatic: the capture source's own pick at the camera's frame rate.
struct HDMICaptureModeStore {
    static let key = "hdmi.capture.modes"
    let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) { self.defaults = defaults }

    /// The remembered mode for `deviceID`, nil for Automatic.
    func mode(for deviceID: String) -> UVCCaptureMode? {
        (defaults.dictionary(forKey: Self.key)?[deviceID] as? String)
            .flatMap(UVCCaptureMode.init(storageValue:))
    }

    /// Remembers `mode` for `deviceID`; nil returns the device to Automatic.
    func setMode(_ mode: UVCCaptureMode?, for deviceID: String) {
        var modes = defaults.dictionary(forKey: Self.key) ?? [:]
        modes[deviceID] = mode?.storageValue
        defaults.set(modes, forKey: Self.key)
    }
}

/// Names for a device menu: two identical dongles read as `Name` and `Name 2`.
enum HDMICaptureDeviceNames {
    static func distinct(_ devices: [(id: String, name: String)]) -> [(id: String, name: String)] {
        var seen: [String: Int] = [:]
        return devices.map { device in
            let count = (seen[device.name] ?? 0) + 1
            seen[device.name] = count
            return (device.id, count == 1 ? device.name : "\(device.name) \(count)")
        }
    }
}
