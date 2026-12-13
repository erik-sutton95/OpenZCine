import Foundation
import OpenCineNikonAndroid
import OpenZCineCore

/// Owner-keyed production controllers. JNI callers submit intents and read state; Swift drives.
public final class FocusRackWire: @unchecked Sendable {
    /// Process-local registry. Marks and armed state are never persisted.
    public static let shared = FocusRackWire()
    private let lock = NSLock()
    private var entries: [String: Entry] = [:]

    /// Creates an inert controller bound to the current native session owner, if present.
    public func create(connectionOwner: Int64, templatesJSON: String) -> String? {
        guard
            let session = Session(capture: { admitted in
                NikonAndroidFocusRackAccess.capture(
                    connectionOwner: connectionOwner, cadence: .standard, isAdmitted: admitted)
            })
        else { return nil }
        return create(session: session, templatesJSON: templatesJSON)
    }

    /// The SDK checks admission again at transport dispatch. A settings read may never
    /// reactivate the controller's lens permission, even while a command waits for the camera.
    struct Session {
        fileprivate let authority: Authority
        let movement: NikonFocusRackAccess
        let readSettings: @Sendable () async throws -> NikonFocusRackSafetySnapshot

        init?(capture: (@escaping @Sendable () -> Bool) -> NikonFocusRackAccess?) {
            let authority = Authority()
            guard let movement = capture({ authority.admitted }),
                let readSettings = capture({ authority.settingsReadAdmitted })?.refreshSafety
            else { return nil }
            self.authority = authority
            self.movement = movement
            self.readSettings = readSettings
        }
    }

    func create(
        session: Session, templatesJSON: String = "[]", clock: FocusRackClock = .monotonic
    ) -> String? {
        guard templatesJSON.utf8.count <= 65_536 else { return nil }
        let controller = FocusRackController(driver: session.movement, clock: clock)
        let entry = Entry(controller: controller, session: session, clock: clock)
        entry.loadTemplates(templatesJSON)
        let owner = UUID().uuidString
        lock.withLock { entries[owner] = entry }
        entry.start()
        return owner
    }

    /// Queues semantic intents in arrival order. Stop and authority loss also signal synchronously.
    public func step(owner: String, requestJSON: String) -> String? {
        guard requestJSON.utf8.count <= 16_384, let data = requestJSON.data(using: .utf8),
            let request = try? JSONDecoder().decode(Request.self, from: data),
            let entry = lock.withLock({ entries[owner] })
        else { return nil }
        if request.kind == "afSettingsAdmission" { return entry.admissionReply(request) }
        entry.submit(request)
        return entry.reply()
    }

    /// Revokes native activation before waiting for the controller's in-flight work to retire.
    public func close(owner: String) {
        lock.withLock { entries.removeValue(forKey: owner) }?.close()
    }

    private struct Request: Decodable, Sendable {
        let kind: String
        let observation: FocusRackObservation?
        let markID: String?
        let direction: FocusRackDirection?
        let expectedFrameSequence: Int64?
        let towardNear: Bool?
        let steps: Int?
        let transition: FocusRackTransition?
        let timingUpdate: FocusRackTimingUpdate?
        let template: FocusRackTemplate?
        let name: String?
        let calibrationJSON: String?
        let afSettings: SettingsInput?
        let afProperty: FocusAFProperty?
        let afChange: FocusAFSettingChange?
        let afFailure: String?
    }

    private struct SettingsInput: Decodable, Equatable, Sendable {
        let sessionID: String?
        var values: FocusAFSettingsValues
        let recording: Bool?
        let recordingPending: Bool
        let movie: Bool
        var foreground: Bool
        let focusIdle: Bool
        let focusResult: String?
        private var restorationFocusSettled: Bool {
            let result: PTPLiveViewFocusInfo.FocusResult =
                switch focusResult {
                case "FOCUSED": .focused
                case "NOT_FOCUSED": .notFocused
                default: .unknown
                }
            return values.permitsRestoration(focusResult: result)
        }
        let commandsIdle: Bool
        let frameSequence: Int64?
        let focusAfterSequence: Int64?

        private var postActionFocusIdle: Bool {
            guard focusIdle else { return false }
            guard let focusAfterSequence else { return true }
            return frameSequence.map { $0 > focusAfterSequence } == true
        }

        // New headers may arrive during readiness I/O; only changed safety facts revoke it.
        static func == (lhs: Self, rhs: Self) -> Bool {
            lhs.sessionID == rhs.sessionID && lhs.values == rhs.values
                && lhs.recording == rhs.recording && lhs.recordingPending == rhs.recordingPending
                && lhs.movie == rhs.movie && lhs.foreground == rhs.foreground
                && lhs.postActionFocusIdle == rhs.postActionFocusIdle
                && lhs.restorationFocusSettled == rhs.restorationFocusSettled
                && lhs.commandsIdle == rhs.commandsIdle
        }

        func observation(rack: FocusRackState?, ready: Bool) -> FocusAFSettingsObservation {
            .init(
                sessionID: sessionID, values: values, recording: recording,
                recordingPending: recordingPending, movie: movie, foreground: foreground,
                focusIdle: postActionFocusIdle && ready,
                restorationFocusSettled: restorationFocusSettled,
                commandsIdle: commandsIdle, rack: rack)
        }
    }

    fileprivate final class Authority: @unchecked Sendable {
        private let lock = NSLock()
        private var allowed = false
        private var revision = 0
        var admitted: Bool { lock.withLock { allowed } }
        var generation: Int { lock.withLock { revision } }
        private var safetyAllowed = false
        var settingsReadAdmitted: Bool { lock.withLock { safetyAllowed } }
        func setSettingsRead(_ value: Bool) { lock.withLock { safetyAllowed = value } }
        func cancelPending() { lock.withLock { revision += 1 } }
        @discardableResult func set(_ value: Bool) -> Bool {
            lock.withLock {
                let previous = allowed
                if allowed && !value { revision += 1 }
                allowed = value
                return previous
            }
        }
    }

    private final class Entry: @unchecked Sendable {
        let controller: FocusRackController
        let clock: FocusRackClock
        let readSettings: @Sendable () async throws -> NikonFocusRackSafetySnapshot
        let authority: Authority
        private let lock = NSLock()
        private var state: FocusRackState?
        private var error: String?
        private var calibrationJSON: String?
        private var templates: [FocusRackTemplate] = []
        private var tail: Task<Void, Never>?
        private var observer: Task<Void, Never>?
        private var closed = false
        private var wasRecording = false
        private var interfaceLocked = false
        private var externalFocusIdle = true
        private var afLease = FocusAFSettingsLease()
        private var afInput: SettingsInput?
        private var afRevision = 0
        private var afEffectReady = false
        private var afEffectOffered = false
        private var afSuspended = false
        private var afFailure: String?
        private var afSetupReady = false
        private var afSetupRequested = false
        private var afManualBeforeCapture: Set<FocusAFProperty> = []
        private var panelOpen = false
        private var pendingPanelCloses = 0
        private var timedReady: Bool {
            panelOpen && pendingPanelCloses == 0 && afSetupReady && !afSuspended
                && !afLease.needsService
        }

        init(controller: FocusRackController, session: Session, clock: FocusRackClock) {
            self.controller = controller
            self.clock = clock
            readSettings = session.readSettings
            authority = session.authority
        }

        func loadTemplates(_ json: String) {
            do {
                let decoded = try FocusRackTemplateCodec.decode(Data(json.utf8))
                lock.withLock { templates = decoded }
            } catch { lock.withLock { self.error = "Saved timing templates could not be loaded." } }
        }

        func start() {
            observer = Task { [weak self, controller] in
                var previousCalibration: FocusRackCalibration?
                for await state in await controller.states() {
                    guard let self, !Task.isCancelled else { return }
                    var saved: String?
                    if !state.busy, let checkpoint = await controller.calibrationCheckpoint(),
                        checkpoint != previousCalibration
                    {
                        saved = (try? FocusRackCalibrationCodec.encode(checkpoint))
                            .flatMap { String(data: $0, encoding: .utf8) }
                        if saved != nil { previousCalibration = checkpoint }
                    }
                    self.lock.withLock {
                        self.state = state
                        if let saved { self.calibrationJSON = saved }
                    }
                }
            }
        }

        func submit(_ request: Request) {
            let receivedAt = clock.now()
            lock.withLock {
                guard !closed else { return }
                if request.kind == "afSettingsComplete" || request.kind == "afSettingsDeferred" {
                    guard let change = request.afChange, change == afLease.pending else { return }
                }
                acceptSettingsInput(request.afSettings)
                if request.kind == "lockInterface" {
                    interfaceLocked = true
                    authority.cancelPending()
                    controller.lockInterface()
                    revokeSettingsRead()
                } else if request.kind == "unlockInterface" {
                    interfaceLocked = false
                    controller.unlockInterface()
                }
                if request.kind == "manualAFSetting", let property = request.afProperty {
                    if afSetupRequested { afManualBeforeCapture.insert(property) }
                    afLease.manualChange(property)
                    authority.cancelPending()
                    revokeSettingsRead()
                }
                if let observation = request.observation {
                    externalFocusIdle = observation.externalFocusIdle
                    let admitted =
                        timedReady && observation.connected
                        && observation.foregroundOwner && observation.externalFocusIdle
                    let wasAdmitted = authority.set(admitted)
                    if wasRecording && observation.recording == false {
                        authority.cancelPending()
                        controller.requestStop()
                    }
                    if let recording = observation.recording { wasRecording = recording }
                    if wasAdmitted && !admitted { controller.suspend() }
                }
                if request.kind == "resumeAFSettings" { afSuspended = false }
                if request.kind == "interrupt" {
                    afSuspended = true
                    afInput?.foreground = false
                    revokeSettingsRead()
                }
                if request.kind == "openPanel" {
                    guard !interfaceLocked,
                        FocusControlModePolicy.canChange(
                            rack: state, externalFocusIdle: externalFocusIdle)
                    else {
                        error = FocusRackError.movementPending.localizedDescription
                        return
                    }
                    afSetupRequested = true
                    afManualBeforeCapture.removeAll()
                    afSuspended = false
                    panelOpen = true
                    afSetupReady = false
                    revokeSettingsRead()
                }
                if request.kind == "stop" || request.kind == "externalFocus" {
                    authority.cancelPending()
                    controller.requestStop()
                }
                if request.kind == "closePanel" {
                    pendingPanelCloses += 1
                    afSetupRequested = false
                    afManualBeforeCapture.removeAll()
                    panelOpen = false
                    afSetupReady = false
                    afFailure = nil
                    revokeSettingsRead()
                    afLease.requestRestore()
                }
                if ["interrupt", "openPanel", "closePanel"].contains(request.kind) {
                    authority.set(false)
                    authority.cancelPending()
                    controller.suspend()
                }
                let generation = authority.generation
                let admittedAtReceipt = timedReady && !interfaceLocked
                let ticket = controller.makeIntentTicket()
                let previous = tail
                tail = Task { [weak self] in
                    await previous?.value
                    guard let self, !self.lock.withLock({ self.closed }),
                        [
                            "openPanel", "closePanel", "manualAFSetting",
                            "afSettingsComplete", "afSettingsDeferred", "resumeAFSettings",
                            "observe", "poll",
                        ].contains(request.kind)
                            || generation == self.authority.generation
                    else { return }
                    do {
                        try await self.apply(
                            request, receivedAt: receivedAt, ticket: ticket,
                            admittedAtReceipt: admittedAtReceipt)
                        await self.serviceSettings()
                        if request.kind != "observe" && request.kind != "poll" {
                            self.lock.withLock {
                                if !self.closed && generation == self.authority.generation {
                                    self.error = nil
                                }
                            }
                        }
                    } catch {
                        self.lock.withLock {
                            if !self.closed && generation == self.authority.generation {
                                self.error = error.localizedDescription
                            }
                        }
                    }
                }
            }
        }

        private func apply(
            _ request: Request, receivedAt: Double, ticket: FocusRackIntentTicket,
            admittedAtReceipt: Bool
        ) async throws {
            var observation = request.observation
            if observation != nil {
                observation?.frameAgeSeconds += max(
                    0, clock.now() - receivedAt)
            }
            if request.kind == "openPanel" || request.kind == "closePanel" {
                if var observation {
                    observation.foregroundOwner = false
                    await controller.observe(observation)
                }
                for await fresh in await controller.states() {
                    guard !fresh.busy, !fresh.capabilities.canStop else { continue }
                    guard request.kind == "closePanel" else { break }
                    // Stop can leave an activated chunk settling. Retire the marks only after
                    // its outcome (including a reconnect requirement) is in the ledger.
                    do {
                        try await controller.handle(.discardMarks)
                    } catch FocusRackError.referenceUnavailable {
                        // A newer lock or interruption revoked this ticket and publishes fresh state.
                        continue
                    }
                    let retired = await controller.snapshot()
                    lock.withLock {
                        state = retired
                        pendingPanelCloses -= 1
                    }
                    break
                }
                return
            }
            if request.kind == "lockInterface" || request.kind == "unlockInterface" { return }
            if request.kind == "manualAFSetting" || request.kind == "resumeAFSettings" { return }
            if request.kind == "afSettingsDeferred", let change = request.afChange {
                lock.withLock {
                    guard afLease.pending == change else { return }
                    afLease.deferChange(change)
                    afEffectReady = false
                }
                return
            }
            if request.kind == "afSettingsComplete", let change = request.afChange {
                lock.withLock {
                    guard afLease.pending == change else { return }
                    if let message = request.afFailure {
                        afLease.fail(change, message: message)
                    } else if let input = request.afSettings ?? afInput,
                        let sessionID = input.sessionID
                    {
                        if input.movie {
                            afLease.confirm(change, sessionID: sessionID, values: input.values)
                        } else if change.restoring {
                            // A photo readback cannot confirm a movie write. Compare again in video.
                            afLease.deferChange(change)
                        } else {
                            afLease.fail(
                                change,
                                message: FocusAFSettingsError.unavailable.localizedDescription)
                        }
                    }
                    afEffectReady = false
                }
                return
            }
            let monitoring = [
                "poll", "observe", "loadCalibration", "stop", "interrupt",
                "externalFocus", "pause",
            ].contains(request.kind)
            try lock.withLock {
                if !monitoring && (!admittedAtReceipt || !timedReady || interfaceLocked) {
                    throw FocusRackError.referenceUnavailable
                }
                if !timedReady { observation?.foregroundOwner = false }
            }
            let intent: FocusRackIntent
            switch request.kind {
            case "loadCalibration":
                guard let json = request.calibrationJSON else {
                    throw FocusRackError.invalidConfiguration
                }
                try await controller.loadCalibration(
                    FocusRackCalibrationCodec.decode(Data(json.utf8)))
                return
            case "poll", "observe":
                if let observation { await controller.observe(observation) }
                return
            case "capture":
                guard let id = request.markID, let sequence = request.expectedFrameSequence else {
                    throw FocusRackError.invalidConfiguration
                }
                intent = .capture(markID: id, expectedFrameSequence: sequence)
            case "nudge":
                intent = .nudge(towardNear: request.towardNear ?? false, steps: request.steps ?? 1)
            case "goTo": intent = .goTo(markID: request.markID ?? "")
            case "calibrate": intent = .calibrate
            case "run":
                guard let direction = request.direction else {
                    throw FocusRackError.invalidConfiguration
                }
                intent = .run(direction: direction)
            case "updateTiming":
                guard let update = request.timingUpdate else {
                    throw FocusRackError.invalidConfiguration
                }
                intent = .updateTiming(update)
            case "timing":
                guard let transition = request.transition else {
                    throw FocusRackError.invalidConfiguration
                }
                intent = .setTransition(transition)
            case "primary": intent = .performPrimary
            case "pause": intent = .pause
            case "resume": intent = .resume
            case "stop": return  // Already published synchronously at request receipt.
            case "reset": intent = .reset
            case "externalFocus": intent = .externalFocusAction
            case "interrupt": return
            case "loadTemplate":
                guard let template = request.template else {
                    throw FocusRackError.invalidConfiguration
                }
                intent = .applyTemplate(template)
            case "saveTemplate":
                let state = await controller.snapshot()
                let template = try FocusRackTemplateCodec.validate(
                    FocusRackTemplate(name: request.name ?? "", transition: state.transition))
                let candidate = lock.withLock {
                    templates.filter { $0.name != template.name } + [template]
                }
                _ = try FocusRackTemplateCodec.encode(candidate)
                lock.withLock { templates = candidate }
                return
            case "deleteTemplate":
                lock.withLock { templates.removeAll { $0.name == request.name } }
                return
            default: throw FocusRackError.invalidConfiguration
            }
            try await controller.handle(intent, observation: observation, ticket: ticket)
        }

        // A change already offered to the shell awaits its completion or deferral.
        private func revokeSettingsRead() {
            afRevision += 1
            afEffectReady = false
            if !afEffectOffered, let change = afLease.pending { afLease.deferChange(change) }
            authority.setSettingsRead(false)
        }

        // All ownership mutation and comparisons share the entry lock; I/O stays outside it.
        private func acceptSettingsInput(_ input: SettingsInput?) {
            guard let input else { return }
            if afInput?.sessionID != input.sessionID {
                afSetupRequested = false
                afManualBeforeCapture.removeAll()
                if afInput != nil {
                    panelOpen = false
                    afSetupReady = false
                    authority.set(false)
                    authority.cancelPending()
                    controller.invalidate(reason: "Camera session changed. Reset both marks.")
                }
            }
            if input != afInput { revokeSettingsRead() }
            if let owner = afLease.sessionID, input.sessionID != owner {
                afLease.abandon()
                afEffectReady = false
                afSetupReady = false
                afFailure = nil
            }
            afInput = input
            afLease.observe(input.values, movie: input.movie)
        }

        private func requestSettings() throws {
            // Reopening waits for the closing panel's reserved write before recapturing setup.
            guard afSetupRequested, afLease.pending == nil else { return }
            defer {
                afSetupRequested = false
                afManualBeforeCapture.removeAll()
            }
            afSetupReady = false
            afFailure = nil
            afEffectReady = false
            guard let input = afInput, let sessionID = input.sessionID else {
                afFailure = FocusAFSettingsError.unavailable.localizedDescription
                throw FocusAFSettingsError.unavailable
            }
            do {
                try afLease.requestTimedRack(sessionID: sessionID, values: input.values)
                for property in afManualBeforeCapture { afLease.manualChange(property) }
            } catch {
                afFailure = error.localizedDescription
                throw error
            }
            authority.set(false)
        }

        private func serviceSettings() async {
            let current = await controller.snapshot()
            let start: (SettingsInput, Int)? = lock.withLock {
                state = current
                guard !closed, pendingPanelCloses == 0, !afSuspended, !interfaceLocked else {
                    return nil
                }
                if afSetupRequested {
                    do { try requestSettings() } catch {
                        self.error = error.localizedDescription
                        return nil
                    }
                }
                guard !afSetupRequested, afLease.needsService, afLease.pending == nil,
                    afFailure == nil, let input = afInput
                else { return nil }
                _ = afLease.nextChange(input.observation(rack: current, ready: false))
                if !afLease.needsService {
                    if panelOpen { afSetupReady = true }
                    return nil
                }
                guard
                    input.observation(rack: current, ready: true).permitsWrite(
                        restoring: afLease.restoring)
                else { return nil }
                authority.set(false)
                authority.setSettingsRead(true)
                return (input, afRevision)
            }
            guard let (input, revision) = start else { return }
            do {
                let safety = try await readSettings()
                let change: FocusAFSettingChange? = lock.withLock {
                    authority.setSettingsRead(false)
                    guard !closed, revision == afRevision, afInput == input else { return nil }
                    let values = FocusAFSettingsValues(
                        mode: safety.focusMode, area: safety.focusArea,
                        subject: safety.focusSubject)
                    guard safety.movieMode, values == input.values else {
                        afLease.observe(values, movie: safety.movieMode)
                        return nil
                    }
                    let change = afLease.nextChange(input.observation(rack: current, ready: true))
                    afEffectOffered = false
                    if !afLease.needsService && panelOpen { afSetupReady = true }
                    return change
                }
                guard let change else { return }
                // A real configuration write can activate AF. Invalidate the relative rack first.
                try await controller.handle(.externalFocusAction)
                let invalidated = await controller.snapshot()
                lock.withLock {
                    state = invalidated
                    guard !closed, revision == afRevision, let latest = afInput,
                        afLease.allows(
                            change, observation: latest.observation(rack: invalidated, ready: true))
                    else {
                        afLease.deferChange(change)
                        return
                    }
                    afEffectReady = true
                }
            } catch {
                lock.withLock {
                    authority.setSettingsRead(false)
                    guard !closed, revision == afRevision else { return }
                    afLease.failPreparation(message: error.localizedDescription)
                }
            }
        }

        func admissionReply(_ request: Request) -> String? {
            lock.withLock {
                guard !closed, let change = request.afChange, change == afLease.pending,
                    let input = request.afSettings, input.sessionID == change.sessionID
                else { return "{\"allowed\":false}" }
                acceptSettingsInput(input)
                let allowed =
                    afEffectReady && !afSuspended && !interfaceLocked
                    && afLease.allows(
                        change, observation: input.observation(rack: state, ready: true))
                return "{\"allowed\":\(allowed)}"
            }
        }

        func reply() -> String? {
            lock.withLock {
                struct Reply: Encodable {
                    let state: FocusRackState?
                    let phaseTitle: String?
                    let playbackDetail: String?
                    let error: String?
                    let templates: [FocusRackTemplate]
                    let templatesJSON: String
                    let calibrationJSON: String?
                    let canChangeFocusMode: Bool
                    let modeSwitchPending: Bool
                    let afSettingsChange: FocusAFSettingChange?
                    let afSettingsExpectedValues: FocusAFSettingsValues?
                    let afSettingsPending: Bool
                    let afSettingsRestoring: Bool
                    let canYieldToPhotoFocus: Bool
                    let afSettingsReady: Bool
                    let afSettingsFailure: String?
                }
                var projectedState = state
                if interfaceLocked || !timedReady {
                    var capabilities = FocusRackCapabilities()
                    capabilities.canEditTiming = false
                    capabilities.canPause = state?.capabilities.canPause == true
                    capabilities.canStop = state?.capabilities.canStop == true
                    projectedState?.capabilities = capabilities
                    if projectedState?.primary.kind != "pause" {
                        projectedState?.primary.enabled = false
                    }
                    projectedState?.pullAToB?.enabled = false
                    projectedState?.pullBToA?.enabled = false
                    projectedState?.calibration?.enabled = false
                }
                guard let saved = try? FocusRackTemplateCodec.encode(templates),
                    let json = String(data: saved, encoding: .utf8),
                    let data = try? JSONEncoder().encode(
                        Reply(
                            state: projectedState, phaseTitle: projectedState?.phase.title,
                            playbackDetail: projectedState?.playbackDetail, error: error,
                            templates: templates, templatesJSON: json,
                            calibrationJSON: calibrationJSON,
                            canChangeFocusMode: !interfaceLocked && pendingPanelCloses == 0
                                && afLease.pending == nil
                                && FocusControlModePolicy.canChange(
                                    rack: state, externalFocusIdle: externalFocusIdle),
                            modeSwitchPending: pendingPanelCloses > 0,
                            afSettingsChange: afEffectReady ? afLease.pending : nil,
                            afSettingsExpectedValues: afEffectReady ? afInput?.values : nil,
                            afSettingsPending: afSetupRequested || afLease.needsService,
                            afSettingsRestoring: afLease.restoring,
                            canYieldToPhotoFocus: !afSetupRequested && afLease.canYieldToPhotoFocus,
                            afSettingsReady: afSetupReady,
                            afSettingsFailure: afFailure ?? afLease.failure
                        ))
                else { return nil }
                if afEffectReady && afLease.pending != nil { afEffectOffered = true }
                return String(data: data, encoding: .utf8)
            }
        }

        func close() {
            let previous: Task<Void, Never>? = lock.withLock {
                closed = true
                afSetupRequested = false
                afManualBeforeCapture.removeAll()
                afLease.abandon()
                authority.setSettingsRead(false)
                authority.set(false)
                authority.cancelPending()
                controller.invalidate(reason: "Camera owner retired.")
                observer?.cancel()
                return tail
            }
            Task { [controller] in
                await previous?.value
                await controller.close()
            }
        }
    }
}
