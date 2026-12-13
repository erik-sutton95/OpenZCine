import Foundation
import OpenZCineCore
import Testing

@testable import OpenZCineAndroidFacade

extension FocusRackWire {
    fileprivate func create(driver: NikonFocusRackAccess, clock: FocusRackClock = .monotonic)
        -> String?
    {
        guard let session = Session(capture: { _ in driver }) else { return nil }
        return create(session: session, clock: clock)
    }
}

private final class RackWireCamera: @unchecked Sendable {
    private let lock = NSLock()
    private var events: [String] = []
    private var stopped: Set<Int64> = []
    var log: [String] { lock.withLock { events } }
    var driver: NikonFocusRackAccess {
        .init(
            isCurrent: { true },
            prepareRun: { [self] run in
                lock.withLock {
                    events.append("prepare")
                    return !stopped.contains(run)
                }
            },
            requestStop: { [self] run in
                lock.withLock {
                    stopped.insert(run)
                    events.append("stop")
                }
            },
            driveChunk: { [self] run, _, _ in
                let admitted = lock.withLock {
                    if stopped.contains(run) { return false }
                    events.append("drive")
                    return true
                }
                if !admitted { return .cancelledBeforeActivation }
                try? await Task.sleep(for: .milliseconds(15))
                return lock.withLock { stopped.contains(run) ? .cancelledReady : .complete }
            },
            refreshSafety: {
                try .init(
                    reported: .init(
                        focalLength: "70", focalMinX100: 3500,
                        focalMaxX100: 10000, apertureMinX100: 280, focusMode: "AF-S",
                        focusArea: "Single-point AF", focusSubject: "Off", captureSelector: .video))
            })
    }
}

private struct RackWireReply: Decodable {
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
    let afSettingsPending: Bool
    let afSettingsRestoring: Bool
    let canYieldToPhotoFocus: Bool
    let afSettingsReady: Bool
    let afSettingsFailure: String?
}

private func rackWireReply(
    _ wire: FocusRackWire, _ owner: String, kind: String = "poll",
    fields: [String: Any] = [:]
) throws -> RackWireReply {
    var request = fields
    request["kind"] = kind
    let requestData = try JSONSerialization.data(withJSONObject: request)
    let requestJSON = try #require(String(data: requestData, encoding: .utf8))
    let json = try #require(wire.step(owner: owner, requestJSON: requestJSON))
    return try JSONDecoder().decode(RackWireReply.self, from: Data(json.utf8))
}

private func waitForRackWire(
    _ wire: FocusRackWire, _ owner: String, fields: [String: Any] = [:],
    predicate: (RackWireReply) -> Bool
) async throws -> RackWireReply {
    // Photo-processing suites share the executor and can delay these asynchronous replies.
    let clock = ContinuousClock()
    let deadline = clock.now.advanced(by: .seconds(10))
    while clock.now < deadline {
        let reply = try rackWireReply(wire, owner, fields: fields)
        if predicate(reply) { return reply }
        try await Task.sleep(for: .milliseconds(10))
    }
    let reply = try rackWireReply(wire, owner, fields: fields)
    if predicate(reply) { return reply }
    Issue.record("Shared rack wire did not reach the expected state")
    return reply
}

@Test func rackProductionWireStoresOnlyValidatedTimingAndNeverStartsOnTemplateLoad() async throws {
    let camera = RackWireCamera()
    let wire = FocusRackWire()
    let owner = try #require(
        wire.create(
            driver: camera.driver,
            clock: .init(now: { 100 }, sleep: { _ in try await Task.sleep(for: .milliseconds(5)) }))
    )
    defer { wire.close(owner: owner) }
    try await openTimedRack(wire, owner)
    let transition: [String: Any] = [
        "fromMark": "B", "toMark": "A", "duration": 24,
        "delay": 2, "easing": "linear",
    ]
    _ = try rackWireReply(wire, owner, kind: "timing", fields: ["transition": transition])
    _ = try rackWireReply(wire, owner, kind: "saveTemplate", fields: ["name": "  Slow  "])
    let saved = try await waitForRackWire(wire, owner) { $0.templates.count == 1 }
    #expect(saved.templates.first?.name == "Slow")
    #expect(saved.templates.first?.transition.duration == 24)
    #expect(saved.templates.first?.transition.delay == 2)
    let keys = Set(
        try #require(
            JSONSerialization.jsonObject(with: Data(saved.templatesJSON.utf8)) as? [[String: Any]]
        ).first?.keys.map { $0 } ?? [])
    #expect(keys == ["name", "transition"])
    #expect(!saved.templatesJSON.contains("stepPosition"))
    #expect(!saved.templatesJSON.contains("phase"))
    _ = try rackWireReply(
        wire, owner, kind: "loadTemplate",
        fields: ["template": ["name": "Slow", "transition": transition]])
    let loaded = try await waitForRackWire(wire, owner) { $0.state?.transition.duration == 24 }
    #expect(loaded.state?.program.marks.isEmpty == true)
    #expect(loaded.state?.busy == false)
    #expect(camera.log.isEmpty)
}

@Test func rackProductionWireRejectsMalformedAndRetiredOwnersWithoutMovement() async throws {
    let camera = RackWireCamera()
    let wire = FocusRackWire()
    let owner = try #require(
        wire.create(
            driver: camera.driver,
            clock: .init(now: { 100 }, sleep: { _ in try await Task.sleep(for: .milliseconds(5)) }))
    )
    #expect(wire.step(owner: owner, requestJSON: "not JSON") == nil)
    #expect(wire.step(owner: owner, requestJSON: String(repeating: " ", count: 16_385)) == nil)
    _ = try rackWireReply(wire, owner, kind: "run", fields: ["direction": "aToB"])
    _ = try await waitForRackWire(wire, owner) { $0.error != nil }
    wire.close(owner: owner)
    #expect(
        wire.step(owner: owner, requestJSON: "{\"kind\":\"run\",\"direction\":\"aToB\"}") == nil)
    #expect(camera.log.isEmpty)
}

@Test(arguments: ["stop", "recordingStop", "interrupt", "ownershipLoss"])
func rackProductionWireStopDiscardsQueuedMovementBeforeItCanRearm(kind: String) async throws {
    let recordingStop = kind == "recordingStop"
    let camera = RackWireCamera()
    let wire = FocusRackWire()
    let owner = try #require(
        wire.create(
            driver: camera.driver,
            clock: .init(now: { 100 }, sleep: { _ in try await Task.sleep(for: .milliseconds(5)) }))
    )
    defer { wire.close(owner: owner) }
    try await openTimedRack(wire, owner, session: "fake-owner")
    var observation: [String: Any] = [
        "sessionID": "fake-owner", "connected": true, "foregroundOwner": true,
        "recording": recordingStop, "frameSequence": 1, "frameAgeSeconds": 0,
        "externalFocusRevision": 0, "externalFocusIdle": true,
        "focus": ["trackingAFActive": false, "subjectDetectionActive": false, "boxCount": 0],
    ]
    for sequence in 1...20 {
        observation["frameSequence"] = sequence
        _ = try rackWireReply(wire, owner, kind: "observe", fields: ["observation": observation])
        try await Task.sleep(for: .milliseconds(10))
    }
    let ready = try await waitForRackWire(wire, owner) { $0.state?.capabilities.canNudge == true }
    #expect(ready.state?.capabilities.canNudge == true)
    for _ in 0..<100 {
        _ = try rackWireReply(
            wire, owner, kind: "nudge", fields: ["towardNear": false, "steps": 4])
    }
    let revocationBoundary = camera.log.count
    if recordingStop {
        observation["recording"] = false
        observation["frameSequence"] = 21
        _ = try rackWireReply(wire, owner, kind: "observe", fields: ["observation": observation])
    } else if kind == "ownershipLoss" {
        observation["foregroundOwner"] = false
        observation["frameSequence"] = 21
        _ = try rackWireReply(wire, owner, kind: "observe", fields: ["observation": observation])
    } else {
        _ = try rackWireReply(wire, owner, kind: kind)
    }
    _ = try await waitForRackWire(wire, owner) { $0.state?.busy == false }
    try await Task.sleep(for: .milliseconds(100))
    let revocation = camera.log.dropFirst(revocationBoundary)
    if let stop = revocation.firstIndex(of: "stop") {
        #expect(!revocation.suffix(from: stop + 1).contains("drive"))
    } else {
        #expect(!revocation.contains("drive"))
    }
}

@Test func rackWireQueuedFieldEditsPreserveFastestWithoutWaitingForSnapshots() async throws {
    let camera = RackWireCamera()
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver))
    defer { wire.close(owner: owner) }
    try await openTimedRack(wire, owner)
    _ = try rackWireReply(
        wire, owner, kind: "updateTiming",
        fields: ["timingUpdate": ["durationMode": "fastest"]])
    _ = try rackWireReply(
        wire, owner, kind: "updateTiming",
        fields: ["timingUpdate": ["delay": 2, "direction": "bToA"]])
    let reply = try await waitForRackWire(wire, owner) {
        $0.state?.transition.delay == 2 && $0.state?.direction == .bToA
    }
    #expect(reply.state?.transition.durationMode == .fastest)
    #expect(reply.playbackDetail == "Fastest")
    #expect(reply.state?.transition.duration == 3)
    #expect(camera.log.isEmpty)
}

@Test func directRunWireRequiresOneTypedDirectionAndNeverRepositions() async throws {
    let camera = RackWireCamera()
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver))
    defer { wire.close(owner: owner) }
    try await openTimedRack(wire, owner)
    _ = try rackWireReply(wire, owner, kind: "run", fields: ["direction": "bToA"])
    let reply = try await waitForRackWire(wire, owner) { $0.error != nil }
    #expect(reply.error != nil)
    #expect(camera.log.isEmpty)
    #expect(wire.step(owner: owner, requestJSON: #"{"kind":"run","direction":"bad"}"#) == nil)
}

@Test func rackWireRestoresValidatedCalibrationAcrossOwnersWithoutMarksOrMovement() async throws {
    let camera = RackWireCamera()
    let wire = FocusRackWire()
    let calibration = FocusRackCalibration(
        key: .init(
            cameraID: "fixture-body", transport: "usb", lens: "35-100mm f/2.8",
            focalLength: "70", focusMode: "AF-S", focusArea: "Single-point AF", focusSubject: "Off"),
        commandDurations: [64: 0.12, 128: 0.08])
    let encoded = try #require(
        String(data: FocusRackCalibrationCodec.encode(calibration), encoding: .utf8))
    var checkpoint = encoded
    for _ in 0..<2 {
        let owner = try #require(wire.create(driver: camera.driver))
        _ = try rackWireReply(
            wire, owner, kind: "loadCalibration", fields: ["calibrationJSON": checkpoint])
        let reply = try await waitForRackWire(wire, owner) { $0.calibrationJSON != nil }
        checkpoint = try #require(reply.calibrationJSON)
        #expect(try FocusRackCalibrationCodec.decode(Data(checkpoint.utf8)) == calibration)
        #expect(reply.state?.program.marks.isEmpty == true)
        #expect(reply.state?.captures.isEmpty == true)
        #expect(reply.state?.busy == false)
        #expect(!checkpoint.contains("stepPosition"))
        #expect(!checkpoint.contains("sessionID"))
        #expect(camera.log.isEmpty)
        wire.close(owner: owner)
    }
}

@Test func rackWireRejectsInvalidCalibrationWithoutReplacingTheSavedCheckpoint() async throws {
    let camera = RackWireCamera()
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver))
    defer { wire.close(owner: owner) }
    let calibration = FocusRackCalibration(
        key: .init(
            cameraID: "fixture-body", transport: "usb", lens: "35-100mm f/2.8",
            focalLength: "70", focusMode: "AF-S", focusArea: "Single-point AF", focusSubject: "Off"),
        commandDurations: [128: 0.08])
    let encoded = try #require(
        String(data: FocusRackCalibrationCodec.encode(calibration), encoding: .utf8))
    _ = try rackWireReply(
        wire, owner, kind: "loadCalibration", fields: ["calibrationJSON": encoded])
    _ = try await waitForRackWire(wire, owner) { $0.calibrationJSON != nil }
    _ = try rackWireReply(
        wire, owner, kind: "loadCalibration", fields: ["calibrationJSON": "{\"version\":999}"])
    let reply = try await waitForRackWire(wire, owner) { $0.error != nil }
    let retained = try #require(reply.calibrationJSON)
    #expect(try FocusRackCalibrationCodec.decode(Data(retained.utf8)) == calibration)
    #expect(reply.state?.program.marks.isEmpty == true)
    #expect(camera.log.isEmpty)
}

/// Keep frame freshness independent of host load while a native chunk is held.
private final class RackWireTime: @unchecked Sendable {
    private let lock = NSLock()
    private var timestamp: Double = 100
    func nextFrame() { lock.withLock { timestamp += 0.02 } }
    var clock: FocusRackClock {
        .init(now: { [self] in lock.withLock { timestamp } }, sleep: FocusRackClock.monotonic.sleep)
    }
}

private func rackWireObservation(sequence: Int) -> [String: Any] {
    [
        "sessionID": "af-settings-owner", "connected": true, "foregroundOwner": true,
        "recording": false, "frameSequence": sequence, "frameAgeSeconds": 0,
        "externalFocusRevision": 0, "externalFocusIdle": true,
        "focus": ["trackingAFActive": false, "subjectDetectionActive": false, "boxCount": 0],
    ]
}

private func waitForNudge(_ wire: FocusRackWire, _ owner: String) async throws {
    let observation = rackWireObservation(sequence: 1)
    _ = try rackWireReply(wire, owner, kind: "observe", fields: ["observation": observation])
    let ready = try await waitForRackWire(wire, owner) { $0.state?.capabilities.canNudge == true }
    try #require(ready.state?.capabilities.canNudge == true)
}

@Test func rackWireClosedPanelAndLockedInterfaceCannotStartMotion() async throws {
    let camera = AFSettingsWireCamera(values: .timedRack)
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver, clock: RackWireTime().clock))
    defer { wire.close(owner: owner) }
    let fields = afWireFields(camera)
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: fields)
    _ = try await waitForRackWire(wire, owner) { $0.afSettingsReady }
    try await waitForNudge(wire, owner)
    for kind in ["lockInterface", "closePanel"] {
        _ = try rackWireReply(wire, owner, kind: kind, fields: fields)
        _ = try rackWireReply(wire, owner, kind: "nudge", fields: fields)
        let reply = try await waitForRackWire(wire, owner) { $0.error != nil }
        #expect(reply.state?.capabilities.canNudge != true)
        #expect(reply.state?.capabilities.canAutofocus != true)
        #expect(camera.drives == 0)
        if kind == "lockInterface" {
            #expect(!reply.canChangeFocusMode)
            _ = try rackWireReply(wire, owner, kind: "unlockInterface", fields: fields)
        }
    }
}

private final class HeldModeDrive: @unchecked Sendable {
    private let lock = NSLock()
    private var continuation: CheckedContinuation<NikonFocusRackDriveOutcome, Never>?
    var hasStarted: Bool { lock.withLock { continuation != nil } }
    func drive() async -> NikonFocusRackDriveOutcome {
        await withCheckedContinuation { continuation in
            lock.withLock { self.continuation = continuation }
        }
    }
    func release(_ outcome: NikonFocusRackDriveOutcome = .complete) {
        let held = lock.withLock {
            let held = continuation
            continuation = nil
            return held
        }
        held?.resume(returning: outcome)
    }

    var driver: NikonFocusRackAccess {
        let base = RackWireCamera().driver
        return NikonFocusRackAccess(
            isCurrent: base.isCurrent, prepareRun: base.prepareRun, requestStop: base.requestStop,
            driveChunk: { [self] _, _, _ in await drive() }, refreshSafety: base.refreshSafety)
    }
}

@Test(arguments: [NikonFocusRackDriveOutcome.complete, .cancelledUnconfirmed])
func rackWireClosingDuringDriveWaitsForSettlementBeforeReleasingMarks(
    outcome: NikonFocusRackDriveOutcome
) async throws {
    let held = HeldModeDrive()
    let wire = FocusRackWire()
    let time = RackWireTime()
    let owner = try #require(wire.create(driver: held.driver, clock: time.clock))
    defer {
        held.release()
        wire.close(owner: owner)
    }
    try await openTimedRack(wire, owner)
    try await waitForNudge(wire, owner)
    time.nextFrame()
    _ = try rackWireReply(
        wire, owner, kind: "capture",
        fields: [
            "observation": rackWireObservation(sequence: 2), "markID": "A",
            "expectedFrameSequence": 2,
        ])
    _ = try await waitForRackWire(wire, owner) { $0.state?.program.marks.count == 1 }
    _ = try rackWireReply(wire, owner, kind: "nudge", fields: ["steps": 2])
    _ = try await waitForRackWire(wire, owner) { _ in held.hasStarted }
    let closing = try rackWireReply(wire, owner, kind: "closePanel")
    #expect(closing.modeSwitchPending)
    let settling = try await waitForRackWire(wire, owner) { $0.state?.phase == .stopping }
    #expect(!settling.canChangeFocusMode && settling.afSettingsChange == nil)
    held.release(outcome)
    let settled = try await waitForRackWire(wire, owner) {
        !$0.modeSwitchPending && $0.state?.busy == false
    }
    #expect(settled.state?.program.marks.isEmpty == true)
    #expect(settled.state?.captures.isEmpty == true)
    if outcome == .cancelledUnconfirmed {
        #expect(settled.state?.reconnectRequired == true)
        #expect(!settled.canChangeFocusMode)
        let reopened = try rackWireReply(wire, owner, kind: "openPanel")
        #expect(reopened.state?.reconnectRequired == true)
        #expect(!reopened.afSettingsReady && !reopened.afSettingsPending)
    } else {
        try await openTimedRack(wire, owner)
        let reopened = try rackWireReply(wire, owner)
        #expect(reopened.state?.program.marks.isEmpty == true)
        #expect(reopened.state?.stepPosition == 0)
    }
    #expect(!held.hasStarted)
}

@Test func rackWireLockedMoveStillAllowsPauseAndStopButCannotResume() async throws {
    let held = HeldModeDrive()
    let wire = FocusRackWire()
    let time = RackWireTime()
    let owner = try #require(wire.create(driver: held.driver, clock: time.clock))
    defer {
        held.release()
        wire.close(owner: owner)
    }
    try await openTimedRack(wire, owner)
    try await waitForNudge(wire, owner)
    _ = try rackWireReply(wire, owner, kind: "nudge", fields: ["steps": 2])
    _ = try await waitForRackWire(wire, owner) { _ in held.hasStarted }
    let locked = try rackWireReply(wire, owner, kind: "lockInterface")
    #expect(!locked.canChangeFocusMode)
    _ = try rackWireReply(wire, owner, kind: "pause")
    _ = try await waitForRackWire(wire, owner) { $0.state?.phase == .pausing }
    held.release()
    let paused = try await waitForRackWire(wire, owner) { $0.state?.phase == .paused }
    #expect(paused.phaseTitle == "Paused")
    #expect(paused.state?.capabilities.canStop == true)
    #expect(paused.state?.capabilities.canResume == false)
    _ = try rackWireReply(wire, owner, kind: "resume")
    _ = try await waitForRackWire(wire, owner) { $0.error != nil }
    _ = try rackWireReply(wire, owner, kind: "stop")
    _ = try await waitForRackWire(wire, owner) { $0.state?.phase == .stopped }
    _ = try rackWireReply(wire, owner, kind: "unlockInterface")
    #expect(!held.hasStarted)
}

private final class AFSettingsWireCamera: @unchecked Sendable {
    private let lock = NSLock()
    private var current = FocusAFSettingsValues(mode: "AF-C", area: "Wide-L", subject: "People")
    private var driveCount = 0
    private var safetyFails = false
    private var holdRead = false
    private var heldRead: CheckedContinuation<Void, Never>?
    var safetyReadHeld: Bool { lock.withLock { heldRead != nil } }
    func holdNextSafetyRead() { lock.withLock { holdRead = true } }
    func releaseSafetyRead() {
        let held = lock.withLock {
            let held = heldRead
            heldRead = nil
            return held
        }
        held?.resume()
    }
    private func waitForSafetyRead() async {
        let hold = lock.withLock {
            let hold = holdRead
            holdRead = false
            return hold
        }
        if hold {
            await withCheckedContinuation { continuation in
                lock.withLock { heldRead = continuation }
            }
        }
    }
    var failSafety: Bool {
        get { lock.withLock { safetyFails } }
        set { lock.withLock { safetyFails = newValue } }
    }
    init(values: FocusAFSettingsValues = .init(mode: "AF-C", area: "Wide-L", subject: "People")) {
        current = values
    }
    var values: FocusAFSettingsValues { lock.withLock { current } }
    var drives: Int { lock.withLock { driveCount } }
    func manualArea(_ value: String) { lock.withLock { current.area = value } }
    func apply(_ change: FocusAFSettingChange) {
        lock.withLock {
            switch change.property {
            case .mode: current.mode = change.value
            case .area: current.area = change.value
            case .subject: current.subject = change.value
            }
        }
    }
    var driver: NikonFocusRackAccess {
        .init(
            isCurrent: { true }, prepareRun: { _ in true }, requestStop: { _ in },
            driveChunk: { [self] _, _, _ in
                lock.withLock { driveCount += 1 }
                return .complete
            },
            refreshSafety: { [self] in
                await waitForSafetyRead()
                if failSafety { throw NikonFocusRackAccessError.safetyUnavailable }
                let values = values
                return try .init(
                    reported: .init(
                        focalLength: "70", focalMinX100: 3500,
                        focalMaxX100: 10000, apertureMinX100: 280, focusMode: values.mode,
                        focusArea: values.area, focusSubject: values.subject,
                        captureSelector: .video))
            })
    }
}

@Test func rackWireSettingsReadNeverAdmitsAQueuedLensMove() async throws {
    let camera = AFSettingsWireCamera(values: .init(mode: "AF-F", area: "Auto", subject: "Off"))
    camera.holdNextSafetyRead()
    let wire = FocusRackWire()
    let session = try #require(
        FocusRackWire.Session { admitted in
            NikonFocusRackAccess(
                isCurrent: admitted, prepareRun: { _ in admitted() }, requestStop: { _ in },
                driveChunk: { run, near, pulses in
                    guard admitted() else { return .cancelledBeforeActivation }
                    return await camera.driver.driveChunk(run, near, pulses)
                },
                refreshSafety: {
                    guard admitted() else { throw NikonFocusRackAccessError.authorityExpired }
                    return try await camera.driver.refreshSafety()
                })
        })
    let owner = try #require(wire.create(session: session, clock: RackWireTime().clock))
    defer {
        camera.releaseSafetyRead()
        wire.close(owner: owner)
    }
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: afWireFields(camera))
    _ = try await waitForRackWire(wire, owner) {
        camera.safetyReadHeld || $0.afSettingsFailure != nil
    }
    try #require(camera.safetyReadHeld)
    #expect(!session.movement.prepareRun(1))
    let outcome = await session.movement.driveChunk(1, false, 16)
    #expect(outcome == .cancelledBeforeActivation)
    #expect(camera.drives == 0)
    camera.releaseSafetyRead()
    let ready = try await waitForRackWire(wire, owner) { $0.afSettingsChange != nil }
    let setup = try #require(ready.afSettingsChange)
    #expect(setup.value == "AF-S")
    try completeAFWireChange(setup, camera: camera, wire: wire, owner: owner)
    _ = try await waitForRackWire(wire, owner) { $0.afSettingsReady }
    try await waitForNudge(wire, owner)
    _ = try rackWireReply(wire, owner, kind: "nudge")
    _ = try await waitForRackWire(wire, owner) { $0.state?.stepPosition == 1 }
    #expect(camera.drives == 1)
    _ = try rackWireReply(
        wire, owner, kind: "observe", fields: afWireFields(camera, session: "replacement"))
    #expect(!session.movement.isCurrent())
}

@Test(arguments: ["Wide-L", "Wide-S"])
func rackWireManualChoiceBeforeDeferredSetupCaptureRemainsReleased(area: String) async throws {
    let camera = AFSettingsWireCamera()
    camera.holdNextSafetyRead()
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver))
    defer {
        camera.releaseSafetyRead()
        wire.close(owner: owner)
    }
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: afWireFields(camera))
    _ = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) { _ in
        camera.safetyReadHeld
    }
    camera.manualArea(area)
    var fields = afWireFields(camera)
    fields["afProperty"] = "area"
    _ = try rackWireReply(wire, owner, kind: "manualAFSetting", fields: fields)
    camera.releaseSafetyRead()
    for _ in 0..<3 {
        let reply = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
            $0.afSettingsChange != nil || (!$0.afSettingsPending)
        }
        guard let change = reply.afSettingsChange else { break }
        #expect(change.property != .area)
        try completeAFWireChange(change, camera: camera, wire: wire, owner: owner)
        _ = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
            $0.afSettingsChange?.id != change.id
        }
    }
    _ = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        $0.afSettingsReady && !$0.afSettingsPending
    }
    #expect(camera.values.area == area)
    #expect(camera.drives == 0)
}

@Test func rackWireCloseRetiresSetupBeforeDeferredCapture() async throws {
    let camera = AFSettingsWireCamera()
    camera.holdNextSafetyRead()
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver))
    defer {
        camera.releaseSafetyRead()
        wire.close(owner: owner)
    }
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: afWireFields(camera))
    _ = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) { _ in
        camera.safetyReadHeld
    }
    _ = try rackWireReply(wire, owner, kind: "closePanel", fields: afWireFields(camera))
    camera.releaseSafetyRead()
    let closed = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        !$0.afSettingsPending
    }
    #expect(closed.afSettingsChange == nil)
    #expect(camera.values == .init(mode: "AF-C", area: "Wide-L", subject: "People"))
    #expect(camera.drives == 0)
}

private func afWireFields(
    _ camera: AFSettingsWireCamera, recording: Bool? = false,
    foreground: Bool = true, focusIdle: Bool = true,
    restorationFocusSettled: Bool = true,
    session: String = "af-settings-owner"
) -> [String: Any] {
    let values = camera.values
    return [
        "afSettings": [
            "sessionID": session,
            "values": [
                "mode": values.mode as Any, "area": values.area as Any,
                "subject": values.subject as Any,
            ],
            "recording": recording as Any? ?? NSNull(), "recordingPending": false,
            "movie": true, "foreground": foreground, "focusIdle": focusIdle, "commandsIdle": true,
            "focusResult": restorationFocusSettled ? "FOCUSED" : "UNKNOWN",
        ]
    ]
}

private func openTimedRack(
    _ wire: FocusRackWire, _ owner: String, session: String = "af-settings-owner"
) async throws {
    let camera = AFSettingsWireCamera(values: .timedRack)
    _ = try rackWireReply(
        wire, owner, kind: "openPanel", fields: afWireFields(camera, session: session))
    _ = try await waitForRackWire(wire, owner) { $0.afSettingsReady }
}

@Test func rackWireUnacquiredAFAllowsSetupWithUnknownPositionButNotDeferredRestoration()
    async throws
{
    let camera = AFSettingsWireCamera(values: .timedRack)
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver))
    defer { wire.close(owner: owner) }
    try await openTimedRack(wire, owner)
    var fields = afWireFields(camera)
    for sequence in 1...20 {
        fields["observation"] = [
            "sessionID": "af-settings-owner", "connected": true,
            "foregroundOwner": true, "recording": false, "frameSequence": sequence,
            "frameAgeSeconds": 0, "externalFocusRevision": 0, "externalFocusIdle": true,
            "focusResult": "notFocused",
            "focus": ["trackingAFActive": false, "subjectDetectionActive": false, "boxCount": 0],
        ]
        _ = try rackWireReply(wire, owner, kind: "observe", fields: fields)
        try await Task.sleep(for: .milliseconds(5))
    }
    _ = try await waitForRackWire(wire, owner, fields: fields) {
        $0.state?.capabilities.canCaptureA == true
    }
    fields["markID"] = "A"
    fields["expectedFrameSequence"] = 20
    _ = try rackWireReply(wire, owner, kind: "capture", fields: fields)
    _ = try await waitForRackWire(wire, owner, fields: fields) {
        $0.state?.program.marks.count == 1
    }
    camera.manualArea("Wide-L")
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: afWireFields(camera))
    let prepared = try await waitForRackWire(wire, owner) { $0.afSettingsChange != nil }
    let setup = try #require(prepared.afSettingsChange)
    #expect(prepared.state?.stepPosition == nil)
    camera.apply(setup)
    fields = afWireFields(camera, restorationFocusSettled: false)
    var input = try #require(fields["afSettings"] as? [String: Any])
    input["frameSequence"] = 100
    input["focusAfterSequence"] = 100
    fields["afSettings"] = input
    fields["afChange"] = try JSONSerialization.jsonObject(with: JSONEncoder().encode(setup))
    _ = try rackWireReply(wire, owner, kind: "afSettingsComplete", fields: fields)
    _ = try await waitForRackWire(wire, owner, fields: fields) {
        $0.afSettingsReady && !$0.afSettingsPending
    }
    _ = try rackWireReply(wire, owner, kind: "closePanel", fields: fields)
    _ = try await waitForRackWire(wire, owner, fields: fields) { $0.afSettingsRestoring }
    input["frameSequence"] = 101
    fields["afSettings"] = input
    _ = try rackWireReply(wire, owner, kind: "observe", fields: fields)
    try await Task.sleep(for: .milliseconds(40))
    let parked = try rackWireReply(wire, owner)
    #expect(parked.afSettingsRestoring && parked.afSettingsChange == nil)
    #expect(parked.state?.stepPosition == nil)
    input["focusResult"] = "FOCUSED"
    fields["afSettings"] = input
    let restored = try await waitForRackWire(wire, owner, fields: fields) {
        $0.afSettingsChange != nil
    }
    #expect(restored.afSettingsChange?.value == "Wide-L")
    #expect(restored.afSettingsChange?.restoring == true)
    #expect(restored.state?.stepPosition == nil)
    #expect(camera.drives == 0)
}

private func completeAFWireChange(
    _ change: FocusAFSettingChange, camera: AFSettingsWireCamera,
    wire: FocusRackWire, owner: String
) throws {
    camera.apply(change)
    var fields = afWireFields(camera)
    fields["afChange"] = try JSONSerialization.jsonObject(with: JSONEncoder().encode(change))
    _ = try rackWireReply(wire, owner, kind: "afSettingsComplete", fields: fields)
}

@Test func rackWireAutomaticSettingsRestoreOriginalsAfterTimedRackWithoutDrivingFocus()
    async throws
{
    let camera = AFSettingsWireCamera()
    let original = camera.values
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver))
    defer { wire.close(owner: owner) }
    _ = try rackWireReply(
        wire, owner, kind: "openPanel", fields: afWireFields(camera, recording: true))
    let parked = try await waitForRackWire(
        wire, owner, fields: afWireFields(camera, recording: true)
    ) { $0.afSettingsPending }
    #expect(parked.afSettingsChange == nil)
    #expect(parked.state?.capabilities.canNudge != true)
    _ = try rackWireReply(wire, owner, kind: "observe", fields: afWireFields(camera))
    for expected in [FocusAFProperty.mode, .subject, .area] {
        let reply = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
            $0.afSettingsChange != nil
        }
        let change = try #require(reply.afSettingsChange)
        #expect(change.property == expected)
        try completeAFWireChange(change, camera: camera, wire: wire, owner: owner)
        _ = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
            $0.afSettingsChange?.id != change.id
        }
    }
    _ = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) { $0.afSettingsReady }
    #expect(camera.values == .timedRack)
    _ = try rackWireReply(
        wire, owner, kind: "closePanel", fields: afWireFields(camera, recording: true))
    let deferred = try await waitForRackWire(
        wire, owner, fields: afWireFields(camera, recording: true)
    ) { $0.afSettingsRestoring }
    #expect(deferred.afSettingsChange == nil)
    var photo = afWireFields(camera)
    var input = try #require(photo["afSettings"] as? [String: Any])
    input["movie"] = false
    input["values"] = ["mode": "AF-S", "area": "Dyn-S", "subject": "Animal"]
    photo["afSettings"] = input
    let parkedPhoto = try rackWireReply(wire, owner, kind: "observe", fields: photo)
    #expect(parkedPhoto.afSettingsPending && parkedPhoto.canYieldToPhotoFocus)
    #expect(parkedPhoto.afSettingsChange == nil)
    // The selector can return to video before movie area and subject replace stills values.
    input["movie"] = true
    input["focusIdle"] = false
    photo["afSettings"] = input
    _ = try rackWireReply(wire, owner, kind: "observe", fields: photo)
    _ = try rackWireReply(
        wire, owner, kind: "observe", fields: afWireFields(camera, focusIdle: false))
    try await Task.sleep(for: .milliseconds(20))
    #expect(try rackWireReply(wire, owner).afSettingsChange == nil)
    _ = try rackWireReply(wire, owner, kind: "observe", fields: afWireFields(camera))
    for _ in 0..<3 {
        let reply = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
            $0.afSettingsChange != nil
        }
        let change = try #require(reply.afSettingsChange)
        #expect(change.restoring)
        #expect(!reply.canYieldToPhotoFocus)
        if change.property == .subject {
            // The body applied a movie write but switched to stills before the app refreshed.
            camera.apply(change)
            input["movie"] = false
            photo["afSettings"] = input
            photo["afChange"] = try JSONSerialization.jsonObject(with: JSONEncoder().encode(change))
            _ = try rackWireReply(wire, owner, kind: "afSettingsComplete", fields: photo)
            let waiting = try await waitForRackWire(wire, owner, fields: photo) {
                $0.canYieldToPhotoFocus || $0.afSettingsFailure != nil
            }
            #expect(waiting.afSettingsFailure == nil && waiting.afSettingsPending)
        } else {
            try completeAFWireChange(change, camera: camera, wire: wire, owner: owner)
        }
        _ = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
            $0.afSettingsChange?.id != change.id
        }
    }
    _ = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        !$0.afSettingsPending
    }
    #expect(camera.values == original)
    #expect(camera.drives == 0)
}

@Test(arguments: ["manualAFSetting", "closePanel", "lockInterface"])
func rackWireManualOrCloseIntentSynchronouslyRevokesAReservedSettingAndOldSessionAdmission(
    kind: String
) async throws {
    let camera = AFSettingsWireCamera()
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver))
    defer { wire.close(owner: owner) }
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: afWireFields(camera))
    let reply = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        $0.afSettingsChange != nil
    }
    let change = try #require(reply.afSettingsChange)
    let changeJSON = try JSONSerialization.jsonObject(with: JSONEncoder().encode(change))
    var fields = afWireFields(camera)
    fields["afChange"] = changeJSON
    fields["kind"] = "afSettingsAdmission"
    let request = try #require(
        String(data: JSONSerialization.data(withJSONObject: fields), encoding: .utf8))
    #expect(wire.step(owner: owner, requestJSON: request) == "{\"allowed\":true}")
    fields["afSettings"] = nil
    let missingSettings = try #require(
        String(data: JSONSerialization.data(withJSONObject: fields), encoding: .utf8))
    #expect(wire.step(owner: owner, requestJSON: missingSettings) == "{\"allowed\":false}")
    _ = try rackWireReply(wire, owner, kind: kind, fields: ["afProperty": "mode"])
    #expect(wire.step(owner: owner, requestJSON: request) == "{\"allowed\":false}")
    fields = afWireFields(camera, session: "replacement-owner")
    _ = try rackWireReply(wire, owner, kind: "observe", fields: fields)
    #expect(wire.step(owner: owner, requestJSON: request) == "{\"allowed\":false}")
    let replaced = try rackWireReply(wire, owner, kind: "observe", fields: fields)
    #expect(!replaced.afSettingsReady && !replaced.afSettingsPending)
    #expect(replaced.afSettingsChange == nil)
    #expect(camera.drives == 0)
}

@Test func rackWireReadinessFailureIsVisibleAndNeverAutomaticallyRetries() async throws {
    let camera = AFSettingsWireCamera()
    let base = camera.driver
    let driver = NikonFocusRackAccess(
        isCurrent: base.isCurrent, prepareRun: base.prepareRun,
        requestStop: base.requestStop, driveChunk: base.driveChunk,
        refreshSafety: { throw NikonFocusRackAccessError.safetyUnavailable })
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: driver))
    defer { wire.close(owner: owner) }
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: afWireFields(camera))
    let failed = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        $0.afSettingsFailure != nil
    }
    #expect(failed.afSettingsChange == nil)
    #expect(!failed.afSettingsPending)
    #expect(!failed.afSettingsReady)
    #expect(camera.drives == 0)
}

@Test func rackWireMatchingSetupPreservesMarksAndActualAFWriteInvalidatesRelativeReference()
    async throws
{
    let camera = AFSettingsWireCamera(values: .timedRack)
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver))
    defer { wire.close(owner: owner) }
    try await openTimedRack(wire, owner)
    var fields = afWireFields(camera)
    for sequence in 1...20 {
        fields["observation"] = [
            "sessionID": "af-settings-owner", "connected": true,
            "foregroundOwner": true, "recording": false, "frameSequence": sequence,
            "frameAgeSeconds": 0, "externalFocusRevision": 0, "externalFocusIdle": true,
            "focus": ["trackingAFActive": false, "subjectDetectionActive": false, "boxCount": 0],
        ]
        _ = try rackWireReply(wire, owner, kind: "observe", fields: fields)
        try await Task.sleep(for: .milliseconds(5))
    }
    _ = try await waitForRackWire(wire, owner, fields: fields) {
        $0.state?.capabilities.canCaptureA == true
    }
    fields["markID"] = "A"
    fields["expectedFrameSequence"] = 20
    _ = try rackWireReply(wire, owner, kind: "capture", fields: fields)
    let captured = try await waitForRackWire(wire, owner, fields: fields) {
        $0.state?.program.marks.count == 1
    }
    let position = captured.state?.stepPosition
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: fields)
    let noOp = try await waitForRackWire(wire, owner, fields: fields) { $0.afSettingsReady }
    #expect(noOp.afSettingsChange == nil)
    #expect(noOp.state?.stepPosition == position)
    #expect(noOp.state?.program.marks == captured.state?.program.marks)
    camera.manualArea("Wide-S")
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: afWireFields(camera))
    let write = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        $0.afSettingsChange != nil
    }
    #expect(write.afSettingsChange?.value == "Auto")
    #expect(write.state?.stepPosition == nil)
    #expect(camera.drives == 0)
}

@Test func rackWireCrossPropertyReadbackChangeRevokesPreparedSettingAdmissionImmediately()
    async throws
{
    let camera = AFSettingsWireCamera()
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver))
    defer { wire.close(owner: owner) }
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: afWireFields(camera))
    let prepared = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        $0.afSettingsChange != nil
    }
    let change = try #require(prepared.afSettingsChange)
    #expect(change.property == .mode)
    var fields = afWireFields(camera)
    var input = try #require(fields["afSettings"] as? [String: Any])
    var values = try #require(input["values"] as? [String: Any])
    values["area"] = "Single"
    input["values"] = values
    fields["afSettings"] = input
    fields["afChange"] = try JSONSerialization.jsonObject(with: JSONEncoder().encode(change))
    fields["kind"] = "afSettingsAdmission"
    let request = try #require(
        String(data: JSONSerialization.data(withJSONObject: fields), encoding: .utf8))
    #expect(wire.step(owner: owner, requestJSON: request) == "{\"allowed\":false}")
    #expect(camera.drives == 0)
}

@Test func rackWireAcquisitionChangeRevokesPreparedReadinessEvenIfAcquisitionReturns()
    async throws
{
    let camera = AFSettingsWireCamera()
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver))
    defer { wire.close(owner: owner) }
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: afWireFields(camera))
    let prepared = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        $0.afSettingsChange != nil
    }
    let change = try #require(prepared.afSettingsChange)
    for settled in [false, true] {
        var fields = afWireFields(camera, restorationFocusSettled: settled)
        fields["afChange"] = try JSONSerialization.jsonObject(with: JSONEncoder().encode(change))
        fields["kind"] = "afSettingsAdmission"
        let request = try #require(
            String(data: JSONSerialization.data(withJSONObject: fields), encoding: .utf8))
        #expect(wire.step(owner: owner, requestJSON: request) == "{\"allowed\":false}")
    }
    #expect(camera.drives == 0)
}

@Test func rackWireSameModeSelectionRetriesAnExplicitlyFailedSetup() async throws {
    let camera = AFSettingsWireCamera()
    camera.failSafety = true
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver))
    defer { wire.close(owner: owner) }
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: afWireFields(camera))
    _ = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        $0.afSettingsFailure != nil
    }
    camera.failSafety = false
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: afWireFields(camera))
    let retried = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        $0.afSettingsChange != nil
    }
    #expect(retried.afSettingsFailure == nil)
    #expect(retried.afSettingsChange?.value == "AF-S")
    #expect(camera.drives == 0)
}

@Test func rackWireExplicitSameModeReownsAManualAreaUsingItsLatestBaseline() async throws {
    let camera = AFSettingsWireCamera(values: .timedRack)
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver))
    defer { wire.close(owner: owner) }
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: afWireFields(camera))
    _ = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) { $0.afSettingsReady }
    _ = try rackWireReply(wire, owner, kind: "manualAFSetting", fields: ["afProperty": "area"])
    camera.manualArea("Wide-S")
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: afWireFields(camera))
    let reconfigured = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        $0.afSettingsChange != nil
    }
    let setup = try #require(reconfigured.afSettingsChange)
    #expect(setup.property == .area && setup.value == "Auto")
    try completeAFWireChange(setup, camera: camera, wire: wire, owner: owner)
    _ = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        $0.afSettingsReady && !$0.afSettingsPending
    }
    _ = try rackWireReply(wire, owner, kind: "closePanel", fields: afWireFields(camera))
    let closing = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        $0.afSettingsChange != nil
    }
    let restore = try #require(closing.afSettingsChange)
    #expect(restore.restoring && restore.property == .area && restore.value == "Wide-S")
    try completeAFWireChange(restore, camera: camera, wire: wire, owner: owner)
    _ = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        !$0.afSettingsPending
    }
    #expect(camera.values.area == "Wide-S")
    #expect(camera.drives == 0)
}

@Test func rackWireInterruptionRevokesSettingsUntilAnExplicitResumeDespiteStaleObservations()
    async throws
{
    let camera = AFSettingsWireCamera()
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver))
    defer { wire.close(owner: owner) }
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: afWireFields(camera))
    let prepared = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        $0.afSettingsChange != nil
    }
    let change = try #require(prepared.afSettingsChange)
    let changeJSON = try JSONSerialization.jsonObject(with: JSONEncoder().encode(change))
    _ = try rackWireReply(wire, owner, kind: "interrupt")
    var admission = afWireFields(camera)
    admission["kind"] = "afSettingsAdmission"
    admission["afChange"] = changeJSON
    let request = try #require(
        String(data: JSONSerialization.data(withJSONObject: admission), encoding: .utf8))
    #expect(wire.step(owner: owner, requestJSON: request) == "{\"allowed\":false}")
    var fields = afWireFields(camera)
    fields["afChange"] = changeJSON
    _ = try rackWireReply(wire, owner, kind: "afSettingsDeferred", fields: fields)
    _ = try rackWireReply(wire, owner, kind: "observe", fields: afWireFields(camera))
    try await Task.sleep(for: .milliseconds(20))
    #expect(try rackWireReply(wire, owner).afSettingsChange == nil)
    _ = try rackWireReply(wire, owner, kind: "resumeAFSettings", fields: afWireFields(camera))
    let resumed = try await waitForRackWire(wire, owner, fields: afWireFields(camera)) {
        $0.afSettingsChange != nil
    }
    #expect(resumed.afSettingsChange?.id != change.id)
    #expect(camera.drives == 0)
}

@Test(arguments: [false, true])
func rackWireRestorationWaitsForANewFocusedFrameAfterSettingOrTapCompletion(tapped: Bool)
    async throws
{
    let camera = AFSettingsWireCamera(values: .init(mode: "AF-F", area: "Auto", subject: "Off"))
    let wire = FocusRackWire()
    let owner = try #require(wire.create(driver: camera.driver))
    defer { wire.close(owner: owner) }
    var fields = afWireFields(camera)
    _ = try rackWireReply(wire, owner, kind: "openPanel", fields: fields)
    let setupReply = try await waitForRackWire(wire, owner, fields: fields) {
        $0.afSettingsChange != nil
    }
    let setup = try #require(setupReply.afSettingsChange)
    camera.apply(setup)
    fields = afWireFields(camera)
    var input = try #require(fields["afSettings"] as? [String: Any])
    input["frameSequence"] = 100
    input["focusAfterSequence"] = 100
    fields["afSettings"] = input
    fields["afChange"] = try JSONSerialization.jsonObject(with: JSONEncoder().encode(setup))
    _ = try rackWireReply(wire, owner, kind: "afSettingsComplete", fields: fields)
    _ = try await waitForRackWire(wire, owner, fields: fields) { !$0.afSettingsPending }
    let lastActionSequence = tapped ? 101 : 100
    if tapped {
        input["frameSequence"] = 101
        fields["afSettings"] = input
        _ = try rackWireReply(wire, owner, kind: "observe", fields: fields)
        input["focusAfterSequence"] = 101
        fields["afSettings"] = input
        _ = try rackWireReply(wire, owner, kind: "externalFocus", fields: fields)
    }
    _ = try rackWireReply(wire, owner, kind: "closePanel", fields: fields)
    let parked = try await waitForRackWire(wire, owner, fields: fields) { $0.afSettingsRestoring }
    #expect(parked.afSettingsChange == nil)
    try await Task.sleep(for: .milliseconds(20))
    #expect(try rackWireReply(wire, owner).afSettingsChange == nil)
    input["frameSequence"] = lastActionSequence + 1
    fields["afSettings"] = input
    _ = try rackWireReply(wire, owner, kind: "observe", fields: fields)
    let ready = try await waitForRackWire(wire, owner, fields: fields) {
        $0.afSettingsChange != nil
    }
    #expect(ready.afSettingsChange?.restoring == true)
    #expect(ready.afSettingsChange?.value == "AF-F")
    #expect(camera.drives == 0)
}

private final class TimedRackWireFixture: @unchecked Sendable {
    let camera = AFSettingsWireCamera(values: .init(mode: "AF-F", area: "Auto", subject: "Off"))
    let wire = FocusRackWire()
    let owner: String

    init() throws { owner = try #require(wire.create(driver: camera.driver)) }
    deinit { wire.close(owner: owner) }

    func fields(restorationFocusSettled: Bool = false) -> [String: Any] {
        afWireFields(camera, restorationFocusSettled: restorationFocusSettled)
    }

    func step(_ kind: String = "poll", _ additions: [String: Any] = [:]) throws -> RackWireReply {
        if kind == "poll", additions.isEmpty { return try rackWireReply(wire, owner) }
        return try rackWireReply(
            wire, owner, kind: kind, fields: fields().merging(additions) { _, new in new })
    }

    func start() async throws {
        _ = try step("openPanel")
        let setting = try #require(
            try await waitForRackWire(wire, owner, fields: fields()) { $0.afSettingsChange != nil }
                .afSettingsChange)
        camera.apply(setting)
        _ = try step(
            "afSettingsComplete",
            ["afChange": try JSONSerialization.jsonObject(with: JSONEncoder().encode(setting))])
        _ = try await waitForRackWire(wire, owner, fields: fields()) {
            $0.afSettingsReady && !$0.afSettingsPending
        }
        _ = try step("observe")
    }
}

@Test func rackWireQueuedCloseCannotOverwriteANewerOpen() async throws {
    let fixture = try TimedRackWireFixture()
    try await fixture.start()
    var input = try #require(fixture.fields()["afSettings"] as? [String: Any])
    input["focusResult"] = "FOCUSED"
    _ = try fixture.step("closePanel", ["afSettings": input])
    _ = try fixture.step("openPanel", ["afSettings": input])
    for _ in 0..<2 {
        let next = try await waitForRackWire(fixture.wire, fixture.owner, fields: fixture.fields())
        {
            $0.afSettingsReady || $0.afSettingsChange != nil
        }
        if next.afSettingsReady { break }
        let change = try #require(next.afSettingsChange)
        fixture.camera.apply(change)
        _ = try fixture.step(
            "afSettingsComplete",
            ["afChange": try JSONSerialization.jsonObject(with: JSONEncoder().encode(change))])
    }
    let reopened = try await waitForRackWire(fixture.wire, fixture.owner, fields: fixture.fields())
    {
        $0.afSettingsReady && !$0.afSettingsPending
    }
    #expect(reopened.afSettingsFailure == nil)
    #expect(fixture.camera.values == .timedRack)
    #expect(fixture.camera.drives == 0)
}

@Test(arguments: ["complete", "defer", "manual"])
func rackWireReopeningDuringRestorationWaitsForThePendingEffect(disposition: String)
    async throws
{
    let fixture = try TimedRackWireFixture()
    try await fixture.start()
    var input = try #require(fixture.fields()["afSettings"] as? [String: Any])
    input["focusResult"] = "FOCUSED"
    _ = try fixture.step("closePanel", ["afSettings": input])
    let restoring = try #require(
        try await waitForRackWire(
            fixture.wire, fixture.owner, fields: fixture.fields(restorationFocusSettled: true)
        ) {
            $0.afSettingsChange != nil
        }.afSettingsChange)
    #expect(restoring.restoring && restoring.value == "AF-F")
    _ = try fixture.step("openPanel", ["afSettings": input])
    let reopened = try fixture.step()
    #expect(reopened.afSettingsFailure == nil && reopened.afSettingsPending)
    if disposition == "manual" {
        fixture.camera.manualArea("Wide-S")
        _ = try fixture.step("manualAFSetting", ["afProperty": "area"])
    }
    let changeJSON = try JSONSerialization.jsonObject(with: JSONEncoder().encode(restoring))
    if disposition == "defer" {
        _ = try fixture.step("afSettingsDeferred", ["afChange": changeJSON])
    } else {
        fixture.camera.apply(restoring)
        _ = try fixture.step("afSettingsComplete", ["afChange": changeJSON])
    }
    let setup = try await waitForRackWire(fixture.wire, fixture.owner, fields: fixture.fields()) {
        $0.afSettingsReady || $0.afSettingsChange.map({ $0.id != restoring.id }) == true
    }
    if let change = setup.afSettingsChange {
        #expect(!change.restoring && change.property == .mode && change.value == "AF-S")
        fixture.camera.apply(change)
        _ = try fixture.step(
            "afSettingsComplete",
            [
                "afChange": try JSONSerialization.jsonObject(with: JSONEncoder().encode(change))
            ])
    }
    let ready = try await waitForRackWire(fixture.wire, fixture.owner, fields: fixture.fields()) {
        $0.afSettingsReady && !$0.afSettingsPending
    }
    #expect(ready.afSettingsFailure == nil && fixture.camera.values.mode == "AF-S")
    #expect(fixture.camera.values.area == (disposition == "manual" ? "Wide-S" : "Auto"))
    input = try #require(fixture.fields()["afSettings"] as? [String: Any])
    input["focusResult"] = "FOCUSED"
    _ = try fixture.step("closePanel", ["afSettings": input])
    let closing = try #require(
        try await waitForRackWire(
            fixture.wire, fixture.owner, fields: fixture.fields(restorationFocusSettled: true)
        ) {
            $0.afSettingsChange != nil
        }.afSettingsChange)
    #expect(closing.restoring && closing.property == .mode && closing.value == "AF-F")
    #expect(fixture.camera.drives == 0)
}
