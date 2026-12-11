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
                    ?? "Applies the AF speed only while recording; standby focuses at normal speed.",
                isOn: Binding(
                    get: { model.cameraPropertySnapshot.movieAutofocus.applyWhen == "REC only" },
                    set: { on in
                        let when = on ? "REC only" : "Always"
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
                "Focus dial", help: "Shows a manual focus dial beside the picture.",
                isOn: Binding(
                    get: { model.mfDriveScrubEnabled }, set: { model.mfDriveScrubEnabled = $0 })
            )
            MonitorCaptureToggle(
                "Focus pull",
                help:
                    "Pulls focus between up to six AF points you place on the picture. Replaces the "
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
                "Shots", help: "Frames each timer release takes.",
                value: model.photoTimerShotCount, range: 1...9
            ) { model.adjustPhotoTimerShots(by: $0 - model.photoTimerShotCount) }
            .disabled(disabled).opacity(disabled ? 0.35 : 1)
        }
        if picker == .stillDrive, case .value(3) = tab { NikonFocusStackFooter() }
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
            "Step", help: "How far the lens moves between frames (1, 2, 4, 8, 16 or 32).",
            value: settings.step, range: 1...32
        ) { model.adjustFocusStackStep(by: $0 > settings.step ? 1 : -1) }
        .disabled(running).opacity(running ? 0.35 : 1)
        row(title: "Direction", help: "Which way the lens walks from where it is focused now.") {
            MonitorCaptureTabs(
                options: NikonFocusStackDirection.allCases, selection: settings.direction,
                title: \.label, identifier: { "focusStack.direction.\($0.rawValue)" }
            ) { model.setFocusStack(direction: $0) }
            .frame(width: 168)
            .disabled(running)
        }
        let blocked = model.focusStackBlockedReason
        row(
            title: running ? "Stacking \(model.focusStackRun?.progressLabel ?? "")" : "Focus stack",
            help: running
                ? "Cancel keeps the frames taken so far."
                : blocked
                    ?? "Takes \(settings.frames) frames, moving the lens \(settings.step) between"
                    + " them. Stops early at the focus limit."
        ) {
            Button(running ? "Cancel Stack" : "Start Stack") {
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
                title: "Camera focus shift",
                help: shifting
                    ? "Running on the camera. Stop keeps the frames taken so far."
                    : "Runs the camera's own focus shift with its menu settings"
                        + (info.shots > 0 ? ": \(info.shots) shots." : ".")
            ) {
                Button(shifting ? "Stop" : "Start") {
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
        case .auto: "Follows the AF mode: AF-S focuses once, AF-C and AF-F chase the point."
        case .instant: "Every tap focuses at once, like a half-press."
        case .cinematic: "AF-C and AF-F rack to the point at the camera's AF speed."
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
                    Text(locked ?? "Sets the count back to 00:00:00:00.")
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
            resolution: format.map { CaptureFormatGroup(id: $0.resolution, title: $0.resolution) },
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
