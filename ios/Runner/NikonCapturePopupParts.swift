import MonitorUI
import OpenCineAppKit
import OpenCineCameraControls
import OpenCineCameraVocabulary
import OpenCineNikon
import SwiftUI

extension CameraPicker {
    /// Pickers that draw on the shared `LadderSheet`, movie and photo alike. Quality stays on its
    /// own panel (two wheels compose one label, and the NEF chips write a different control), and
    /// stabilization is two independent switches. Each audio command tile is one tab.
    var usesLadderSheet: Bool { self != .stillQuality && self != .stabilization }

    /// The shared popup whose header (title and subtitle) every app shows for this picker, so
    /// white balance and shutter read exactly as on Pocket and Insta.
    var sharedCaptureSheet: CaptureSheet? {
        switch self {
        case .whiteBalance: .wb
        case .shutter: .shutter
        default: nil
        }
    }

    var capturePopupKind: NikonCapturePopupKind {
        switch self {
        case .iso: .iso
        case .stillISO: .stillISO
        case .shutter: .shutter
        case .whiteBalance: .whiteBalance
        case .codec: .codec
        case .iris, .stillIris: .aperture
        case .stillDrive: .drive
        case .focus, .stillFocus, .stillMode, .stillSize, .audio, .timecode: .independentTabs
        default: .settings
        }
    }
}

/// The rows under a Nikon ladder tab: the focus dial switch, the codec colour tones, and the
/// timer shot count, drawn with the shared capture rows.
struct NikonLadderFooter: View {
    @Environment(NativeAppModel.self) private var model
    let picker: CameraPicker
    let tab: NikonLadderControl

    var body: some View {
        if picker == .focus, case .value(3) = tab {
            // When the body's AF speed applies; locked with the speed during a take.
            let locked = !NikonMovieAutofocus.isWritable(isRecording: model.isRecording)
            MonitorCaptureToggle(
                "REC only",
                help: NikonMovieAutofocus.lockedReason(isRecording: model.isRecording)
                    ?? localized(
                        "Applies the AF speed only while recording; standby focuses at normal speed."
                    ),
                isOn: Binding(
                    get: { model.cameraPropertySnapshot.movieAutofocus.applyWhen == "REC only" },
                    set: { on in
                        let when = on ? localized("REC only") : localized("Always")
                        model.applyMovieAutofocus(.movieAFSpeedApply, value: when)
                    })
            )
            .disabled(locked).opacity(locked ? 0.35 : 1)
        }
        if picker == .focus || picker == .stillFocus, case .value(0) = tab {
            NikonTouchFocusStyleRow()
        }
        if picker == .focus || picker == .stillFocus {
            MonitorCaptureToggle(
                "Focus dial", help: localized("Shows a manual focus dial beside the picture."),
                isOn: Binding(
                    get: { model.mfDriveScrubEnabled }, set: { model.mfDriveScrubEnabled = $0 })
            )
            MonitorCaptureToggle(
                "Focus pull",
                help:
                    localized(
                        "Pulls focus between up to six AF points you place on the picture. Replaces the "
                    )
                    + "focus dial while on.",
                isOn: Binding(get: { model.focusPullEnabled }, set: { model.focusPullEnabled = $0 })
            )
            .accessibilityIdentifier("focusPull.enabled")
        }
        if picker == .codec { NikonCodecColorFooter() }
        if picker == .timecode, case .value(let mode) = tab { NikonTimecodeFooter(mode: mode) }
        if picker == .stillDrive, case .value(let mode) = tab, mode == 1 || mode == 2 {
            let disabled = model.pickerModeDisabled(.stillDrive, mode: mode)
            MonitorCaptureStepper(
                "Shots", help: localized("Frames each timer release takes."),
                value: model.photoTimerShotCount, range: 1...9
            ) { model.adjustPhotoTimerShots(by: $0 - model.photoTimerShotCount) }
            .disabled(disabled).opacity(disabled ? 0.35 : 1)
        }
        if picker == .stillDrive, case .value(3) = tab { NikonFocusStackFooter() }
        if picker == .stillDrive, case .value(4) = tab { NikonIntervalFooter() }
    }
}

/// The Drive picker's Interval tab under its gap drum (#459): Start, Pause or Resume and Stop
/// with the live status, then the sequence settings, presets, display options and, on bodies
/// that have one, the camera's own interval timer.
struct NikonIntervalFooter: View {
    @Environment(NativeAppModel.self) private var model

    var body: some View {
        let settings = model.intervalSettings
        let running = model.isIntervalRunning
        controlRow(settings: settings, running: running)
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Group {
                    tabsRow(
                        "Shutter", help: shutterHelp(settings),
                        options: NikonIntervalShutter.allCases, selection: settings.shutter,
                        title: \.label, id: { "interval.shutter.\($0.rawValue)" }
                    ) { model.setInterval(shutter: $0) }
                    if settings.shutter.isOpenExposure {
                        ladderRow(
                            .open, title: localized("Open"),
                            help: localized("How long each frame stays open."))
                    }
                    tabsRow(
                        "Finish", help: localized("When the sequence ends by itself."),
                        options: NikonIntervalFinish.allCases, selection: settings.finish,
                        title: \.label, id: { "interval.finish.\($0.rawValue)" }
                    ) { model.setInterval(finish: $0) }
                    if settings.finish == .shots {
                        ladderRow(
                            .shots, title: localized("Shots"), help: localized("Frames to take."))
                    } else if settings.finish == .duration {
                        ladderRow(
                            .duration, title: localized("Duration"),
                            help: localized("No frame starts later than this after the first."))
                    }
                    tabsRow(
                        "Spacing",
                        help: settings.spacing == .gap
                            ? localized(
                                "The drum is the gap from the end of one frame to the next.")
                            : localized(
                                "The drum is the time from the start of one frame to the next."),
                        options: NikonIntervalSpacing.allCases, selection: settings.spacing,
                        title: \.label, id: { "interval.spacing.\($0.rawValue)" }
                    ) { model.setInterval(spacing: $0) }
                    ladderRow(
                        .delay, title: localized("Start delay"),
                        help: localized("Wait before the first frame."))
                }
                .disabled(running).opacity(running ? 0.35 : 1)
                presetsRow(running: running)
                MonitorCaptureToggle(
                    "Show countdown",
                    help: localized("The monitor shows the time to the next frame."),
                    isOn: Binding(
                        get: { model.intervalShowsCountdown },
                        set: { model.intervalShowsCountdown = $0 }))
                MonitorCaptureToggle(
                    "Show progress", help: localized("The monitor shows the frames taken."),
                    isOn: Binding(
                        get: { model.intervalShowsProgress },
                        set: { model.intervalShowsProgress = $0 }))
                MonitorCaptureToggle(
                    "Red night display",
                    help: localized("Turns the monitor red for eyes adapted to the dark."),
                    isOn: Binding(
                        get: { model.redNightDisplay }, set: { model.redNightDisplay = $0 }))
                cameraTimerRow(running: running)
            }
        }
        .frame(maxHeight: 260)
        Color.clear.frame(height: 0)
            .task { await model.refreshCameraOpenCapture(.intervalTimer) }
    }

    private func controlRow(settings: NikonIntervalSettings, running: Bool) -> some View {
        TimelineView(.periodic(from: .now, by: 0.5)) { _ in
            let now = NativeAppModel.intervalClock()
            let run = model.intervalRun
            let blocked = model.intervalBlockedReason
            row(
                title: run.map { $0.isRunning ? $0.statusLabel(at: now) : "Interval sequence" }
                    ?? localized("Interval sequence"),
                help: running
                    ? localized("Stop keeps the frames taken so far.")
                    : blocked ?? estimate(settings)
            ) {
                HStack(spacing: 6) {
                    if running {
                        let paused = run?.isPaused == true
                        button(
                            paused ? localized("Resume") : localized("Pause"),
                            id: paused ? "resume" : "pause"
                        ) {
                            paused ? model.resumeIntervalSequence() : model.pauseIntervalSequence()
                        }
                        .disabled(run?.isPauseRequested == true)
                        button("Stop", id: "stop", tint: .red) { model.stopIntervalSequence() }
                    } else {
                        button("Start", id: "start") { model.startIntervalSequence() }
                            .disabled(blocked != nil || model.isStillCapturing)
                    }
                }
            }
        }
    }

    private func estimate(_ settings: NikonIntervalSettings) -> String {
        let exposure = model.intervalCameraExposure
        guard let frames = settings.plannedFrames(cameraExposure: exposure),
            let seconds = settings.estimatedSeconds(cameraExposure: exposure),
            let clip = settings.clipSeconds(cameraExposure: exposure)
        else { return localized("Runs until you stop it.") }
        return
            "About \(NikonClockText.duration(seconds)) for \(frames) frame\(frames == 1 ? "" : "s"):"
            + " a \(NikonClockText.duration(clip)) clip at 30 fps."
    }

    private func shutterHelp(_ settings: NikonIntervalSettings) -> String {
        switch settings.shutter {
        case .camera: localized("Each frame uses the camera's shutter speed.")
        case .bulb: localized("The app sets Bulb (M) and holds each frame open.")
        case .time: localized("The app sets Time (M) and holds each frame open.")
        }
    }

    private func presetsRow(running: Bool) -> some View {
        row(
            title: localized("Presets"),
            help: model.intervalPresets.isEmpty
                ? localized("Save keeps these settings under their own name.")
                : localized("Pick one to load it.")
        ) {
            HStack(spacing: 6) {
                if !model.intervalPresets.isEmpty {
                    Menu("Load") {
                        ForEach(model.intervalPresets, id: \.name) { preset in
                            Button(preset.name) { model.applyIntervalPreset(preset) }
                        }
                        Menu("Delete") {
                            ForEach(model.intervalPresets, id: \.name) { preset in
                                Button(preset.name, role: .destructive) {
                                    model.deleteIntervalPreset(named: preset.name)
                                }
                            }
                        }
                    }
                    .font(MonitorTheme.font(11.5, weight: .semibold))
                    .disabled(running)
                    .accessibilityIdentifier("interval.presets.load")
                }
                button("Save", id: "presets.save") { model.saveIntervalPreset() }
            }
        }
    }

    @ViewBuilder private func cameraTimerRow(running: Bool) -> some View {
        if let info = model.cameraIntervalTimerInfo {
            let timing = model.cameraIntervalTimerRunning
            row(
                title: localized("Camera interval timer"),
                help: timing
                    ? localized("Running on the camera. Stop keeps the frames taken so far.")
                    : localized(
                        "Runs, or resumes, the camera's own interval timer with its menu settings")
                        + (info.shots > 0 ? localized(": \(String(info.shots)) shots.") : ".")
            ) {
                button(
                    timing ? localized("Stop") : localized("Start"),
                    id: timing ? "camera.stop" : "camera.start"
                ) {
                    timing
                        ? model.stopCameraOpenCapture(.intervalTimer)
                        : model.startCameraOpenCapture(.intervalTimer)
                }
                .disabled(!timing && running)
            }
        }
    }

    private func ladderRow(
        _ field: NikonIntervalSettings.Field, title: String, help: String
    ) -> some View {
        let settings = model.intervalSettings
        let options = NikonIntervalSettings.options(field)
        let value = settings.value(field)
        return row(title: title, help: help) {
            HStack(spacing: 0) {
                stepButton("\u{2212}", enabled: value > (options.first ?? value) + 1e-9) {
                    model.stepInterval(field, by: -1)
                }
                .accessibilityLabel("Decrease \(title)")
                Text(settings.label(field))
                    .font(MonitorTheme.font(13, weight: .semibold).monospacedDigit())
                    .foregroundStyle(MonitorTheme.text).frame(minWidth: 64)
                    .accessibilityIdentifier("interval.\(field.rawValue)")
                stepButton("+", enabled: value < (options.last ?? value) - 1e-9) {
                    model.stepInterval(field, by: 1)
                }
                .accessibilityLabel("Increase \(title)")
            }
        }
    }

    private func tabsRow<Value: Hashable>(
        _ title: String, help: String, options: [Value], selection: Value,
        title label: @escaping (Value) -> String, id: @escaping (Value) -> String,
        select: @escaping (Value) -> Void
    ) -> some View {
        row(title: title, help: help) {
            MonitorCaptureTabs(
                options: options, selection: selection, title: label, identifier: id,
                select: select
            )
            .frame(width: options.count > 2 ? 220 : 150)
        }
    }

    private func stepButton(_ glyph: String, enabled: Bool, action: @escaping () -> Void)
        -> some View
    {
        Button(action: action) {
            Text(glyph).font(MonitorTheme.font(15, weight: .semibold))
                .foregroundStyle(enabled ? MonitorTheme.accent : MonitorTheme.faint)
                .frame(width: 40, height: 40).contentShape(Rectangle())
        }
        .buttonStyle(MonitorButtonStyle())
        .disabled(!enabled)
    }

    private func button(
        _ title: String, id: String, tint: Color? = nil, action: @escaping () -> Void
    ) -> some View {
        Button(title, action: action)
            .font(MonitorTheme.font(11.5, weight: .semibold))
            .buttonStyle(.bordered)
            .tint(tint)
            .accessibilityIdentifier("interval.\(id)")
    }

    private func row<Control: View>(
        title: String, help: String, @ViewBuilder control: () -> Control
    ) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(MonitorTheme.font(11.5, weight: .semibold))
                    .foregroundStyle(MonitorTheme.text)
                Text(help).font(MonitorTheme.font(9.5)).lineSpacing(2)
                    .foregroundStyle(MonitorTheme.faint)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            control()
        }
        .padding(.top, 9)
        .overlay(alignment: .top) { Color.white.opacity(0.08).frame(height: 1) }
    }
}

/// The Drive picker's Stack tab under its frame drum (#458): step and direction, Start or Cancel
/// Stack with progress, and, on bodies that have one, the camera's own focus shift.
struct NikonFocusStackFooter: View {
    @Environment(NativeAppModel.self) private var model

    var body: some View {
        let settings = model.focusStackSettings
        let running = model.isFocusStackRunning
        MonitorCaptureStepper(
            "Step",
            help: localized("How far the lens moves between frames (1, 2, 4, 8, 16 or 32)."),
            value: settings.step, range: 1...32
        ) { model.adjustFocusStackStep(by: $0 > settings.step ? 1 : -1) }
        .disabled(running).opacity(running ? 0.35 : 1)
        row(
            title: localized("Direction"),
            help: localized("Which way the lens walks from where it is focused now.")
        ) {
            MonitorCaptureTabs(
                options: NikonFocusStackDirection.allCases, selection: settings.direction,
                title: \.label, identifier: { "focusStack.direction.\($0.rawValue)" }
            ) { model.setFocusStack(direction: $0) }
            .frame(width: 168)
            .disabled(running)
        }
        let blocked = model.focusStackBlockedReason
        row(
            title: running
                ? localized("Stacking \(model.focusStackRun?.progressLabel ?? "")")
                : localized("Focus stack"),
            help: running
                ? localized("Cancel keeps the frames taken so far.")
                : blocked
                    ?? localized(
                        "Takes \(String(settings.frames)) frames, moving the lens \(String(settings.step)) between"
                    )
                    + " them. Stops early at the focus limit."
        ) {
            Button(running ? localized("Cancel Stack") : localized("Start Stack")) {
                running ? model.cancelFocusStack() : model.startFocusStack()
            }
            .font(MonitorTheme.font(11.5, weight: .semibold))
            .buttonStyle(.bordered)
            .tint(running ? .red : nil)
            .accessibilityIdentifier(running ? "focusStack.cancel" : "focusStack.start")
            .disabled(!running && (blocked != nil || model.isStillCapturing))
        }
        if let info = model.cameraFocusShiftInfo {
            let shifting = model.cameraFocusShiftRunning
            row(
                title: localized("Camera focus shift"),
                help: shifting
                    ? localized("Running on the camera. Stop keeps the frames taken so far.")
                    : localized("Runs the camera's own focus shift with its menu settings")
                        + (info.shots > 0 ? localized(": \(String(info.shots)) shots.") : ".")
            ) {
                Button(shifting ? localized("Stop") : localized("Start")) {
                    shifting ? model.stopCameraFocusShift() : model.startCameraFocusShift()
                }
                .font(MonitorTheme.font(11.5, weight: .semibold))
                .buttonStyle(.bordered)
                .accessibilityIdentifier(shifting ? "focusShift.stop" : "focusShift.start")
                .disabled(!shifting && running)
            }
        }
        Color.clear.frame(height: 0)
            .task { await model.refreshCameraFocusShift() }
    }

    private func row<Control: View>(
        title: String, help: String, @ViewBuilder control: () -> Control
    ) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(MonitorTheme.font(11.5, weight: .semibold))
                    .foregroundStyle(MonitorTheme.text)
                Text(help).font(MonitorTheme.font(9.5)).lineSpacing(2)
                    .foregroundStyle(MonitorTheme.faint)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            control()
        }
        .padding(.top, 9)
        .overlay(alignment: .top) { Color.white.opacity(0.08).frame(height: 1) }
    }
}

/// The operator's touch focus style: what a tap on the picture does besides moving the AF point.
struct NikonTouchFocusStyleRow: View {
    @Environment(NativeAppModel.self) private var model

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Tap focus").font(MonitorTheme.font(11.5, weight: .semibold))
                .foregroundStyle(MonitorTheme.text)
            MonitorCaptureTabs(
                options: NikonTouchFocusStyle.allCases, selection: model.touchFocusStyle,
                title: \.label, identifier: { "touchFocusStyle.\($0.label)" },
                select: { model.touchFocusStyle = $0 })
            Text(Self.help(model.touchFocusStyle)).font(MonitorTheme.font(9.5)).lineSpacing(2)
                .foregroundStyle(MonitorTheme.faint)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(.top, 9)
        .overlay(alignment: .top) { Color.white.opacity(0.08).frame(height: 1) }
    }

    static func help(_ style: NikonTouchFocusStyle) -> String {
        switch style {
        case .auto:
            localized("Follows the AF mode: AF-S focuses once, AF-C and AF-F chase the point.")
        case .instant: localized("Every tap focuses at once, like a half-press.")
        case .cinematic: localized("AF-C and AF-F rack to the point at the camera's AF speed.")
        }
    }
}

/// Under a Timecode tab: why it is locked, and on the Origin tab the reset action, which writes
/// the reset even when the origin already reads 00:00:00:00 (the count has moved on since).
struct NikonTimecodeFooter: View {
    @Environment(NativeAppModel.self) private var model
    let mode: Int

    var body: some View {
        let locked = model.timecodeLockedReason(mode: mode)
        if mode == 3 {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Reset TC").font(MonitorTheme.font(11.5, weight: .semibold))
                        .foregroundStyle(MonitorTheme.text)
                    Text(locked ?? localized("Sets the count back to 00:00:00:00."))
                        .font(MonitorTheme.font(9.5)).lineSpacing(2)
                        .foregroundStyle(MonitorTheme.faint)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Button("Reset") { model.resetTimecode() }
                    .font(MonitorTheme.font(11.5, weight: .semibold))
                    .buttonStyle(.bordered)
                    .accessibilityIdentifier("timecode.reset")
                    .disabled(locked != nil)
            }
            .padding(.top, 9)
            .overlay(alignment: .top) { Color.white.opacity(0.08).frame(height: 1) }
        } else if let locked {
            Text(locked).font(MonitorTheme.font(9.5)).lineSpacing(2)
                .foregroundStyle(MonitorTheme.faint)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.top, 9)
        }
    }
}

/// A recording-format popup's choices for the shared format picker on the ladder sheet (twin of the
/// Android `ladderFormats`): the body's reported formats group each ladder token; a token it does
/// not describe stays unclassified.
func nikonLadderFormats(
    options: [String], recordingFormats: [NikonRecordingFormatPresentation]
) -> [CaptureFormatChoice<String>] {
    options.map { token in
        let format = recordingFormats.first { $0.token == token }
        return CaptureFormatChoice(
            value: token, title: token,
            imageArea: format?.imageArea.map { CaptureFormatGroup(id: $0, title: $0) },
            // The exact size is the identity, so two sizes of one class (5376 and 6048 wide are
            // both "6K") stay apart; it is also the picker's second line.
            resolution: format.map {
                CaptureFormatGroup(id: $0.pixelSize, title: $0.resolution, detail: $0.pixelSize)
            },
            frameRate: format.map { CaptureFormatGroup(id: $0.frameRate, title: $0.frameRate) })
    }
}

/// The colour half of the one codec and colour popup: the tones the body offers for the active
/// codec, under the codec ladder. A codec with a fixed tone (R3D NE: Log3G10) shows it inert.
struct NikonCodecColorFooter: View {
    @Environment(NativeAppModel.self) private var model

    var body: some View {
        let choices = model.codecColorChoices
        if choices.showsColor {
            CaptureCodecColorSectionView(.color) {
                CaptureCodecColorTabs(
                    choices: choices.colors, selected: choices.selectedColor,
                    enabled: !model.isRecording && choices.colorEditable,
                    select: { id in
                        guard let label = choices.colors.first(where: { $0.id == id })?.label else {
                            return
                        }
                        model.applyMovieTone(label)
                    })
            }
            .padding(.top, 4)
        }
    }
}
