import MonitorUI
import OpenCineCameraControls
import OpenZCineCore
import SwiftUI

/// The TIMED tab of the Focus Panel. The shared accessory owns placement and dragging.
struct FocusRackView: View {
    let rack: FocusRackModel
    let panel: MonitorFocusPullPanelState
    let actions: MonitorFocusPullPanelActions
    let compact: Bool
    let locked: Bool

    @State private var rampOpen = false
    @State private var optionsOpen = false
    @State private var saving = false
    @State private var templateName = ""
    @State private var templateToLoad: FocusRackTemplate?

    private var state: FocusRackState { rack.state ?? .initial }
    private var caps: FocusRackCapabilities { state.capabilities }
    private var editable: Bool {
        rack.isActive && rack.state != nil && !locked && !rack.running && !rack.modeSwitchPending
            && !rack.afSettingsPending
            && rack.afSettingsFailure == nil && !state.reconnectRequired
            && rack.capturingMark == nil
    }

    var body: some View {
        VStack(spacing: compact ? 4 : 8) {
            HStack(spacing: 6) {
                Text("TIMED RACK").font(MonitorTheme.font(11, weight: .semibold)).tracking(0.6)
                Text(state.phase.title).lineLimit(1).foregroundStyle(MonitorTheme.accent)
                    .accessibilityIdentifier("focusRack.phase")
                Spacer(minLength: 0)
                if !locked && (!compact || !rack.running) {
                    Button(compact ? localized("Edit") : localized("Done")) {
                        actions.expand(compact)
                    }
                    .buttonStyle(MonitorButtonStyle())
                    .accessibilityIdentifier("focusRack.expand")
                }
            }
            .font(MonitorTheme.font(11, weight: .semibold))
            if !compact {
                MonitorCaptureTabs(
                    options: Array(panel.modes.indices), selection: panel.mode,
                    title: { panel.modes[$0] }, identifier: { "focusPull.mode.\(panel.modes[$0])" },
                    select: actions.selectMode
                )
                .disabled(!rack.canChangeMode)
                ScrollView {
                    setup.frame(maxWidth: .infinity)
                }
                .accessibilityIdentifier("focusRack.setup")
            }
            Text(status)
                .font(MonitorTheme.font(11)).lineLimit(2).minimumScaleFactor(0.8)
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityIdentifier("focusRack.status")
            transport
        }
        .font(MonitorTheme.font(12)).foregroundStyle(MonitorTheme.text)
        .padding(compact ? 7 : 10)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .monitorGlass(in: RoundedRectangle(cornerRadius: MonitorTheme.radius, style: .continuous))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(compact ? "focusRack.compact" : "focusRack.expanded")
    }

    private var status: String {
        if rack.stopPending { return localized("Stopping…") }
        if let recovery = state.recoveryInstruction { return recovery }
        if rack.state == nil { return localized("Connect a camera to set focus marks.") }
        if let notice = rack.afSettingsStatus ?? rack.notice { return notice }
        if state.phase == .countdown {
            return localized("Starts in \(seconds(state.remainingDelay))")
        }
        if let warning = state.timingWarning { return warning }
        if let progress = state.nudgeProgress {
            let direction = progress.towardNear ? localized("Near") : localized("Far")
            return localized(
                "\(direction) \(String(progress.steps)) · \(String(progress.percent))%")
        }
        if state.preparingLens == true { return localized("Preparing lens") }
        if let admission = state.admissionMessage { return admission }
        if !state.message.isEmpty && state.program.marks.count < 2 { return state.message }
        return state.playbackInstruction ?? state.playbackDetail
    }

    private var setup: some View {
        VStack(spacing: 8) {
            if let failure = rack.afSettingsFailure {
                Text(failure).foregroundStyle(MonitorTheme.secondary)
                key(localized("Try again"), id: "retry", enabled: rack.canChangeMode) {
                    rack.requestAFSetup()
                }
            }
            HStack(spacing: 8) {
                slot("A", canGo: caps.canGoToA, canSave: caps.canCaptureA)
                slot("B", canGo: caps.canGoToB, canSave: caps.canCaptureB)
                Button {
                    rampOpen = true
                } label: {
                    VStack(spacing: 1) {
                        Text("RAMP").font(MonitorTheme.font(9, weight: .semibold))
                        Text(seconds(state.transition.duration)).monospacedDigit()
                    }
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .background(MonitorTheme.raised, in: RoundedRectangle(cornerRadius: 10))
                }
                .buttonStyle(MonitorButtonStyle())
                .disabled(!editable || !caps.canEditTiming)
                .accessibilityIdentifier("focusRack.ramp")
                .popover(isPresented: $rampOpen) {
                    ramp.presentationCompactAdaptation(.popover)
                }
            }
            Text("Tap to go. Hold to save.")
                .font(MonitorTheme.font(11)).foregroundStyle(MonitorTheme.secondary)
            if state.transition.delay > 0 {
                Text(localized("Start delay \(seconds(state.transition.delay))"))
            }
            if state.estimatedDuration != nil, !rack.running, state.timingWarningIsEstimate != true,
                state.playbackDetail != status
            {
                Text(state.playbackDetail).monospacedDigit()
                    .accessibilityIdentifier("focusRack.estimate")
            }
            MonitorCaptureTabs(
                options: [true, false], selection: rack.nudgeTowardNear,
                title: { $0 ? localized("Near") : localized("Far") },
                identifier: { $0 ? "focusRack.near" : "focusRack.far" },
                select: { rack.nudgeTowardNear = $0 }
            ).disabled(!editable)
            HStack {
                ForEach([1, 10, 100], id: \.self) { steps in
                    key(String(steps), id: "nudge.\(steps)", enabled: editable && caps.canNudge) {
                        rack.nudge(near: rack.nudgeTowardNear, steps: steps)
                    }
                }
            }
            if let preparation = state.calibration {
                key(
                    localized("Prepare lens"), id: "calibrate",
                    enabled: editable && preparation.enabled, action: rack.calibrate)
                if let detail = preparation.disabledReason ?? preparation.detail {
                    Text(detail).font(MonitorTheme.font(11)).foregroundStyle(MonitorTheme.secondary)
                }
            }
            HStack {
                key(
                    localized("Reset"), id: "reset", enabled: editable && caps.canReset,
                    action: rack.reset)
                key(localized("Options"), id: "options", enabled: true) { optionsOpen.toggle() }
            }
            if optionsOpen { options }
        }
    }

    private func seconds(_ value: Double) -> String {
        localized("\(value.formatted(.number.precision(.fractionLength(0...1)))) s")
    }

    private var ramp: some View {
        VStack(spacing: 8) {
            Text("Duration")
            MonitorDurationDial(
                value: state.transition.duration, range: 0.1...120, step: 0.1,
                format: seconds, enabled: { editable && caps.canEditTiming },
                haptics: rack.hapticsEnabled,
                onChange: { rack.updateTiming(.init(duration: $0, durationMode: .timed)) }
            ).accessibilityIdentifier("focusRack.duration")
            Text("Start delay")
            MonitorDurationDial(
                value: state.transition.delay, range: 0...120, step: 0.1,
                format: seconds, enabled: { editable && caps.canEditTiming },
                haptics: rack.hapticsEnabled,
                onChange: { rack.updateTiming(.init(delay: $0)) }
            ).accessibilityLabel(localized("Start delay")).accessibilityIdentifier(
                "focusRack.delay")
        }
        .font(MonitorTheme.font(12, weight: .semibold))
        .foregroundStyle(MonitorTheme.text)
        .padding(12)
        .monitorGlass(in: RoundedRectangle(cornerRadius: MonitorTheme.radius))
        .presentationBackground(.clear)
    }

    private func slot(_ id: String, canGo: Bool, canSave: Bool) -> some View {
        let saved = state.program.marks.contains { $0.id == id } && state.referenceValid
        let enabled = editable && (canGo || canSave)
        func save() { if editable && canSave { rack.capture(id) } }
        func tap() {
            if !saved { save() } else if editable && canGo { rack.goTo(id) }
        }
        return ZStack {
            if let thumbnail = rack.thumbnail(for: id) {
                Image(uiImage: thumbnail).resizable().scaledToFill()
                MonitorTheme.background.opacity(0.6)
            }
            Text(id).font(MonitorTheme.font(15, weight: .bold))
                .foregroundStyle(saved ? MonitorTheme.accent : MonitorTheme.secondary)
        }
        .frame(width: 44, height: 44)
        .background(MonitorTheme.raised)
        .clipShape(RoundedRectangle(cornerRadius: 10))
        .contentShape(Rectangle())
        .opacity(enabled ? 1 : 0.4)
        .gesture(
            LongPressGesture(minimumDuration: 0.5).exclusively(before: TapGesture())
                .onEnded { gesture in
                    switch gesture {
                    case .first: save()
                    case .second: tap()
                    }
                }
        )
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(id)
        .accessibilityValue(saved ? localized("Saved") : localized("Empty"))
        .accessibilityAddTraits(.isButton)
        .accessibilityAction { tap() }
        .accessibilityAction(named: localized("Save mark")) { save() }
        .accessibilityIdentifier("focusRack.mark.\(id)")
        .disabled(!enabled)
    }

    @ViewBuilder private var transport: some View {
        HStack(spacing: 8) {
            if rack.running {
                if state.phase == .paused {
                    key(
                        localized("Resume"), id: "resume",
                        enabled: !locked && !rack.stopPending && caps.canResume, action: rack.resume
                    )
                } else {
                    key(
                        localized("Pause"), id: "pause",
                        enabled: !rack.stopPending && caps.canPause, action: rack.pause)
                }
                key(
                    localized("Stop"), id: "stop", enabled: !rack.stopPending && caps.canStop,
                    action: rack.stop)
            } else {
                pull(state.pullAToB, direction: .aToB)
                pull(state.pullBToA, direction: .bToA)
            }
        }
    }

    private func pull(_ action: FocusRackPrimaryAction?, direction: FocusRackDirection) -> some View
    {
        let forward = direction == .aToB
        let directionLabel = forward ? localized("A to B") : localized("B to A")
        let title = compact ? directionLabel : action?.title ?? directionLabel
        return key(
            title, id: forward ? "pull.aToB" : "pull.bToA",
            enabled: editable && action?.enabled == true, accent: true
        ) {
            actions.expand(false)
            rack.run(direction)
        }
    }

    private func key(
        _ title: String, id: String, enabled: Bool, accent: Bool = false,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            Text(title).font(MonitorTheme.font(12, weight: .semibold))
                .lineLimit(1).minimumScaleFactor(0.75)
                .foregroundStyle(accent && enabled ? MonitorTheme.onAccent : MonitorTheme.text)
                .frame(maxWidth: .infinity, minHeight: 44)
                .background(
                    accent && enabled ? MonitorTheme.accent : MonitorTheme.raised,
                    in: RoundedRectangle(cornerRadius: 10))
        }
        .buttonStyle(MonitorButtonStyle())
        .opacity(enabled ? 1 : 0.4)
        .disabled(!enabled)
        .accessibilityIdentifier("focusRack." + id)
    }

    private var options: some View {
        VStack(spacing: 6) {
            Text(localized("Position \(state.stepPosition.map(String.init) ?? "--")"))
            if !state.message.isEmpty { Text(state.message) }
            key(
                localized("Save timing template"), id: "saveTemplate",
                enabled: editable && caps.canEditTiming
            ) {
                templateName = ""
                saving = true
            }
            .alert("Save timing template", isPresented: $saving) {
                TextField("Name", text: $templateName)
                Button("Save") { rack.saveTemplate(named: templateName) }
                    .disabled(templateName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                Button("Cancel", role: .cancel) {}
            }
            ForEach(Array(rack.templates.enumerated()), id: \.offset) { index, template in
                HStack {
                    key(
                        template.name, id: "template.\(index)",
                        enabled: editable && caps.canEditTiming
                    ) {
                        templateToLoad = template
                    }
                    MonitorIconButton(
                        localized("Delete template"), action: { rack.deleteTemplate(at: index) }
                    ) {
                        MonitorIcon.trash
                    }.disabled(!editable || !caps.canEditTiming)
                        .accessibilityIdentifier("focusRack.delete.\(index)")
                }
            }
        }
        .alert(
            "Load timing template?",
            isPresented: Binding(
                get: { templateToLoad != nil }, set: { if !$0 { templateToLoad = nil } }),
            presenting: templateToLoad
        ) { template in
            Button("Load") { rack.loadTemplate(template) }
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("Loading a template clears both marks.")
        }
    }
}
