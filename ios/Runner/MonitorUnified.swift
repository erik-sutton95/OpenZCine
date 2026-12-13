import AVFoundation
import MonitorPresentation
import MonitorUI
import OpenCineAppKit
import OpenCineAppKitApple
import OpenCineCameraControls
import OpenCineCore
import OpenCineMedia
import OpenCineNikon
import OpenZCineCore
import SwiftUI

import enum OpenCineCameraVocabulary.CaptureCodecColorReadout

/// The FORMAT readout: the common recording label behind the displayed movie token's image-area
/// tag (`[FX] 6K · 25p`), as the body shows it. Kotlin twin: `nikonRecordingFormatLabel`.
func nikonRecordingFormatLabel(_ label: String?, imageArea: String?) -> String? {
    label.map { text in imageArea.map { "[\($0)] " + text } ?? text }
}

extension CaptureCodecColorReadout {
    /// Codec and colour are one popup on a Z body: both readouts open the codec picker, which
    /// carries the active codec's tones.
    var nikonPicker: CameraPicker { .codec }
}

/// Source facts and bounded body operations for the complete common monitor owner.
private enum NikonLiveReadoutKey: Hashable {
    case picker(CameraPicker)
    case storage
    /// The colour (movie tone) readout. It opens the same codec and colour popup as the codec.
    case color
}

/// A native quick gesture retains exact advertised domains and source authority.
struct NikonCaptureQuickIdentity: Hashable, Sendable {
    enum Kind: Hashable, Sendable { case format, codec }
    let source: MonitorCaptureSourceIdentity
    let authority: ControlAuthority
    let kind: Kind
    let formatRaw: [UInt64]
    let formatTokens: [String]
    let codecRaw: [UInt32]
    let codecLabels: [String]
    let formatDependency: UInt64?
    let codecDependency: String?
    let shutterMode: String?
    let shutterLocked: Bool?
    let pictureControl: String?
    let snapshot: MonitorReadoutSnapshot
    let displayedSelection: String

    var picker: CameraPicker { kind == .format ? .resolution : .codec }

    func admits(_ current: Self, target: String) -> Bool {
        source == current.source && authority == current.authority && kind == current.kind
            && formatRaw == current.formatRaw && formatTokens == current.formatTokens
            && codecRaw == current.codecRaw && codecLabels == current.codecLabels
            && formatDependency == current.formatDependency
            && codecDependency == current.codecDependency
            && shutterMode == current.shutterMode && shutterLocked == current.shutterLocked
            && pictureControl == current.pictureControl && snapshot.options.contains(target)
            && (current.snapshot.selection == snapshot.selection
                || current.snapshot.selection == target)
            && (current.displayedSelection == snapshot.selection
                || current.displayedSelection == target)
    }
}

/// A native quick gesture on a value the drawer edits through its ladder (every photography
/// value, the movie focus mode): the tab the camera is on, its exact labels and the reported value
/// the drag starts from, as the drawer would show them.
struct NikonLadderQuickIdentity: Hashable, Sendable {
    let source: MonitorCaptureSourceIdentity
    let authority: ControlAuthority
    let picker: CameraPicker
    let mode: Int
    let snapshot: MonitorReadoutSnapshot
}

/// The captured source of one native quick gesture: the recording format and codec keep their
/// bounded transport admission; the other native values write through their drawer's own path.
enum NikonOperatorQuickIdentity: Hashable, Sendable {
    case recording(NikonCaptureQuickIdentity)
    case ladder(NikonLadderQuickIdentity)

    var picker: CameraPicker {
        switch self {
        case .recording(let identity): identity.picker
        case .ladder(let identity): identity.picker
        }
    }
}

extension NativeAppModel {
    var operatorLiveIdentity: MonitorOperatorLiveIdentity {
        .init(
            monitor: shell.monitor?.id, camera: shell.control.snapshot?.session,
            epoch: shell.control.snapshot?.epoch, picture: videoSource.rawValue,
            pictureOwner: liveFrameSource.map(ObjectIdentifier.init))
    }

    /// The quick drum a press on this picker's readout opens, or nil when it only opens the
    /// drawer. Every native picker value offers one, as on the other apps and on Android.
    func operatorNativeQuick(for picker: CameraPicker)
        -> MonitorOperatorNativeCaptureQuick<NikonOperatorQuickIdentity>?
    {
        if picker == .resolution || picker == .codec {
            return buildNativeQuick(for: picker, allowPending: false).map {
                .init(
                    identity: .recording($0.identity), snapshot: $0.snapshot, enabled: $0.enabled,
                    delayed: $0.delayed)
            }
        }
        return ladderQuick(for: picker).map {
            .init(identity: .ladder($0), snapshot: $0.snapshot, enabled: true)
        }
    }

    /// The opening tab of the picker's drawer as a quick drum. Only an admitted, unlocked tab
    /// whose drum starts on the camera's reported value qualifies; a common setting keeps its
    /// common field, and the format and codec keep their own bounded path.
    private func ladderQuick(for picker: CameraPicker) -> NikonLadderQuickIdentity? {
        guard picker.nikonControlSetting == nil, picker.usesLadderSheet, picker != .audio,
            picker != .resolution, picker != .codec,
            let state = shell.control.snapshot, state.connection == .ready,
            !interfaceLocked, !relayControlSurrendered, !sessionRecovery.isRecovering,
            chromeEditorMode == nil, activePanel == nil, !lockedControls.contains(picker),
            monitorAvailability.cameraControls
        else { return nil }
        switch state.authority {
        case .owner, .lease: break
        default: return nil
        }
        let popup = capturePopupState(
            for: picker, initialMode: nil, lensApertures: irisApertures,
            codecRows: codecFamilies
        ).presentation
        // The size readout adjusts the image size; the area is the drawer's first tab.
        let index =
            picker == .stillSize
            ? popup.tabs.firstIndex { $0.key == .value(1) } : popup.initialTab
        guard popup.lock == nil, let index, popup.tabs.indices.contains(index) else { return nil }
        let tab = popup.tabs[index]
        guard case .value(let mode) = tab.key, !tab.disabled, tab.ladder.lock == nil,
            tab.tint == nil, let current = tab.ladder.current,
            ladderQuickDomainLanded(picker, mode: mode),
            current == ladderQuickReportedValue(picker),
            tab.ladder.values.contains(current),
            Set(tab.ladder.values).count == tab.ladder.values.count
        else { return nil }
        return NikonLadderQuickIdentity(
            source: .init(
                camera: state.session, epoch: state.epoch, monitor: shell.monitor?.id,
                pictureOwner: liveFrameSource.map(ObjectIdentifier.init),
                picture: videoSource.rawValue),
            authority: state.authority, picker: picker, mode: mode,
            snapshot: MonitorReadoutSnapshot(
                title: popup.title, options: tab.ladder.values, selection: current,
                marked: tab.ladder.marked))
    }

    /// A value the body enumerates drags only over the body's own set once it has landed, never
    /// the drawer's fallback ladder (the Android rule too).
    private func ladderQuickDomainLanded(_ picker: CameraPicker, mode: Int) -> Bool {
        guard let property = advertisedProperty(picker, index: mode) else { return true }
        return cameraControlOptions[property]?.isEmpty == false
    }

    /// The camera's reported value a quick drag starts from: never a drawer fallback.
    private func ladderQuickReportedValue(_ picker: CameraPicker) -> String? {
        let value =
            picker == .stillSize ? cameraPropertySnapshot.imageSize : cameraValue(for: picker)
        return value.flatMap { $0.isEmpty ? nil : $0 }
    }

    private func buildNativeQuick(for picker: CameraPicker, allowPending: Bool)
        -> MonitorOperatorNativeCaptureQuick<NikonCaptureQuickIdentity>?
    {
        // Initial gestures cannot borrow a queued selection. Admission after release ignores the
        // pending queue itself: its own drain may remove the entry before the transport predicate.
        if !allowPending {
            guard !operatorQuickHasPendingWrite(for: .resolution),
                !operatorQuickHasPendingWrite(for: .codec)
            else { return nil }
        }
        let reported = operatorQuickReportedProperties
        guard picker == .resolution || picker == .codec,
            let state = shell.control.snapshot, state.connection == .ready,
            reported.captureSelector == .video, cameraPropertySnapshot.captureSelector == .video,
            shell.control.isRecording == false,
            !interfaceLocked, !relayControlSurrendered, !sessionRecovery.isRecovering,
            chromeEditorMode == nil, activePanel == nil, !lockedControls.contains(picker),
            monitorAvailability.cameraControls
        else { return nil }
        switch state.authority {
        case .owner, .lease: break
        default: return nil
        }
        let properties = cameraPropertySnapshot
        let formatRaw = cameraScreenModes.map(\.raw)
        let formatTokens = recordingFormatPresentations.map(\.token)
        let codecRaw = cameraFileTypeModes.map(\.raw)
        let codecLabels = cameraFileTypeModes.map(\.label)
        let reportedCodecs = cameraFileTypeModes.filter {
            PTPCameraPropertyDecoders.fileType($0.raw) == reported.fileType
        }
        let displayedCodecs = cameraFileTypeModes.filter {
            PTPCameraPropertyDecoders.fileType($0.raw) == properties.fileType
        }
        guard !formatRaw.isEmpty, formatRaw.count == formatTokens.count,
            Set(formatRaw).count == formatRaw.count, Set(formatTokens).count == formatTokens.count,
            !codecRaw.isEmpty, Set(codecRaw).count == codecRaw.count,
            Set(codecLabels).count == codecLabels.count,
            let raw = reported.rawScreenSize, let formatIndex = formatRaw.firstIndex(of: raw),
            let displayedRaw = properties.rawScreenSize,
            let displayedFormatIndex = formatRaw.firstIndex(of: displayedRaw),
            reportedCodecs.count == 1, displayedCodecs.count == 1
        else { return nil }
        let codec = reportedCodecs[0]
        let displayedCodec = displayedCodecs[0]
        let kind: NikonCaptureQuickIdentity.Kind = picker == .resolution ? .format : .codec
        if !allowPending {
            guard displayedRaw == raw, displayedCodec.raw == codec.raw else { return nil }
        } else {
            // An optimistic change to the other property invalidates this command immediately.
            guard kind == .format ? displayedCodec.raw == codec.raw : displayedRaw == raw
            else { return nil }
        }
        let snapshot = MonitorReadoutSnapshot(
            title: kind == .format ? localized("Format") : localized("Codec"),
            options: kind == .format ? formatTokens : codecLabels,
            selection: kind == .format ? formatTokens[formatIndex] : codec.label)
        let identity = NikonCaptureQuickIdentity(
            source: .init(
                camera: state.session, epoch: state.epoch, monitor: shell.monitor?.id,
                pictureOwner: liveFrameSource.map(ObjectIdentifier.init),
                picture: videoSource.rawValue),
            authority: state.authority, kind: kind,
            formatRaw: formatRaw,
            formatTokens: kind == .format ? formatTokens : cameraScreenModes.map(\.label),
            codecRaw: codecRaw, codecLabels: codecLabels,
            formatDependency: kind == .codec ? displayedRaw : nil,
            codecDependency: kind == .format ? properties.fileType : nil,
            shutterMode: properties.shutterMode?.rawValue,
            shutterLocked: properties.shutterLocked, pictureControl: properties.pictureControl,
            snapshot: snapshot,
            displayedSelection: kind == .format
                ? formatTokens[displayedFormatIndex] : displayedCodec.label)
        return .init(identity: identity, snapshot: snapshot, enabled: true, delayed: true)
    }

    func operatorNativeQuickIsCurrent(_ identity: NikonOperatorQuickIdentity) -> Bool {
        operatorNativeQuick(for: identity.picker)?.identity == identity
    }

    func operatorNativeQuickIsCurrent(_ identity: NikonCaptureQuickIdentity) -> Bool {
        operatorNativeQuickIsCurrent(.recording(identity))
    }

    /// One release of a native quick drum: the value lands only while the gesture's captured
    /// source is still the camera's current one.
    func commitOperatorNativeQuick(_ identity: NikonOperatorQuickIdentity, value: String) {
        guard operatorNativeQuickIsCurrent(identity) else { return }
        switch identity {
        case .recording(let recording):
            guard recording.snapshot.options.contains(value) else { return }
            applyQuickPicker(recording.picker, value: value, identity: recording)
        case .ladder(let ladder):
            applyQuickLadder(ladder, value: value)
        }
    }

    /// Own optimistic selection may advance; source, circuits and advertised domains may not.
    func operatorNativeQuickAdmits(_ identity: NikonCaptureQuickIdentity, target: String) -> Bool {
        guard let current = buildNativeQuick(for: identity.picker, allowPending: true)?.identity
        else {
            return false
        }
        return identity.admits(current, target: target)
    }
}

/// A monitor source with a picture and no camera control here: a relay watcher, a capture card
/// or the demo. The shell owns it like a camera, so `AppShell` hosts every monitor (A1-01). It
/// reports a ready, read-only link and refuses every command; closing ends it.
@MainActor
final class NikonPictureSourceSession: CameraSession {
    nonisolated let id = CameraSessionID()
    private var snapshot: CameraSnapshot
    private var subscribers: [AsyncStream<CameraSnapshot>.Continuation] = []

    init() { snapshot = CameraSnapshot(session: id, connection: .ready, authority: .readOnly) }

    func snapshots() async -> AsyncStream<CameraSnapshot> {
        let (stream, continuation) = AsyncStream<CameraSnapshot>.makeStream(
            bufferingPolicy: .bufferingNewest(1))
        continuation.yield(snapshot)
        if case .disconnected = snapshot.connection {
            continuation.finish()
        } else {
            subscribers.append(continuation)
        }
        return stream
    }
    func submit(_ command: CameraCommand) async -> CommandReceipt {
        CommandReceipt(
            operation: command.operation, session: id, intent: command.intent,
            stage: .rejected(.readOnly))
    }
    func outcome(of operation: OperationID) async -> CommandReceipt? { nil }
    func receipt(of operation: OperationID) async -> CommandReceipt? { nil }
    func close(_ reason: SessionCloseReason) async {
        if case .disconnected = snapshot.connection { return }
        snapshot.connection = .disconnected(reason)
        snapshot.revision = snapshot.revision.next()
        for subscriber in subscribers {
            subscriber.yield(snapshot)
            subscriber.finish()
        }
        subscribers.removeAll()
    }
}

extension CameraPicker {
    /// How often the value changes: shooting mode, drive, metering and Picture Control set the
    /// scene up; ISO, shutter, aperture, white balance and focus are ridden. A landscape photo
    /// monitor shows setup values in the status row's trailing corner and keeps the ridden values
    /// along the bottom (OpenCine `MonitorStatusCorner`).
    var captureGroup: MonitorCaptureReadoutGroup {
        switch self {
        case .stillMode, .stillDrive, .stillMeter, .stillPicture: .setup
        default: .ridden
        }
    }
}

struct NikonMonitorShell: View {
    @Environment(NativeAppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.monitorWindowGeometry) private var windowGeometry
    @Environment(\.monitorChromeStyle) private var chromeStyle
    let context: LiveViewLayoutContext
    private typealias Section = MonitorDisplayChrome.Section
    private typealias Readout = MonitorOperatorLiveReadout<NikonLiveReadoutKey, Section>

    private var sourceAspect: Double {
        Self.picture(model).aspect
    }
    /// Picture facts read by the shared chrome, independently of the raster view.
    static func picture(_ model: NativeAppModel) -> MonitorOperatorLivePicture {
        let raw: Double
        if model.videoSource == .hdmiCapture, let aspect = model.liveFrameAspect {
            raw = aspect
        } else {
            raw =
                model.isPhotographyMode
                ? model.cameraPropertySnapshot.photographyFeedAspect : 16 / 9
        }
        let waiting = !model.hasLiveFrameImage && !model.isDemoSession
        return .init(
            aspect: model.displayedFeedRotation.isVertical ? 1 / raw : raw,
            waiting: waiting,
            vertical: model.displayedFeedRotation.isVertical, flipped: false,
            recovering: model.sessionRecovery.isRecovering,
            // Only a running reconnect says "Reconnecting"; a taken-over, paused or spent
            // recovery waits for the operator (hardware pass 4.1 showed both at once).
            reconnecting: model.sessionRecovery.isReconnecting,
            // The camera's own stream with no camera behind it: the plate says why.
            notice: waiting && model.videoSource == .cameraLiveView
                ? nikonCameraStatusNotice(
                    connection: model.connection, internetHopActive: model.internetHopActive)
                : nil)
    }
    /// The shared field-monitor geometry. Portrait fill yields to de-squeeze, as on every app.
    private var live: LiveMonitorLayout {
        let safe = context.feedSafeArea
        return .fieldMonitor(
            size: CGSize(width: context.viewportWidth, height: context.viewportHeight),
            safeArea: EdgeInsets(
                top: safe.top, leading: safe.leading, bottom: safe.bottom, trailing: safe.trailing),
            sourceAspect: sourceAspect,
            fill: model.livePortraitAspect == .fill && model.liveDesqueeze.factor <= 1,
            showsValues: model.chromeSectionMounts(.cameraValues),
            showsBottomBars: model.chromeSectionMounts(.toolBar)
                || model.chromeSectionMounts(.cameraValues),
            topControlInset: context.topControlInset, valueCount: readouts.count,
            chrome: chromeStyle, interfaceScale: model.interfaceLayout.scale)
    }
    private var readouts: [Readout] {
        let values =
            model.isPhotographyMode
            ? model.cameraPropertySnapshot.photographyCaptureValues(
                pictureControlNames: model.pictureControlNames)
            : model.videoStripValues
        return values.compactMap { value in
            guard
                let picker = CameraPicker.forValueLabel(
                    value.label, photography: model.isPhotographyMode),
                // The operator's readout switches (Settings > Display > Readouts and Layout).
                picker.readoutTile.map({
                    model.interfaceLayout.isShown($0, photo: model.isPhotographyMode)
                }) ?? true
            else { return nil }
            // A held shutter adjusts its reported circuit; where it cannot, the hold toggles the
            // camera lock (baseline). A program-owned stills value has nothing to adjust.
            let cue = model.readoutCue(for: picker)
            let quickEnabled = model.readoutQuickEnabled(for: picker)
            let field =
                quickEnabled
                ? picker.nikonControlSetting.flatMap { model.shell.control.captureField($0.key) }
                : nil
            let common =
                !model.isPhotographyMode && !model.isDemoSession && model.videoSource != .relay
                ? picker.nikonControlSetting.map {
                    model.shell.control.captureValue($0.key, selection: .pending)
                } : nil
            let label =
                common.map { $0.map(model.commonReadoutLabel) ?? "--" } ?? value.value
            return Readout(
                id: .picker(picker), title: value.label, value: label, field: field,
                badgeIcon: cue.badge, quickEnabled: quickEnabled,
                accessibilityIdentifier: "monitor.capture."
                    + (picker.nikonControlSetting.map(\.key.rawValue) ?? picker.rawValue),
                dimmed: cue.dimmed,
                holdAction: cue.holdsShutterLock && model.videoSource != .relay
                    ? { model.toggleShutterLockOnCamera() } : nil,
                group: picker.captureGroup)
        }
    }
    /// A relay or demo monitor has no camera control here; it forwards the host's recording state.
    private var status: MonitorOperatorLiveStatus<NikonLiveReadoutKey, Section> {
        let photo = model.isPhotographyMode
        let portrait = live.viewport.height > live.viewport.width
        let recordingFormat = model.shell.control.snapshot.map(
            MonitorCapturePresentation.recordingFormat)
        let recordingLabel = recordingFormat.flatMap(MonitorCapturePresentation.recordingLabel)
        let imageArea = model.recordingFormatPresentations.first {
            $0.token == model.cameraState.resolutionFrameRate
        }?.imageArea
        let formatLabel = nikonRecordingFormatLabel(recordingLabel, imageArea: imageArea)
        let header = model.headerLiveStatus
        var format: [Readout] = []
        if model.chromeSectionMounts(.format),
            !photo || model.interfaceLayout.isShown(.imageArea, photo: true)
        {
            format.append(
                .init(
                    id: .picker(photo ? .stillSize : .resolution), title: localized("Format"),
                    value: photo
                        ? model.stillSizeAreaDisplay ?? "--"
                        : model.isDemoSession || model.videoSource == .relay
                            ? model.cameraState.resolutionFrameRate : formatLabel ?? "--",
                    section: .format))
        }
        if model.chromeSectionMounts(.codec),
            !photo || model.interfaceLayout.isShown(.photoQuality, photo: true)
        {
            format.append(
                .init(
                    id: .picker(photo ? .stillQuality : .codec), title: localized("Codec"),
                    value: photo
                        ? model.cameraPropertySnapshot.stillQualityCompactLabel ?? "--"
                        : model.isDemoSession || model.videoSource == .relay
                            ? MonitorTextFormat.codecCompactLabel(model.cameraState.codec)
                            : recordingFormat?.codec.map(MonitorTextFormat.codecCompactLabel)
                                ?? "--",
                    section: .codec))
        }
        let storage: Readout?
        if photo && model.chromeSectionMounts(.timecode) {
            // Remaining shots read as a picture glyph and the count, which keeps the portrait
            // header's telemetry clear of the Dynamic Island; the storage flip keeps the card.
            let flipped = model.photoPillShowsStorage
            let shots = flipped ? nil : model.cameraPropertySnapshot.shotsRemaining
            let spoken = shots.map(MonitorTextFormat.shotsRemainingAccessibilityLabel)
            storage = .init(
                id: .storage, title: localized("Storage"),
                value: flipped
                    ? model.liveMediaReadout
                    : shots.map(MonitorTextFormat.shotsRemainingCompactLabel) ?? "--",
                section: .timecode, action: { model.photoPillShowsStorage.toggle() },
                valueIcon: flipped ? nil : .image,
                accessibilityLabel: flipped ? nil : spoken ?? localized("Shots remaining unknown"))
        } else if model.chromeSectionMounts(.storage) {
            storage = .init(
                id: .storage, title: localized("Storage"), value: model.liveMediaReadout,
                section: .storage, action: model.toggleMediaReadout)
        } else {
            storage = nil
        }
        let fps = model.chromeSectionMounts(.fps)
        // Codec and colour are one popup: the colour readout opens the codec picker.
        let color: Readout? =
            !photo && model.chromeSectionMounts(.color)
            ? .init(
                id: .color, title: localized("Color"), value: model.movieToneReadout ?? "--",
                section: .color,
                accessibilityIdentifier: "monitor.capture.color")
            : nil
        return .init(
            recording: header.status, showsTimecode: !photo && model.chromeSectionMounts(.timecode),
            showsRecording: !photo && model.chromeSectionMounts(.recReadout), storage: storage,
            format: format, fps: fps ? model.liveFPS : nil,
            signalBars: fps ? model.liveSignalBars : nil, fpsSection: .fps,
            portraitFormat: !photo && model.chromeSectionMounts(.format)
                ? .init(
                    id: .picker(.resolution), title: localized("Format"),
                    value: model.isDemoSession || model.videoSource == .relay
                        ? model.cameraState.resolutionFrameRate : recordingLabel ?? "--",
                    section: .format) : nil,
            color: color,
            // A Z body has no shooting-mode readout; its profile declares the codec accent.
            headerAccent: NikonCameraSession.captureProfile.headerAccent, liveClock: header.clock)
    }
    /// The body's coarse gauge. An unread battery is absent, never an empty red cell.
    private var cameraBattery: MonitorOperatorPowerReading? {
        .camera(
            model.cameraBatteryReading, exhausted: model.cameraBatteryExhausted,
            charging: model.cameraPowerCharging, externalPower: model.cameraExternalPower)
    }

    private var panel: MonitorOperatorCameraPanel<NikonLiveReadoutKey>? {
        guard case .picker(let picker) = model.activePanel else { return nil }
        return .init(
            key: .picker(picker), top: picker.isTopBar,
            chrome: picker.usesLadderSheet ? .sharedSheet : .content,
            title: picker.sharedCaptureSheet?.headerLabel
                ?? (picker == .stabilization
                    ? localized("VR / E-VR")
                    : picker == .codec ? model.codecColorChoices.title : picker.valueLabel),
            subtitle: picker.sharedCaptureSheet?.subtitle ?? model.pickerSubtitle(for: picker))
    }
    private var captureInputs:
        MonitorOperatorCaptureInputs<NikonLiveReadoutKey, Section, NikonOperatorQuickIdentity>
    {
        .init(
            readouts: readouts, panel: panel, haptics: model.preferences.hapticsEnabled,
            open: { key in
                switch key {
                case .picker(let picker): model.showPicker(picker)
                case .color: model.showPicker(CaptureCodecColorReadout.color.nikonPicker)
                case .storage: break
                }
            },
            dismiss: {
                if model.activePanel?.coversFullScreen == false { model.dismissActivePanel() }
            },
            isTop: { key in
                switch key {
                case .picker(let picker): picker.isTopBar
                case .color: CaptureCodecColorReadout.color.nikonPicker.isTopBar
                case .storage: false
                }
            },
            nativeQuick: { key in
                guard case .picker(let picker) = key else { return nil }
                return model.operatorNativeQuick(for: picker)
            },
            nativeCurrent: { key, identity in
                guard key == .picker(identity.picker) else { return false }
                return model.operatorNativeQuickIsCurrent(identity)
            },
            nativeCommit: { key, identity, value in
                guard key == .picker(identity.picker) else { return }
                model.commitOperatorNativeQuick(identity, value: value)
            })
    }
    private var record: MonitorOperatorRecordSource {
        .init(
            photo: model.isPhotographyMode, confirm: model.preferences.recordConfirmationEnabled,
            busy: model.recordCommandInFlight, openMode: nil,
            external: model.pictureOnlyMonitor
                ? .init(
                    recording: model.forwardedRecording,
                    confirmation: model.pendingRecordConfirmation,
                    request: model.toggleRecording, cancel: model.cancelRecordToggle,
                    confirm: model.confirmRecordToggle) : nil,
            blockedReason: NativeAppModel.recordBlockedReason(model.recordBlocks))
    }
    private var source: MonitorOperatorLiveSource<NikonLiveReadoutKey, NikonOperatorQuickIdentity> {
        .init(
            identity: { model.operatorLiveIdentity }, available: { model.monitorAvailableSections },
            picture: { Self.picture(model) },
            status: { status }, cameraBattery: { cameraBattery }, capture: { captureInputs },
            record: { record },
            // The body's exposure indicator feeds the shared EV meter in photography, the only
            // mode that offers it. The Nikon level remains a native instrument until A1-31.
            exposure: model.isPhotographyMode
                ? { model.cameraPropertySnapshot.exposureMeter } : nil,
            level: nil,
            audio: {
                model.monitorAvailability.audioMeters
                    ? model.observedLiveAudioLevels.map { .init(levels: $0, caption: nil) } : nil
            },
            readOnly: { model.relayControlSurrendered },
            borrowed: { model.isMultiviewLiveView },
            returnToStage: model.isMultiviewLiveView
                ? (model.returnToMultiview as () -> Void) : nil,
            coverOpen: { model.activePanel?.coversFullScreen == true },
            note: Binding(get: { model.monitorNote }, set: { model.monitorNote = $0 }),
            settings: { model.activePanel = .settings }, media: model.openMediaBrowser)
    }
    /// The scope source the shared surface reads: the model's published samples and facts.
    static func assistSource(_ model: NativeAppModel) -> MonitorOperatorLiveAssistSource {
        .init(
            stores: model.scopePanels.operatorStores,
            looks: .init(
                scaleHelp: localized("The reported source selects its exposure curve."),
                rec709LookCurve: { _ in nil }),
            haptics: .init(isEnabled: { [weak model] in
                model?.preferences.hapticsEnabled == true
            }),
            readBundle: { model.scopeAssist }, readTransfer: { model.scopeAssist.transfer },
            readClipByte: { _ in model.scopeAssist.clipByte },
            audioAvailable: model.monitorAvailability.audioMeters,
            configurableTools: Set(model.liveAssistPaletteTools.map(\.selection)),
            paradeIntensityScale: 1)
    }
    /// The palette and the tools the shared surface draws. Every rendered scope floats, in
    /// landscape and in portrait fit and fill alike, as in the other apps.
    static func liveAssists(_ model: NativeAppModel) -> MonitorOperatorLiveAssists {
        @Bindable var model = model
        let menus = NikonAssistMenuAdapter(model: model, compact: false)
        return .init(
            scopes: assistSource(model),
            tools: { model.liveAssistPaletteTools.map(\.selection) },
            rendered: { Set(model.renderedLiveAssistTools.map(\.selection)) },
            signalOptions: .init(
                falseColor: AnyView(menus.falseColor), zebra: AnyView(menus.zebra),
                reference: menus.falseColorReference,
                level: AnyView(NikonAssistOptions(tool: .level)),
                instantReview: AnyView(NikonAssistOptions(tool: .instantReview))),
            usage: $model.assistToolUsage, usageSeed: nikonAssistUsageSeed,
            toggle: {
                if let tool = MonitorAssistTool(rawValue: $0.rawValue) {
                    model.toggleAssist(tool, context: .liveView)
                }
            },
            voice: .init(
                control: model.voiceControl, target: model.voiceControlTarget,
                settingsOpen: model.voiceSettingsOpen, execute: model.executeVoiceCommand))
    }
    /// The accessory beside REC: the MF dial, the power zoom rocker for a PZ lens or a body with
    /// Hi-Res Zoom, or both stacked (the rocker on top) when both apply. Like the dial, the rocker
    /// waits for every panel to close: it absorbs touches.
    static func focusDrive(_ model: NativeAppModel) -> AnyView? {
        let rocker = (model.showsPowerZoom || model.showsHiResZoom) && model.activePanel == nil
        switch (rocker, model.showsMFDriveScrub) {
        case (true, true):
            return AnyView(
                VStack(spacing: 8) {
                    PowerZoomRocker()
                    MFDriveVerticalScrub()
                })
        case (true, false): return AnyView(PowerZoomRocker())
        case (false, true): return AnyView(MFDriveVerticalScrub())
        case (false, false): return nil
        }
    }
    private func bodyViews(_ layout: FieldMonitorLayout) -> MonitorOperatorBodyViews {
        .init(
            focusDrive: Self.focusDrive(model),
            dashboard: AnyView(NikonCommandDashboard(layout: layout)),
            connection: connectionControl,
            comparison: LUTResolution.showsSplitComparisonKey(
                visibleTools: model.renderedLiveAssistTools, enabled: model.assist.splitComparison)
                ? AnyView(SplitComparisonKey()) : nil,
            reference: MonitorReferenceControls(
                store: model.referenceStore,
                canCapture: model.referenceLiveAvailable,
                displayAspect: model.liveFrameAspect.map {
                    model.referenceDisplayAspect(source: $0)
                },
                capture: { model.captureLiveReference() }),
            resetFocus: model.chromeSectionMounts(.focusBox) && model.isFocusResetAvailable
                ? (model.resetFocusPoint as () -> Void) : nil,
            // Framing marks ride the picture in the camera's own orientation (FeedAlignedAssists).
            feedMarks: AnyView(EmptyView()),
            waiting: model.videoSource == .relay && model.relayFailureReason != nil
                ? AnyView(RelayJoinRecovery()) : nil,
            // The Focus Panel's focus pull, while the operator has it on (it takes the dial's place).
            focusAccessory: model.focusPullAccessory)
    }
    private var connectionControl: AnyView? {
        if model.videoSource == .relay, model.relayHoldsControl || model.relayAllowsControlRequests
        {
            return AnyView(WatcherControlKey())
        }
        if model.relayControlSurrendered { return AnyView(BroadcasterControlKey()) }
        return nil
    }
    /// Nil in Photo: the stills image area is laid out whole and offers no fit/fill key.
    private var portraitAspect: Binding<PortraitFeedAspect>? {
        guard model.livePortraitAspect != nil else { return nil }
        return Binding(
            get: { model.preferences.portraitFeedAspect },
            set: { model.preferences.portraitFeedAspect = $0 })
    }

    /// The Go live column's width; it hangs from the anchor's top trailing corner.
    private static let liveStreamWidth: CGFloat = 260

    var body: some View {
        let live = self.live
        let layout =
            live.presentation
            ?? FieldMonitorLayout(width: context.viewportWidth, height: context.viewportHeight)
        MonitorOperatorLiveSurface(
            host: model, control: model.shell.control, session: model.operatorSession,
            layout: live, source: source, assists: Self.liveAssists(model),
            views: bodyViews(layout),
            portraitAspect: portraitAspect,
            picture: {
                GeometryReader { picture in
                    LiveFeedModule(
                        viewportWidth: picture.size.width, fixedContentHeight: picture.size.height,
                        referenceViewportWidth: layout.picture.width)
                }
            },
            cameraPanel: { key, _ in
                if case .picker(let picker) = key { NikonCameraSettingExtension(picker: picker) }
            }, photoRelease: { NikonPhotoRelease(diameter: Double($0)) },
            preview: {
                if let tool = MonitorAssistTool(rawValue: $0.rawValue),
                    MonitorInspectorPreviewPolicy.isImage($0)
                        || [
                            .waveform, .parade, .histogram, .vectorscope, .trafficLights,
                            .audioMeters,
                        ].contains(
                            tool)
                {
                    NikonAssistInspectorPreview(tool: tool)
                }
            },
            lookMenu: { NikonLUTPicker() }
        )
        .overlay {
            let gyroShown =
                model.displayMode != .clean || model.gyroCapture.pill.kind == .error
                || model.gyroCapture.pill.kind == .mountMoved
                || model.gyroCapture.pill.kind == .gaps
            let hdmiShown = model.displayMode != .clean && model.showsHDMIPill
            if model.activePanel == nil, gyroShown || hdmiShown {
                // The shared badge slot keeps the pills and their touch targets off the lock
                // (ZT-06).
                HStack(spacing: 8) {
                    if gyroShown {
                        GyroPillView(state: model.gyroCapture.pill) {
                            model.gyroCapture.logsPresented = true
                        }
                    }
                    if hdmiShown { HDMISourcePill() }
                }
                .liveModuleFrame(layout.appBadge.cgRect, alignment: .leading)
            }
        }
        .onReceive(
            NotificationCenter.default.publisher(for: AVCaptureDevice.wasConnectedNotification)
        ) { _ in model.refreshHDMICaptureDevices() }
        .onReceive(
            NotificationCenter.default.publisher(for: AVCaptureDevice.wasDisconnectedNotification)
        ) { _ in model.refreshHDMICaptureDevices() }
        .onAppear { model.refreshHDMICaptureDevices() }
        .overlay(alignment: .topLeading) {
            // The shared Go live control, status and notices, hanging under the timecode
            // block (top right) from the shared anchor.
            if let stream = model.liveStream {
                let anchor = LiveStreamOverlayPlacement.anchor(
                    status: MonitorRect(
                        x: live.liveStreamDeck.minX, y: live.liveStreamDeck.minY,
                        width: live.liveStreamDeck.width, height: live.liveStreamDeck.height),
                    viewportWidth: live.viewport.width, safeTop: live.safeArea.top,
                    safeTrailing: live.safeArea.trailing)
                LiveStreamMonitorOverlay(coordinator: stream)
                    .disabled(model.interfaceLocked)
                    .frame(width: Self.liveStreamWidth, alignment: .topTrailing)
                    .offset(x: anchor.x - Self.liveStreamWidth, y: anchor.y)
            }
        }
        .monitorTeleprompterChromeContainer()
        .overlay { MonitorRecoveryOverlay() }
        .alert(
            model.remoteModeOffer?.title ?? "",
            isPresented: Binding(
                get: { model.remoteModeOffer != nil },
                set: { if !$0 { model.remoteModeOffer = nil } })
        ) {
            Button(NikonRemoteModeText.action) { model.acceptRemoteModeOffer() }
            Button("Not now", role: .cancel) { model.remoteModeOffer = nil }
        } message: {
            Text(NikonRemoteModeText.offer)
        }
        .frame(width: context.viewportWidth, height: context.viewportHeight, alignment: .topLeading)
        .onChange(of: layout.portrait, initial: true) { _, value in model.monitorIsPortrait = value
        }
        .onChange(of: model.shell.monitor?.id, initial: true) { _, monitor in
            model.operatorSession.synchronize(source: monitor)
        }
        .onChange(of: layout) { _, _ in model.retireOperatorQuickPresentation() }
        .onChange(of: windowGeometry) { _, _ in model.retireOperatorQuickPresentation() }
        .onChange(of: scenePhase) { _, _ in model.retireOperatorQuickPresentation() }
        .onDisappear { model.retireOperatorQuickPresentation() }
        .onChange(of: model.activePanel) { _, panel in
            // Compatibility callers still presenting a native assist route feed the same shared inspector.
            if case .assist(let tool) = panel {
                model.activePanel = nil
                model.assist.configureTool = tool.selection
            }
        }
    }
}

/// Each extension is one native property domain. Common popup placement and lifecycle live above it.
private struct NikonCameraSettingExtension: View {
    let picker: CameraPicker
    var body: some View {
        if picker == .stillQuality {
            QualityPickerPanel(embedded: true)
        } else if picker == .stabilization {
            StabilizationPickerPanel()
        } else {
            LadderPickerPanel(picker: picker)
        }
    }
}

extension NativeAppModel {
    /// A picture-only monitor's record state: what its relay or demo forwards, unknown otherwise.
    var forwardedRecording: Bool? {
        isDemoSession || videoSource == .relay ? isRecording : nil
    }

    /// The header's record state and timecode. The common session publishes the header timecode
    /// at frame precision (A5-04); a picture-only monitor shows what its relay or demo forwards.
    var headerStatusPresentation: MonitorStatusPresentation {
        guard pictureOnlyMonitor else { return shell.control.statusPresentation() }
        return MonitorStatusPresentation(
            recording: forwardedRecording,
            timecode: cameraReportsTimecode ? liveTimecode.monitorLabel : nil,
            timecodePlaceholder: Timecode.placeholder)
    }

    /// The live header: `headerStatusPresentation` with the clock as a width template and a reader
    /// that only the clock readout calls. The timecode advances every live view frame; carried in
    /// the status it re-evaluated the whole live surface each frame (lane media-perf 2026-10-25).
    var headerLiveStatus: (status: MonitorStatusPresentation, clock: () -> String?) {
        guard pictureOnlyMonitor else { return shell.control.liveStatusPresentation() }
        let status = MonitorStatusPresentation(
            recording: forwardedRecording,
            timecode: cameraReportsTimecode
                ? MonitorTimecodeFormat.label(hours: 0, minutes: 0, seconds: 0, frames: 0) : nil,
            timecodePlaceholder: Timecode.placeholder)
        return (status, { [weak self] in self?.headerStatusPresentation.timecode })
    }

    /// DISP 3 hero: the header's status, with no hero digits when nothing feeds timecode (a body
    /// that runs none), as the baseline omitted a frozen 00:00:00:00 hero.
    var commandHeroPresentation: MonitorStatusPresentation {
        var status = headerStatusPresentation
        if !monitorAvailableSections.contains(.timecode) { status.timecode = nil }
        return status
    }
}

/// DISP 3: the shared command dashboard over the Nikon tiles, health and pickers, headed by the
/// record chip and hero timecode. Portrait stacks the compact grid over the sections, as on Android.
private struct NikonCommandDashboard: View {
    @Environment(NativeAppModel.self) private var model
    let layout: FieldMonitorLayout
    var body: some View {
        MonitorCommandDashboard(
            tiles: model.commandDashboardTiles, sections: model.commandDashboardSections,
            health: model.commandDashboardHealth, hero: model.commandHeroPresentation,
            portrait: layout.portrait,
            controlsEnabled: !model.interfaceLocked,
            onOpenControl: { request in
                if let slot = request.recordSlot {
                    model.switchMovieRecordSlot(to: slot)
                } else if let value = request.toggle {
                    model.applyPicker(request.picker, mode: request.mode, value: value)
                } else {
                    model.showPicker(request.picker, mode: request.mode)
                }
            },
            onMoveTile: { model.moveCommandTile($0, to: $1) },
            onExplain: { model.explainCommandTile($0) },
            healthTrailing: {
                MonitorOperatorLinkGauge<LiveDesign>(
                    fps: model.liveFPS, signalBars: model.liveSignalBars)
            }
        )
    }
}

/// The HDMI pill (S10-013): OFF, STARTING or ON, so the operator sees whether the picture is HDMI
/// or the camera's live view. Tap switches between them, long-press opens the Link settings where
/// the capture device and its mode are chosen.
private struct HDMISourcePill: View {
    @Environment(NativeAppModel.self) private var model

    var body: some View {
        let state = HDMIPillState(source: model.videoSource, capture: model.hdmiCaptureState)
        HStack(spacing: 5) {
            Circle().fill(dot(state)).frame(width: 6, height: 6)
            Text("HDMI \(state.label)")
        }
        .font(.system(size: 11, weight: .semibold, design: .monospaced))
        .foregroundStyle(Color.white)
        .padding(.horizontal, 10).padding(.vertical, 7)
        .background(.black.opacity(0.65), in: Capsule())
        .frame(minHeight: 44)
        .contentShape(Rectangle())
        .gesture(
            LongPressGesture(minimumDuration: 0.5).exclusively(before: TapGesture())
                .onEnded { gesture in
                    switch gesture {
                    case .first: model.openHDMISettings()
                    case .second: model.tapHDMIPill()
                    }
                }
        )
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("HDMI \(state.label.lowercased())")
        .accessibilityAddTraits(.isButton)
        .accessibilityAction { model.tapHDMIPill() }
        .accessibilityAction(named: "HDMI settings") { model.openHDMISettings() }
        .accessibilityIdentifier("monitor.hdmi.pill")
    }

    private func dot(_ state: HDMIPillState) -> Color {
        switch state {
        case .off: .gray
        case .starting: .orange
        case .on: .green
        }
    }
}

/// VoiceOver for the Nikon still release (behavior audit ZIA-052, ZIA-360).
enum NikonPhotoReleaseAccessibility {
    /// An open bulb or time exposure ends on the next release, so it is spoken as such.
    static func label(openShutter: Bool, capturing: Bool, timerRunning: Bool) -> String {
        if openShutter { return localized("End exposure") }
        return timerRunning
            ? localized("Timer running") : capturing ? localized("Capturing") : localized("Shutter")
    }

    /// The release is a button, as in the baseline.
    static let traits: AccessibilityTraits = .isButton

    /// A VoiceOver release takes the admission a touch takes: the shared surface stops touches
    /// under the interface lock and while another phone holds the controls.
    static func admits(locked: Bool, surrendered: Bool) -> Bool { !locked && !surrendered }

    /// The VoiceOver activation: captures only when admitted and the release still belongs to
    /// the live camera. Returns whether it captured.
    @discardableResult
    static func activate(
        locked: Bool, surrendered: Bool, isLiveSource: Bool, capture: () -> Void
    ) -> Bool {
        guard admits(locked: locked, surrendered: surrendered), isLiveSource else { return false }
        capture()
        return true
    }
}

/// Nikon still release keeps finger-down/finger-up, burst/timer and body-trigger feedback.
/// A remote relay or SIMULATED demo has its own bounded command adapter during migration.
private struct NikonPhotoRelease: View {
    @Environment(NativeAppModel.self) private var model
    let diameter: Double
    @GestureState private var shutterHeld = false
    @State private var pressedSource: MonitorOperatorLiveIdentity?
    @State private var bodyShutterFlash = false
    var body: some View {
        let source = model.operatorLiveIdentity
        Group {
            if model.isPhotographyMode {
                PhotographyShutterButton(
                    isCapturing: model.isStillCapturing, countdown: model.stillTimerRemaining,
                    timerArmed: model.photoTimerDelaySeconds > 0
                )
                .scaleEffect(diameter / MonitorSideRailControlLayout.recordButtonSize)
                .scaleEffect(shutterHeld ? 0.93 : bodyShutterFlash ? 0.88 : 1)
                .contentShape(Circle())
                .gesture(
                    DragGesture(minimumDistance: 0).updating($shutterHeld) { _, held, _ in
                        held = true
                    }
                )
                .onChange(of: shutterHeld) { _, held in
                    if held {
                        guard model.operatorLiveIdentity == source else { return }
                        pressedSource = source
                        model.shutterButtonPressed()
                    } else {
                        let pressed = pressedSource
                        pressedSource = nil
                        if let pressed, model.operatorLiveIdentity == pressed {
                            model.shutterButtonReleased()
                        }
                    }
                }
                .onChange(of: source) { _, value in
                    if pressedSource != value { pressedSource = nil }
                }
                .onChange(of: model.bodyShutterPulse) { _, _ in
                    bodyShutterFlash = true
                    Task {
                        try? await Task.sleep(for: .milliseconds(130))
                        bodyShutterFlash = false
                    }
                }
                .accessibilityLabel(
                    NikonPhotoReleaseAccessibility.label(
                        openShutter: model.stillReleaseIsOpenShutter,
                        capturing: model.isStillCapturing,
                        timerRunning: model.stillTimerRemaining != nil)
                )
                .accessibilityAddTraits(NikonPhotoReleaseAccessibility.traits)
                .accessibilityAction {
                    NikonPhotoReleaseAccessibility.activate(
                        locked: model.interfaceLocked,
                        surrendered: model.relayControlSurrendered,
                        isLiveSource: model.operatorLiveIdentity == source
                    ) { model.captureStill() }
                }
                .accessibilityIdentifier("monitor.system.shutter")
            }
        }.opacity(model.relayControlSurrendered ? 0.4 : 1).allowsHitTesting(
            !model.relayControlSurrendered)
    }
}

struct SplitComparisonKey: View {
    @Environment(NativeAppModel.self) private var model

    var body: some View {
        Button {
            model.splitComparisonMuted.toggle()
            OperatorSettingsHaptics.selection(enabled: model.preferences.hapticsEnabled)
        } label: {
            Text("50/50")
                .font(.system(size: 11, weight: .bold, design: .rounded))
                .foregroundStyle(model.splitComparisonMuted ? LiveDesign.muted : LiveDesign.accent)
                .frame(width: 44, height: 30)
                .background(.black.opacity(0.55), in: Capsule())
                .overlay(
                    Capsule().strokeBorder(
                        model.splitComparisonMuted
                            ? LiveDesign.hairline : LiveDesign.accentDim, lineWidth: 1))
        }
        .buttonStyle(.monitorTapTarget)
        // Interactive glass ripples past the Button's real hit-test; every small round control
        // here carries this for the same reason.
        .minTapTarget()
        .accessibilityLabel("50/50 comparison")
        .accessibilityValue(model.splitComparisonMuted ? localized("Hidden") : localized("Shown"))
    }
}

/// The picture well's words when the camera's stream has no camera behind it, shown on the shared
/// waiting plate (twin of the Android `monitorCameraStatusNotice`, same words): no camera,
/// connecting, or coming back from an internet hop. A connected camera keeps the waiting plate.
func nikonCameraStatusNotice(
    connection: NativeAppModel.ConnectionState, internetHopActive: Bool
) -> MonitorOperatorPictureNotice? {
    switch connection {
    case .connected:
        return nil
    case _ where internetHopActive:
        return MonitorOperatorPictureNotice(
            title: localized("Reconnecting to camera…"),
            detail: localized(
                "Returning from the internet hop and looking for the camera network."),
            progress: true)
    case .preparingLiveView:
        // The post-connect property read holds live view back (baseline and Android wording).
        return MonitorOperatorPictureNotice(
            title: localized("Reading camera settings…"), progress: true)
    case .pairing, .reconnecting:
        return MonitorOperatorPictureNotice(
            title: localized("Connecting…"),
            detail: localized("Searching for the camera and restoring live view."),
            progress: true)
    case .disconnected, .scanning:
        return MonitorOperatorPictureNotice(title: localized("No camera"))
    }
}
