import Foundation
import OpenCineAppKit
import OpenZCineCore

/// The monitor's movie and stills controls, their choices and their Nikon property mappings.
enum CameraPicker: String, CaseIterable, Identifiable {
    case iso
    case shutter
    case iris
    case whiteBalance
    case focus
    case resolution
    case codec
    case stabilization
    case mode
    case audio
    /// Video exposure compensation (0xD1AB), the strip's EV chip (OpenCine #434).
    case ev
    /// The body's timecode settings (Rec TC, run mode, drop frame, origin), opened from the
    /// command dashboard's Timecode section.
    case timecode
    // Photography (stills) pickers - same drum popups, stills PTP properties. The movie pickers
    // above write movie properties and stay untouched in photo mode.
    case stillMode
    case stillISO
    case stillShutter
    case stillIris
    case stillDrive
    case stillFocus
    case stillMeter
    case stillSize
    case stillQuality
    case stillPicture
    /// Photo exposure compensation (0x5010).
    case stillEV

    var id: String { rawValue }

    /// Whether this is one of the photography (stills) pickers.
    var isStillPicker: Bool {
        switch self {
        case .stillMode, .stillISO, .stillShutter, .stillIris, .stillDrive, .stillFocus,
            .stillMeter, .stillSize, .stillQuality, .stillPicture, .stillEV:
            true
        default:
            false
        }
    }

    var title: String {
        switch self {
        case .iso: localized("ISO")
        case .shutter: localized("Shutter")
        case .iris: localized("Iris")
        case .whiteBalance: localized("White Balance")
        case .focus: localized("Focus")
        case .resolution: localized("Resolution Framerate")
        case .codec: localized("Codec")
        case .stabilization: localized("Stabilization")
        case .mode: localized("Mode")
        case .audio: localized("Audio")
        case .timecode: localized("Timecode")
        case .stillMode: localized("Mode")
        case .stillISO: localized("ISO")
        case .stillShutter: localized("Shutter")
        case .stillIris: localized("Iris")
        case .stillDrive: localized("Drive")
        case .stillFocus: localized("Focus")
        case .stillMeter: localized("Metering")
        case .stillSize: localized("Image Size")
        case .stillQuality: localized("Image Quality")
        case .stillPicture: localized("Profile")
        case .ev, .stillEV: localized("EV")
        }
    }

    var subtitle: String {
        switch self {
        case .iso: localized("Sensitivity · dual base")
        case .shutter: localized("Angle / speed")
        case .iris: localized("Aperture")
        case .whiteBalance: localized("Kelvin / preset / tint")
        case .focus: localized("AF mode · area · subject")
        case .resolution: localized("Frame rate")
        case .codec: localized("Recording codec")
        case .stabilization: localized("VR · electronic VR")
        case .mode: localized("Exposure program")
        case .audio: localized("Sensitivity · input · wind · attenuator")
        case .timecode: localized("Rec TC · run · drop frame · origin")
        case .stillMode: localized("Exposure program")
        case .stillISO: localized("Sensitivity")
        case .stillShutter: localized("Speed")
        case .stillIris: localized("Aperture")
        case .stillDrive: localized("Release mode")
        case .stillFocus: localized("AF mode")
        case .stillMeter: localized("Metering pattern")
        case .stillSize: localized("Area · size")
        case .stillQuality: localized("RAW · JPEG/HEIF")
        case .stillPicture: localized("Picture control")
        case .ev, .stillEV: localized("Exposure compensation")
        }
    }

    /// The shared readout tile this picker's value shows as, for the operator's show or hide
    /// switches. Resolution and codec are video status chips (the Format and Codec sections), and
    /// stabilization, audio and timecode never show in the strip.
    var readoutTile: MonitorReadoutTile? {
        switch self {
        case .mode, .stillMode: .mode
        case .iso, .stillISO: .iso
        case .shutter, .stillShutter: .shutter
        case .iris, .stillIris: .aperture
        case .whiteBalance: .whiteBalance
        case .focus, .stillFocus: .focus
        case .stillDrive: .releaseMode
        case .stillMeter: .metering
        case .stillPicture: .pictureControl
        case .stillSize: .imageArea
        case .stillQuality: .photoQuality
        case .ev, .stillEV: .exposureCompensation
        case .resolution, .codec, .stabilization, .audio, .timecode: nil
        }
    }

    /// The tiles the movie strip shows, in its order (`CameraDisplayState.values`), with EV
    /// after IRIS once the body reports it (`videoStripValues`).
    static let videoReadoutTiles: [MonitorReadoutTile] = [
        .iso, .shutter, .aperture, .exposureCompensation, .whiteBalance, .focus,
    ]
    /// The tiles the photo strip shows (`photographyCaptureValues`), then the image area and
    /// quality chips of the photo status row.
    static let photoReadoutTiles: [MonitorReadoutTile] = [
        .mode, .iso, .shutter, .aperture, .exposureCompensation, .releaseMode, .focus,
        .whiteBalance, .metering, .pictureControl, .imageArea, .photoQuality,
    ]

    var valueLabel: String {
        switch self {
        case .iso, .stillISO: localized("ISO")
        case .shutter, .stillShutter: localized("SHUTTER")
        case .iris, .stillIris: localized("IRIS")
        case .whiteBalance: localized("WB")
        case .focus, .stillFocus: localized("FOCUS")
        case .resolution: localized("RESOLUTION")
        case .codec: localized("CODEC")
        case .stabilization: localized("STAB")
        case .mode, .stillMode: localized("MODE")
        case .audio: localized("AUDIO")
        case .timecode: localized("TC")
        case .stillDrive: localized("DRIVE")
        case .stillMeter: localized("METER")
        case .stillSize: localized("SIZE")
        case .stillQuality: localized("QUAL")
        case .stillPicture: localized("PROFILE")
        case .ev, .stillEV: localized("EV")
        }
    }

    /// Reverse lookups from a `valueLabel` (capture-bar / top-deck cell label) to its picker, built
    /// once - the capture bar re-evaluates per frame, so a per-cell linear scan is too hot. The
    /// movie and stills strips reuse labels (ISO/SHUTTER/IRIS/FOCUS/MODE), so each chrome has its
    /// own map.
    private static let byValueLabel: [String: CameraPicker] =
        Dictionary(
            uniqueKeysWithValues: allCases.filter { !$0.isStillPicker }.map { ($0.valueLabel, $0) })
    private static let byStillValueLabel: [String: CameraPicker] =
        Dictionary(
            uniqueKeysWithValues: allCases.filter(\.isStillPicker).map { ($0.valueLabel, $0) })

    /// The picker whose `valueLabel` equals `label`, or nil. `photography` selects the stills
    /// pickers for the photo-mode strip; the movie map stays the default. WB deliberately
    /// reuses the movie picker in photography - identical popup, with the writes routed to
    /// the stills WB properties by the snapshot's selector.
    static func forValueLabel(_ label: String, photography: Bool = false) -> CameraPicker? {
        guard photography else { return byValueLabel[label] }
        if label == "WB" { return .whiteBalance }
        return byStillValueLabel[label]
    }

    /// Whether this picker is presented from the *top* information deck (dropping down) rather than
    /// the bottom capture bar (rising up). Resolution and codec live in the top deck, as does the
    /// photo SIZE pill; everything else is a bottom-bar exposure setting. Both use the identical
    /// `PickerPanel` drum - only the anchor and slide direction differ.
    var isTopBar: Bool {
        switch self {
        case .resolution, .codec, .stillSize, .stillQuality: true
        default: false
        }
    }

    var cameraControl: PTPCameraControl? {
        switch self {
        case .iso:
            .iso
        case .shutter:
            .shutter
        case .iris:
            .iris
        case .whiteBalance:
            .whiteBalanceKelvin
        case .codec:
            .codec
        case .resolution:
            .resolution
        case .focus:
            nil
        case .stabilization:
            // Writes go through the model funcs (`setVibrationReduction` / `setElectronicVR`), not
            // `applyPickerValue` - the tile-tap picker never resolves a PTP control from this.
            nil
        case .mode:
            .exposureMode
        case .audio:
            // Five independent camera settings chosen by tab - routed per mode in `applyPicker`,
            // like FOCUS.
            nil
        case .timecode:
            // Four independent timecode settings chosen by tab, routed per mode in `applyPicker`.
            nil
        case .stillMode:
            // Same shared `ExposureProgramMode` (0x500E) property the command MODE tile writes.
            .exposureMode
        case .stillISO:
            .stillISO
        case .stillShutter:
            .stillShutter
        case .stillIris:
            .stillIris
        case .stillDrive:
            .stillDrive
        case .stillFocus:
            .stillFocus
        case .stillMeter:
            .stillMeter
        case .stillSize:
            // Two independent camera settings chosen by tab (area crop / size string) - routed
            // per mode in `applyPicker`, like FOCUS.
            nil
        case .stillQuality:
            .stillQuality
        case .stillPicture:
            .stillPictureControl
        case .ev:
            .exposureCompensation
        case .stillEV:
            .stillExposureCompensation
        }
    }

    var options: [String] {
        switch self {
        case .iso: ["500", "640", "800", "1000", "1250", "1600", "3200", "6400"]
        case .shutter: ["150.0°", "172.8°", "180.0°", "210.0°", "270.0°", "1/50", "1/100"]
        case .iris: ["f/1.4", "f/2.0", "f/2.8", "f/4.0", "f/5.6", "f/8.0", "f/11.0"]
        // Nikon K [Choose color temperature]: 2500–10000 K discrete steps
        // (`WhiteBalanceKelvinPolicy` - ZR K [Choose color temperature] dial).
        case .whiteBalance: WhiteBalanceKelvinPolicy.kelvinOptions
        case .focus: ["MF", "AF-S", "AF-C", "AF-F", "Wide-L", "Auto Subject"]
        case .resolution: ["6K · 24p", "6K · 25p", "6K · 30p", "6K · 50p", "4K · 60p"]
        case .codec: ["R3D NE", "N-RAW", "ProRes RAW HQ", "ProRes 422 HQ", "H.265 10-bit"]
        // Stabilization renders its own `StabilizationPickerPanel`, never the flat drum.
        case .stabilization: []
        // Conservative fallback only - the drum prefers the body's own `ExposureProgramMode`
        // enum (see `optionProperty(forMode:)`). No U banks here: a body that has them
        // advertises them, and inferring them from generic photo capability offered a Zf
        // three user modes it does not own (#274).
        case .mode: PTPCameraPropertyDecoders.exposureProgramFallbackOptions
        case .audio: ["Auto"] + (1...20).map(String.init)
        // Modes-driven (Rec TC | Run | Drop Frame | Origin tabs).
        case .timecode: []
        case .stillMode: PTPCameraPropertyDecoders.exposureProgramFallbackOptions
        case .stillISO: StillPickerLadders.isoOptions
        case .stillShutter: StillPickerLadders.shutterOptions
        case .stillIris: StillPickerLadders.irisOptions
        // The label union across the lineup minus the dial-only Quick position and the on-body
        // Self-timer (the app-side Timer tab owns countdowns - a remote release never runs the
        // body's); a body that lacks one rejects the write and the rejection surface handles it.
        case .stillDrive: StillPickerLadders.driveOptions
        case .stillFocus: StillPickerLadders.focusModeOptions
        case .stillMeter: StillPickerLadders.meterOptions
        // SIZE is modes-driven (Area | Size tabs).
        case .stillSize: []
        // The `CompressionSetting` ladder minus the ★ size-priority variants and TIFF -
        // labels round-trip through `PTPCameraPropertyDecoders.compressionSetting`.
        case .stillQuality: StillPickerLadders.qualityOptions
        // The full picture-control set: built-ins, the creative looks, and the custom and
        // downloaded cloud slots (a slot with nothing registered rejects through the
        // queue's surface).
        case .stillPicture: StillPickerLadders.pictureOptions
        // Only for a body that lists no values; the drum takes the body's own list, and the
        // model swaps in the ladder for the body's step (`evOptions`).
        case .ev: NikonExposureCompensation.ladder(evStep: nil, photography: false)
        case .stillEV: NikonExposureCompensation.ladder(evStep: nil, photography: true)
        }
    }

    /// The Stack tab offers 2 to 100 frames.
    static let focusStackFrameOptions = NikonFocusStackSettings.frameRange.map(
        String.init)

    /// Gap choices for the Interval tab.
    static let intervalGapOptions = NikonIntervalSettings.waitOptions.map(
        NikonClockText.duration)

    /// The FOCUS popup adds a magnifier tab when the body has a ladder.
    static let focusPunchTitle = "Punch"

    /// Segmented mode tabs shown beneath the value wheel (e.g. ANGLE / SPEED). Empty when the
    /// setting is a single flat list.
    var modes: [PickerMode] {
        switch self {
        case .iso:
            [
                PickerMode(
                    title: localized("Low Base"), detail: "800 · 200-3200",
                    options: [
                        "200", "250", "320", "400", "500", "640", "800", "1000", "1250", "1600",
                        "2000", "2500", "3200",
                    ],
                    base: "800"),
                PickerMode(
                    title: localized("High Base"), detail: "6400 · 1600-25600",
                    options: [
                        "1600", "2000", "2500", "3200", "4000", "5000", "6400", "8000", "10000",
                        "12800", "16000", "20000", "25600",
                    ],
                    base: "6400"),
            ]
        case .shutter:
            [
                PickerMode(
                    title: localized("Angle"), options: ShutterPickerPolicy.angleOptions,
                    base: ShutterPickerPolicy.angleBase),
                PickerMode(
                    title: localized("Speed"), options: ShutterPickerPolicy.speedOptions,
                    base: ShutterPickerPolicy.speedBase),
            ]
        case .whiteBalance:
            [
                PickerMode(
                    title: localized("Kelvin"),
                    options: WhiteBalanceKelvinPolicy.kelvinOptions,
                    base: WhiteBalanceKelvinPolicy.defaultLabel),
                // Nikon ZR white-balance presets (labels match PTPCameraPropertyDecoders.wbModeNames
                // so they round-trip with the camera's reported mode).
                PickerMode(
                    title: localized("Preset"),
                    options: [
                        "Auto", "Natural auto", "Sunny", "Cloudy", "Shade", "Incandescent",
                        "Fluorescent", "Flash", "Preset",
                    ],
                    base: "Auto"),
                // WB fine-tune grid - rendered as the tint pad, not a drum (empty options).
                PickerMode(title: localized("Tint"), options: [], base: ""),
            ]
        case .focus:
            [
                PickerMode(
                    title: localized("AF Mode"), options: FocusPickerPolicy.afModeOptions,
                    base: FocusPickerPolicy.afModeBase),
                PickerMode(
                    title: localized("Area"), options: FocusPickerPolicy.areaOptions,
                    base: FocusPickerPolicy.areaBase),
                PickerMode(
                    title: localized("Subject"), options: FocusPickerPolicy.subjectOptions,
                    base: FocusPickerPolicy.subjectBase),
                // The body's own AF speed and tracking (custom settings), fixed on every Z body.
                PickerMode(
                    title: localized("AF Speed"), detail: localized("-5 slow · +5 fast"),
                    options: NikonMovieAutofocus.speedOptions, base: NikonMovieAutofocus.speedBase),
                PickerMode(
                    title: localized("Tracking"), detail: localized("1 high · 7 low"),
                    options: NikonMovieAutofocus.trackingSensitivityOptions,
                    base: NikonMovieAutofocus.trackingSensitivityBase),
            ]
        case .audio:
            // Five independent camera audio settings chosen by tab (ZR video-menu sound settings).
            [
                PickerMode(
                    title: localized("Sens"), detail: localized("Auto · 1-20"),
                    options: ["Auto"] + (1...20).map(String.init), base: "Auto"),
                PickerMode(
                    title: localized("Input"), options: ["Microphone", "Line"], base: "Microphone"),
                PickerMode(title: localized("Wind"), options: ["OFF", "ON"], base: "OFF"),
                PickerMode(title: localized("Atten"), options: ["OFF", "ON"], base: "OFF"),
                PickerMode(title: localized("Float"), options: ["OFF", "ON"], base: "OFF"),
            ]
        case .timecode:
            // Four independent timecode settings chosen by tab (video recording menu, Time
            // codes). The Origin tab's choices grow with the body's own manual value
            // (`NativeAppModel.pickerModes(for:)`).
            [
                PickerMode(
                    title: localized("Rec TC"), options: NikonTimecodeSettings.recordingOptions,
                    base: NikonTimecodeSettings.recordingBase),
                PickerMode(
                    title: localized("Run"), options: NikonTimecodeSettings.countUpOptions,
                    base: NikonTimecodeSettings.countUpBase),
                PickerMode(
                    title: localized("Drop Frame"), options: NikonTimecodeSettings.dropFrameOptions,
                    base: NikonTimecodeSettings.dropFrameBase),
                PickerMode(
                    title: localized("Origin"), options: NikonTimecodeSettings.originPresets,
                    base: NikonTimecodeSettings.originBase),
            ]
        case .stillSize:
            // Two independent stills settings chosen by tab: the sensor-crop image area and the
            // pixel-count image size.
            [
                PickerMode(
                    title: localized("Area"), options: StillPickerLadders.areaOptions, base: "FX"),
                PickerMode(
                    title: localized("Size"), options: StillPickerLadders.sizeOptions,
                    base: "Size L"),
            ]
        case .stillDrive:
            // Release mode plus two timers: Built-in engages the body's self-timer release
            // mode (its delay and shot count come from the camera menu - no remote property
            // exposes them), and App is the in-app countdown with a wider ladder. A remote
            // release never runs the body's countdown, so the two are complementary.
            [
                PickerMode(
                    title: localized("Drive"), options: StillPickerLadders.driveOptions,
                    base: "Single"),
                PickerMode(
                    title: localized("Built-in Timer"), options: ["Off", "On"], base: "Off"),
                PickerMode(
                    title: "App-timer", options: StillPickerLadders.appTimerOptions, base: "Off"),
                // App-driven focus stacking (#458): the drum is the frame count; step,
                // direction, Start and the body's own focus shift sit in the tab's footer.
                PickerMode(
                    title: localized("Stack"), options: Self.focusStackFrameOptions,
                    base: String(NikonFocusStackSettings.defaultFrames)),
                // App-timed interval sequence (#459): the drum is the gap; shutter, finish,
                // delay, presets, Start and the body's own interval timer sit in the footer.
                PickerMode(
                    title: localized("Interval"), options: Self.intervalGapOptions,
                    base: NikonClockText.duration(NikonIntervalSettings().gapSeconds)),
            ]
        case .stillISO:
            // Auto hands sensitivity to the body (the drum tracks its live pick, locked);
            // Manual writes the stills ISO ladder - mode-aware, so the full-auto programs
            // never offer it.
            [
                PickerMode(
                    title: localized("Auto"), options: CameraPicker.stillISO.options, base: "800"),
                PickerMode(
                    title: localized("Manual"), options: CameraPicker.stillISO.options, base: "800"),
            ]
        case .stillFocus:
            // AF mode, AF-area, and subject detection - three independent stills settings by
            // tab, mirroring the movie FOCUS picker.
            [
                PickerMode(
                    title: localized("Mode"), options: StillPickerLadders.focusModeOptions,
                    base: "AF-S"),
                PickerMode(
                    title: localized("Area"), options: StillPickerLadders.focusAreaOptions,
                    base: "Single"),
                PickerMode(
                    title: localized("Subject"), options: StillPickerLadders.focusSubjectOptions,
                    base: "Auto"),
            ]
        case .stillMode:
            // The main program drum plus the U banks' inner program - settable only while a
            // bank is active, so the tab grays otherwise.
            [
                PickerMode(
                    title: localized("Mode"), options: CameraPicker.stillMode.options, base: "P"),
                PickerMode(
                    title: localized("U Mode"), options: StillPickerLadders.userModeOptions,
                    base: "P"),
            ]
        case .iris, .resolution, .codec, .stabilization, .mode,
            .stillShutter, .stillIris, .stillMeter,
            .stillQuality, .stillPicture, .ev, .stillEV:
            []
        }
    }

    /// The PTP property whose camera-advertised enum should populate a given mode's drum, or nil to
    /// keep the hardcoded options. Flat pickers ignore `mode`. ISO is absent (its circuits switch via
    /// `movieBaseISO` rather than one enum) as is WB Kelvin (a continuous range, not an enumeration);
    /// IRIS / resolution / codec have their own dedicated descriptor paths.
    func optionProperty(forMode mode: Int) -> PTPPropertyCode? {
        switch self {
        case .focus:
            switch mode {
            case 0: return .movieFocusMode
            case 1: return .movieFocusMeteringMode
            case 2: return .movieAFSubjectDetection
            default: return nil
            }
        case .shutter:
            switch mode {
            case 0: return .movieShutterAngle
            case 1: return .movieShutterSpeed
            default: return nil
            }
        case .whiteBalance:
            return mode == 1 ? .movieWhiteBalance : nil
        case .audio:
            switch mode {
            // Sensitivity is Range-form (Auto + 0…20), not an enumeration - keep the hardcoded
            // Auto · 1-20 list rather than asking the descriptor path for enum values.
            case 1: return .audioInputSelection
            case 2: return .movWindNoiseReduction
            case 3: return .movieAttenuator
            case 4: return .movie32BitFloatAudioRecording
            default: return nil
            }
        case .stillSize:
            // The Size tab's strings come straight from the camera's ImageSize enum (bodies
            // report resolutions, and the set reshapes with the area crop); Area stays the
            // fixed crop ladder.
            return mode == 1 ? .imageSize : nil
        case .stillShutter:
            // The body enumerates the stills speeds valid for the active program/flash
            // state - the drum follows it, with the hardcoded ladder as fallback.
            return .stillShutterSpeed
        // Photo-mode function pickers. Each body advertises its own value set and its own order
        // for these; sourcing them from a fixed union is what offered a Zf the U banks it does
        // not have and ordered the Z6III's drive wheel CH before CL (#274).
        case .mode:
            return .exposureProgramMode
        case .stillMode:
            // Mode tab = the program enum; U Mode tab = the bank's inner program.
            return mode == 0 ? .exposureProgramMode : .userMode
        case .stillDrive:
            // Only the Drive tab is a camera enum - the two Timer tabs are app state.
            return mode == 0 ? .stillCaptureMode : nil
        case .stillFocus:
            switch mode {
            case 0: return .stillFocusMode
            case 1: return .stillFocusMeteringMode
            case 2: return .afSubjectDetection
            default: return nil
            }
        case .stillMeter:
            return .exposureMeteringMode
        case .stillQuality:
            return .compressionSetting
        case .stillPicture:
            return .activePicCtrlItem
        // The body's EV list for the side (low to high), which follows its EV step.
        case .ev:
            return .movieExposureBiasCompensation
        case .stillEV:
            return .exposureBiasCompensation
        // The body's photo ISO list (OpenCine #433); movie ISO follows the codec
        // (`NativeAppModel.advertisedProperty`).
        case .stillISO:
            return .exposureIndexEx
        case .iso, .iris, .resolution, .codec, .stabilization, .stillIris, .timecode:
            // IRIS, resolution and codec have their own dedicated descriptor paths; stabilization
            // renders its own panel. Timecode choices are fixed by the spec on every body that has
            // them (`NikonTimecodeSettings`).
            return nil
        }
    }
}

/// A segmented mode tab under a picker's value wheel, optionally with a small detail line.
struct PickerMode: Equatable, Sendable {
    let title: String
    var detail: String? = nil
    /// The values this mode's drum offers. Empty for modes that don't yet swap the option set; the
    /// drum then falls back to the picker's flat `options`.
    var options: [String] = []
    /// The value to centre on when this mode is selected (e.g. the native base ISO for that circuit).
    var base: String = ""
}

// Settings owned by the shared Nikon session.
extension CameraPicker {
    init(_ setting: NikonControlSetting) {
        switch setting {
        case .iso: self = .iso
        case .whiteBalance: self = .whiteBalance
        case .shutter: self = .shutter
        case .aperture: self = .iris
        case .exposureCompensation: self = .ev
        }
    }

    var nikonControlSetting: NikonControlSetting? {
        switch self {
        case .iso: .iso
        case .whiteBalance: .whiteBalance
        case .shutter: .shutter
        case .iris: .aperture
        case .ev: .exposureCompensation
        default: nil
        }
    }
}
