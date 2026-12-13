import Foundation
import Observation
import OpenZCineCore
import Testing
import UIKit
import os

@testable import Runner

@MainActor @Suite("Focus rack native adapters")
struct FocusRackAdapterTests {
    @Test("Only selecting TIMED from the Focus Panel takes ownership of movie AF")
    func focusPanelModes() throws {
        let model = NativeAppModel()
        let enabled = model.focusPullEnabled
        defer { model.focusPullEnabled = enabled }
        model.focusPullEnabled = true
        model.addFocusPullMark(x: 0.1, y: 0.4)
        #expect(model.focusPullPanelState.modes == ["PULL", "SEQ", "TIMED"])
        #expect(model.focusPullPanelState.mode == 1)
        model.focusPullActions.selectMode(0)
        #expect(model.focusRack == nil)
        model.focusPullActions.selectMode(2)
        #expect(model.focusRack == nil)
        model.isDemoSession = true
        model.focusPullActions.selectMode(2)
        let rack = try #require(model.focusRack)
        #expect(rack.afSetupRequested)
        #expect(model.focusPullAccessory?.active == false)
        model.focusPullActions.selectMode(1)
        #expect(!rack.isActive)
        #expect(model.focusPullPanelState.marks.count == 1)
        #expect(model.focusPullPanelState.mode == 1)
    }

    @Test("Enabling the Focus Panel closes its picker, which can reopen above idle controls")
    func focusPickerOwnsIdleSurface() {
        let model = NativeAppModel()
        let enabled = model.focusPullEnabled
        defer { model.focusPullEnabled = enabled }
        for picker in [CameraPicker.focus, .stillFocus] {
            model.focusPullEnabled = false
            model.showPicker(picker)
            #expect(model.activePanel == .picker(picker))
            model.setFocusPullFromPicker(true)
            #expect(model.activePanel == nil)
            #expect(model.focusPullAccessory?.active == false)
            model.showPicker(picker)
            #expect(model.focusPullAccessory == nil)
            model.setFocusPullFromPicker(false)
            #expect(model.activePanel == .picker(picker))
            model.dismissActivePanel()
        }
    }

    @Test("Active and unconfirmed timed movement retain exclusive focus ownership")
    func movementBlocksModeChanges() {
        let model = NativeAppModel()
        let enabled = model.focusPullEnabled
        defer { model.focusPullEnabled = enabled }
        model.focusPullEnabled = true
        var state = FocusRackState.initial
        state.busy = true
        let rack = FocusRackModel(fixture: state, model: model)
        model.focusRack = rack
        model.focusPullActions.selectMode(0)
        #expect(rack.isActive)
        model.showPicker(.focus)
        #expect(model.focusPullAccessory?.active == true)
        let area = model.focusArea
        model.applyPicker(.focus, mode: 1, value: "Wide-S")
        #expect(model.focusArea == area)
        state.busy = false
        state.phase = .stopUnconfirmed
        state.reconnectRequired = true
        rack.present(state)
        model.focusPullActions.selectMode(0)
        #expect(rack.isActive)
        #expect(!rack.allowsAutofocus)
        let subject = model.focusSubject
        model.applyPicker(.focus, mode: 2, value: "People")
        #expect(model.focusSubject == subject)
        #expect(model.debugPendingCameraWriteCount == 0)
    }

    @Test("Setup forwards the same single and ten-step intents in both directions")
    func setupNudgeCountsArePreserved() {
        let adapter = FocusRackModel(fixture: .initial)
        adapter.nudge(near: true)
        adapter.nudge(near: false)
        adapter.nudge(near: true, steps: 10)
        adapter.nudge(near: false, steps: 10)
        let expected = [(true, 1), (false, 1), (true, 10), (false, 10)]
        #expect(adapter.simulatedNudgeIntents.count == expected.count)
        for (intent, (near, steps)) in zip(adapter.simulatedNudgeIntents, expected) {
            guard case .nudge(let actualNear, let actualSteps) = intent else {
                Issue.record("Expected a setup nudge")
                continue
            }
            #expect(actualNear == near)
            #expect(actualSteps == steps)
        }
    }

    @Test("Switching duration modes preserves timed values, direction and marks")
    func durationModePreservesTiming() throws {
        var fixture = FocusRackState.initial
        fixture.transition = .init(
            fromMark: "B", toMark: "A", duration: 20, delay: 2, easing: .linear)
        fixture.program.marks = [.init(id: "A", stepPosition: 0), .init(id: "B", stepPosition: 80)]
        let adapter = FocusRackModel(fixture: fixture)
        adapter.updateTiming(.init(durationMode: .fastest))
        adapter.updateTiming(.init(delay: 3))
        let fastest = try #require(adapter.state)
        #expect(fastest.transition.durationMode == .fastest)
        #expect(fastest.transition.duration == 20)
        #expect(fastest.transition.delay == 3)
        #expect(fastest.transition.easing == .linear)
        #expect(fastest.direction == .bToA)
        #expect(fastest.program.marks == fixture.program.marks)
        adapter.updateTiming(.init(durationMode: .timed))
        #expect(adapter.state?.transition.duration == 20)
        #expect(adapter.state?.transition.delay == 3)
    }

    @Test("Idle controls publish immediately and session retirement clears the displayed state")
    func controllerStateOwnsPresentation() {
        var busy = FocusRackState.initial
        busy.busy = true
        let adapter = FocusRackModel(fixture: busy)
        var idle = busy
        idle.busy = false
        adapter.present(idle)
        #expect(adapter.state?.busy == false)
        idle.transition.duration = 1
        idle.updateTimedActions(recording: false, ready: true)
        adapter.present(idle)
        #expect(adapter.state?.transition.duration == 1)
        #expect(adapter.state?.pullAToB?.detail == "1 s pull")
        adapter.sessionChanged()
        #expect(adapter.state == nil)
    }

    @Test("Timing templates survive native storage without any lens state")
    func timingTemplatesRoundTrip() throws {
        let suite = "SIMULATED-focus-rack-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let templates = [
            FocusRackTemplate(
                name: "Slow reveal", transition: .init(duration: 8, delay: 2, easing: .linear))
        ]
        try FocusRackTemplateStore.save(templates, to: defaults)
        #expect(try FocusRackTemplateStore.load(from: defaults) == templates)
        let data = try #require(defaults.data(forKey: "focusRack.timingTemplates.v1"))
        let json = String(decoding: data, as: UTF8.self)
        #expect(!json.contains("stepPosition"))
        #expect(!json.contains("frameSequence"))
        #expect(!json.contains("thumbnail"))
        #expect(!json.contains("marks"))
    }

    @Test("Calibration survives storage without marks and rejects a corrupt replacement")
    func calibrationCheckpointRoundTrip() throws {
        let directory = URL.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let url = directory.appendingPathComponent("calibration.json")
        #expect(try FocusRackCalibrationStore.load(from: url) == nil)
        let saved = FocusRackCalibration(
            key: .init(
                cameraID: "synthetic-body", transport: "usb", lens: "synthetic lens",
                focalLength: "70", focusMode: "AF-S", focusArea: "Auto", focusSubject: "Off"),
            commandDurations: [64: 0.117, 128: 0.08])
        try FocusRackCalibrationStore.save(saved, to: url)
        #expect(try FocusRackCalibrationStore.load(from: url) == saved)
        let data = try Data(contentsOf: url)
        let json = String(decoding: data, as: UTF8.self)
        for field in ["marks", "stepPosition", "sessionID", "frameSequence", "safetyTimestamp"] {
            #expect(!json.contains(field))
        }
        let invalid = FocusRackCalibration(key: saved.key, commandDurations: [128: -1])
        #expect(throws: (any Error).self) {
            try FocusRackCalibrationStore.save(invalid, to: url)
        }
        #expect(try Data(contentsOf: url) == data)
        try Data("invalid".utf8).write(to: url)
        #expect(throws: (any Error).self) { try FocusRackCalibrationStore.load(from: url) }
    }

    @Test("Corrupt saved timing is surfaced instead of silently replacing it")
    func corruptTimingIsReported() throws {
        let suite = "SIMULATED-focus-rack-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set(Data("invalid".utf8), forKey: "focusRack.timingTemplates.v1")
        #expect(throws: (any Error).self) { try FocusRackTemplateStore.load(from: defaults) }
        #expect(defaults.data(forKey: "focusRack.timingTemplates.v1") == Data("invalid".utf8))
    }

    @Test("Opening setup keeps the root-owned adapter and suppresses the legacy dial")
    func setupDoesNotOwnControllerLifetime() throws {
        let model = NativeAppModel()
        model.isDemoSession = true
        model.openFocusRack()
        let original = try #require(model.focusRack)
        model.focusPullExpanded = false
        model.openFocusRack()
        #expect(model.focusRack === original)
        #expect(model.focusPullExpanded)
        #expect(!model.showsMFDriveScrub)
        original.closePanel()
        #expect(!original.isActive)
        #expect(original.allowsAutofocus)
        model.openFocusRack()
        #expect(model.focusRack === original)
        #expect(original.isActive)
    }

    @Test("Actual session teardown removes stale enabled controls and thumbnails immediately")
    func sessionReplacementClearsDisplayedState() {
        var state = FocusRackState.initial
        state.busy = true
        state.capabilities.canCaptureA = true
        state.primary = .init(kind: "run", title: "Run A to B", enabled: true)
        let adapter = FocusRackModel(fixture: state)
        adapter.stop()
        #expect(adapter.stopPending)
        adapter.sessionChanged()
        #expect(adapter.state == nil)
        #expect(!adapter.stopPending)
        #expect(adapter.thumbnail(for: "A") == nil)
    }

    @Test("The shell obeys the shared autofocus capability")
    func focusAdmissionComesFromSharedState() {
        let model = NativeAppModel()
        model.isDemoSession = true
        model.demoSeedFocusPair()
        let before = model.liveViewFocus
        var state = FocusRackState.initial
        state.capabilities.canAutofocus = false
        model.focusRack = FocusRackModel(fixture: state)
        model.setFocusPoint(at: CGPoint(x: 10, y: 10), feedSize: CGSize(width: 100, height: 100))
        model.resetFocusPoint()
        #expect(model.liveViewFocus == before)

        state.capabilities.canAutofocus = true
        model.focusRack = FocusRackModel(fixture: state)
        model.setFocusPoint(at: CGPoint(x: 10, y: 10), feedSize: CGSize(width: 100, height: 100))
        #expect(model.liveViewFocus != before)
    }

    @Test("A typed focus-setting intent stops the rack and revises acquisition before queueing")
    func typedFocusSettingInvalidation() {
        let model = NativeAppModel()
        var state = FocusRackState.initial
        state.phase = .moving
        state.busy = true
        let adapter = FocusRackModel(fixture: state)
        model.focusRack = adapter
        let before = model.focusRackObservation().externalFocusRevision
        model.shell.control.onSettingQueued(.iso)
        #expect(model.focusRackObservation().externalFocusRevision == before)
        #expect(!adapter.stopPending)
        model.shell.control.onSettingQueued(.focusMode)
        #expect(model.focusRackObservation().externalFocusRevision == before + 1)
        #expect(adapter.stopPending)
    }

    @Test("Safety stays unsettled while either focus-setting queue still owns a write")
    func pendingFocusSettingBlocksFreshSafety() {
        let model = NativeAppModel()
        #expect(model.focusRackObservation().externalFocusIdle)
        model.shell.control.bind(NikonPictureLifetimeSession())
        model.shell.control.set(.focusMode(.single), label: "AF-S")
        #expect(!model.focusRackObservation().externalFocusIdle)
        model.shell.control.unbind()
        #expect(model.focusRackObservation().externalFocusIdle)
        model.debugEnqueueCameraWrite(.movieFocusMode, picker: .focus)
        #expect(!model.focusRackObservation().externalFocusIdle)
    }

    @Test("Queued frame delivery ages while it waits instead of becoming newly fresh")
    func queuedFrameAgeIsPreserved() {
        let observation = FocusRackObservation(
            sessionID: "SIMULATED", connected: true, foregroundOwner: true, recording: false,
            frameSequence: 1, focus: nil, frameAgeSeconds: 0.2)
        let delivery = FocusRackObservationDelivery(observation: observation, receivedAt: 10)
        #expect(abs(delivery.aged(at: 12).frameAgeSeconds - 2.2) < 0.000001)
    }

    @Test("A retake raster cannot attach to the prior capture of the same live frame")
    func pendingRasterRequiresNewAcceptedRevision() {
        let image = UIGraphicsImageRenderer(size: CGSize(width: 16, height: 9)).image { _ in }
        var candidate = FocusRackPendingCapture(
            markID: "A", sessionID: "SIMULATED", frameSequence: 4, baselineRevision: 1,
            image: image)
        #expect(
            !candidate.matches(
                .init(markID: "A", revision: 1, sessionID: "SIMULATED", frameSequence: 4)))
        #expect(
            candidate.matches(
                .init(markID: "A", revision: 2, sessionID: "SIMULATED", frameSequence: 4)))
        #expect(
            !candidate.matches(
                .init(markID: "A", revision: 2, sessionID: "OTHER", frameSequence: 4)))
        candidate.acceptedRevision = 3
        #expect(
            !candidate.matches(
                .init(markID: "A", revision: 2, sessionID: "SIMULATED", frameSequence: 4)))
        #expect(
            candidate.matches(
                .init(markID: "A", revision: 3, sessionID: "SIMULATED", frameSequence: 4)))
    }

    @Test("The record-stop receipt hook immediately stops the root-owned rack")
    func recordingStopIntentAcknowledgesImmediately() {
        let model = NativeAppModel()
        var state = FocusRackState.initial
        state.busy = true
        state.phase = .moving
        let adapter = FocusRackModel(fixture: state)
        model.focusRack = adapter
        model.shell.control.onRecordingStopRequested()
        #expect(adapter.stopPending)
        #expect(adapter.state?.phase == .moving)
    }

    @Test("Losing active scene ownership acknowledges cancellation before the next observation")
    func inactiveSceneStopsImmediately() {
        let model = NativeAppModel()
        var state = FocusRackState.initial
        state.phase = .moving
        state.busy = true
        state.stepPosition = 8
        let adapter = FocusRackModel(fixture: state)
        model.focusRack = adapter
        model.enterInactive()
        #expect(adapter.stopPending)
        #expect(adapter.state?.stepPosition == 8)
        #expect(adapter.state?.phase == .moving)
    }

    @Test("The shared display owner cancels movement before command or editor takeover")
    func sharedDisplayTakeoverStopsImmediately() {
        for editing in [false, true] {
            let model = NativeAppModel()
            var state = FocusRackState.initial
            state.phase = .moving
            state.busy = true
            let adapter = FocusRackModel(fixture: state)
            model.focusRack = adapter
            model.operatorSession.declare(modes: [.live, .clean, .command])
            #expect(!adapter.stopPending)
            if editing {
                model.operatorSession.beginEditing(.live)
            } else {
                model.operatorSession.select(.command)
            }
            #expect(adapter.stopPending)
        }
    }

    @Test("Stop acknowledges immediately without inventing a confirmed position")
    func stopFeedbackIsImmediate() {
        var state = FocusRackState.initial
        state.phase = .moving
        state.busy = true
        state.stepPosition = 8
        let adapter = FocusRackModel(fixture: state)
        adapter.stop()
        #expect(adapter.stopPending)
        #expect(adapter.state?.stepPosition == 8)
        #expect(adapter.state?.phase == .moving)
    }

    @Test("Lock keeps the current transport but refuses additional motion")
    func lockKeepsTransport() {
        let model = NativeAppModel()
        let enabled = model.focusPullEnabled
        defer { model.focusPullEnabled = enabled }
        model.focusPullEnabled = true
        var state = FocusRackState.initial
        state.busy = true
        state.phase = .moving
        state.capabilities.canStop = true
        let rack = FocusRackModel(fixture: state, model: model)
        model.focusRack = rack
        model.interfaceLocked = true
        #expect(model.focusPullAccessory?.active == true)
        #expect(!rack.stopPending)
        rack.nudge(near: true)
        #expect(rack.simulatedNudgeIntents.isEmpty)
        rack.stop()
        #expect(rack.stopPending)
    }

    @Test("A replacement lens with the same marking invalidates the running rack")
    func lensIDChangeStopsRack() {
        let model = NativeAppModel()
        model.applyCameraRead(.lensID, Data([1, 0]))
        var state = FocusRackState.initial
        state.busy = true
        let rack = FocusRackModel(fixture: state, model: model)
        model.focusRack = rack
        model.applyCameraRead(.lensID, Data([1, 0]))
        #expect(!rack.stopPending)
        model.applyCameraRead(.lensID, Data([2, 0]))
        #expect(rack.stopPending)
    }

    @Test("A held image without its actual camera source cannot become a mark thumbnail")
    func heldDemoRasterIsNotAcceptedFrame() {
        let model = NativeAppModel()
        model.liveFrameImage = UIGraphicsImageRenderer(size: CGSize(width: 16, height: 9)).image {
            _ in
        }
        #expect(model.focusRackFrame() == nil)
    }

    @Test("The UI adapter keeps only validated timing values in its simulated template list")
    func savingTimingUsesSharedCodec() {
        var state = FocusRackState.initial
        state.capabilities.canEditTiming = true
        state.transition = .init(duration: 16, delay: 2, easing: .linear)
        let adapter = FocusRackModel(fixture: state)
        adapter.saveTemplate(named: "Custom reveal")
        #expect(
            adapter.templates.last == .init(name: "Custom reveal", transition: state.transition))
        let saved = adapter.templates
        adapter.saveTemplate(named: "")
        #expect(adapter.templates == saved)
        #expect(adapter.notice != nil)
    }

}

/// SIMULATED Nikon settings through the actual root safe point and property write/readback queue.
@MainActor @Suite("Automatic focus AF settings")
struct FocusAFSettingsAdapterTests {
    @Test("TIMED waits for a cancelled AF pull to restore the camera mode")
    func timedWaitsForPullRestore() async throws {
        let (model, native, wire, rack) = try await fixture(values: .timedRack)
        let enabled = model.focusPullEnabled
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            model.focusPullEnabled = enabled
            native.close()
        }
        rack.closePanel()
        model.focusRack = nil
        model.focusPullEnabled = true
        model.addFocusPullMark(x: 0.1, y: 0.2)
        model.addFocusPullMark(x: 0.8, y: 0.7)
        model.startFocusPull()
        try #require(model.focusPullRunning)
        #expect(await model.serviceFocusPull(session: native))
        #expect(await wire.values().mode == "AF-F")
        model.applyPicker(.focus, mode: 0, value: "AF-S")
        #expect(model.cameraPropertySnapshot.focusMode == "AF-F")
        #expect(model.debugPendingCameraWriteCount == 0)
        model.stopFocusPull()
        model.focusPullActions.selectMode(2)
        #expect(model.focusRack == nil)
        #expect(await model.serviceFocusPull(session: native))
        #expect(await wire.values().mode == "AF-S")
        _ = await model.serviceFocusPull(session: native)
        #expect(!model.focusPullRunning)
        model.focusPullActions.selectMode(2)
        #expect(model.focusRack?.isActive == true)
    }

    @Test("Leaving an idle TIMED panel does not turn a known lens position into uncertainty")
    func idleCloseKeepsKnownPosition() async throws {
        let (model, native, _, rack) = try await fixture()
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        let access = try #require(model.focusRackAccess(authority: FocusRackAuthority()))
        let controller = FocusRackController(driver: access)
        rack.debugBindController(controller)
        rack.closePanel()
        await rack.debugWaitForFocusStop()
        #expect(await controller.snapshot().referenceValid)
        await controller.close()
    }

    @Test("A queued camera AF setup write loses authority on lock")
    func lockRevokesQueuedSetup() async throws {
        let (model, native, wire, rack) = try await fixture()
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        rack.requestAFSetup()
        #expect(await model.debugServiceFocusAFSettings())
        model.interfaceLocked = true
        #expect(await model.debugServiceNextCameraWrite())
        #expect(await wire.writeCount == 0)
        #expect(!(await model.debugServiceFocusAFSettings()))
    }

    @Test("Unknown recording state cannot authorize AF setup")
    func unknownRecordingCannotWrite() async throws {
        let (model, native, wire, rack) = try await fixture()
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        model.debugSeedFocusAF(recording: nil)
        #expect(model.focusRackObservation().recording == nil)
        rack.requestAFSetup()
        #expect(!(await model.debugServiceFocusAFSettings()))
        #expect(await wire.writeCount == 0)
    }

    @Test(
        "Timed setup leaves continuous AF without requiring an acquired subject or known marks",
        arguments: [PTPLiveViewFocusInfo.FocusResult.unknown, .notFocused])
    func timedSetupFromUnacquiredContinuousAF(result: PTPLiveViewFocusInfo.FocusResult) async throws
    {
        let (model, native, wire, rack) = try await fixture(
            values: .init(mode: "AF-F", area: "Auto", subject: "Off"))
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        var initial = FocusRackState.initial
        initial.referenceValid = false
        initial.stepPosition = nil
        rack.present(initial)
        model.debugSeedFocusAF(recording: false, result: result)
        rack.requestAFSetup()
        #expect(rack.state?.referenceValid != true)
        #expect(await model.debugServiceFocusAFSettings())
        #expect(await wire.readinessPollCount == 1)
        #expect(await model.debugServiceNextCameraWrite())
        #expect(await wire.values() == .timedRack)
        #expect(await wire.writeCount == 1)
        model.debugSeedFocusAF(recording: false, result: result)
        _ = await model.debugServiceFocusAFSettings()
        #expect(!rack.afSettingsPending)
    }

    @Test("Unacquired setup still requires a new header and stopped recording at final admission")
    func unacquiredSetupKeepsFreshnessAndRecordingGates() async throws {
        let (model, native, wire, rack) = try await fixture(
            values: .init(mode: "AF-F", area: "Auto", subject: "Off"))
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        model.debugSeedFocusAF(recording: false, result: .unknown)
        rack.requestAFSetup()
        model.debugFenceFocusAFHeader()
        #expect(!(await model.debugServiceFocusAFSettings()))
        #expect(await wire.readinessPollCount == 0)
        #expect(rack.autofocusDisabledReason == "Setting up camera AF…")
        model.debugSeedFocusAF(recording: true, result: .unknown)
        #expect(!(await model.debugServiceFocusAFSettings()))
        #expect(await wire.readinessPollCount == 0)
        model.debugSeedFocusAF(recording: false, result: .unknown)
        #expect(await model.debugServiceFocusAFSettings())
        model.debugSeedFocusAF(recording: true, result: .unknown)
        #expect(await model.debugServiceNextCameraWrite())
        #expect(await wire.writeCount == 0)
        try await drain(model, rack: rack, result: .unknown)
        #expect(await wire.values() == .timedRack)
        #expect(await wire.writeCount == 1)
    }

    @Test(
        "Photo focus stays usable while TIMED waits for fresh movie settings",
        arguments: [false, true])
    func photoFocusDuringDeferredMovieRestore(queuedRestore: Bool) async throws {
        let (model, native, wire, rack) = try await fixture()
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        let originals = await wire.values()
        rack.requestAFSetup()
        try await drain(model, rack: rack)
        if queuedRestore {
            rack.closePanel()
            model.debugSeedFocusAF(recording: false)
            #expect(await model.debugServiceFocusAFSettings())
            try #require(rack.afSettings.pending != nil)
        }
        model.applyCameraRead(.liveViewSelector, Data([0]))
        if queuedRestore {
            #expect(!rack.allowsAutofocus)
            #expect(await model.debugServiceNextCameraWrite())
        }
        model.applyCameraRead(.stillFocusMode, Data([0]))
        model.applyCameraRead(.stillFocusMeteringMode, Data([2, 0]))
        model.applyCameraRead(.afSubjectDetection, Data([3]))
        model.debugSeedFocusAF(recording: false)
        #expect(!rack.isActive && rack.afSettings.restoring)
        #expect(rack.allowsAutofocus)
        #expect(model.focusPullUnavailable == nil)
        #expect(!(await model.debugServiceFocusAFSettings()))
        #expect(await wire.values() == .timedRack)

        model.applyCameraRead(.liveViewSelector, Data([1]))
        #expect(!rack.allowsAutofocus)
        #expect(model.focusPullUnavailable != nil)
        #expect(!(await model.debugServiceFocusAFSettings()))
        try await drain(model, rack: rack)
        #expect(await wire.values() == originals)
        #expect(rack.allowsAutofocus)
    }

    @Test(
        "Automatic setup restores confirmed originals after recording stops and keeps manual edits")
    func setupRestoreAndManualArea() async throws {
        let (model, native, wire, rack) = try await fixture()
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        rack.requestAFSetup()
        try await drain(model, rack: rack)
        #expect(await wire.values() == .timedRack)
        #expect(await wire.writeCount == 3)
        rack.manualAFChange(.area)
        await wire.set(.area, value: "Wide-L")
        model.applyBootstrapObservation(
            .property(.movieFocusMeteringMode, Data(ByteCoding.uint16LE(0x8019))))
        rack.requestAFSetup()
        try await drain(model, rack: rack)
        #expect(await wire.values() == .timedRack)
        #expect(await wire.writeCount == 4)
        model.debugSeedFocusAF(recording: true)
        rack.closePanel()
        #expect(!rack.isActive && rack.afSettings.restoring)
        #expect(!rack.allowsAutofocus)
        #expect(!(await model.debugServiceFocusAFSettings()))
        #expect(await wire.writeCount == 4)
        model.debugSeedFocusAF(recording: false)
        try await drain(model, rack: rack)
        #expect(await wire.values() == .init(mode: "AF-F", area: "Wide-L", subject: "People"))
        #expect(!rack.afSettingsPending && rack.allowsAutofocus)
    }

    @Test(
        "Manual choices during the first setup read survive until another explicit selection",
        arguments: ["Wide-L", "Wide-S"])
    func manualChoiceBeforeLeaseCapture(area: String) async throws {
        let (model, native, wire, rack) = try await fixture()
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        rack.requestAFSetup()
        await wire.holdNextRead(.movieFocusMode)
        let preparing = Task { await model.debugServiceFocusAFSettings() }
        await wire.waitForRead()
        rack.manualAFChange(.area)
        await wire.set(.area, value: area)
        let write = try #require(FocusAFProperty.area.write(area))
        model.applyBootstrapObservation(.property(write.property, write.data))
        await wire.releaseRead()
        #expect(await preparing.value)
        try await drain(model, rack: rack, result: .notFocused)
        #expect(await wire.values() == .init(mode: "AF-S", area: area, subject: "Off"))
        #expect(await wire.writeCount == 2)
        rack.requestAFSetup()
        try await drain(model, rack: rack)
        #expect(await wire.values() == .timedRack)
        rack.closePanel()
        try await drain(model, rack: rack)
        #expect(await wire.values() == .init(mode: "AF-F", area: area, subject: "People"))
    }

    @Test("A queued restore defers when recording starts before its first send")
    func recordStartRevokesQueuedRestore() async throws {
        let (model, native, wire, rack) = try await fixture()
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        rack.requestAFSetup()
        try await drain(model, rack: rack)
        // DeviceReady alone and a cached pre-tap frame cannot confirm settling.
        model.debugFenceFocusAFHeader()
        rack.closePanel()
        #expect(!(await model.debugServiceFocusAFSettings()))
        #expect(await wire.writeCount == 3)
        model.debugSeedFocusAF(recording: false, result: .unknown)
        #expect(!(await model.debugServiceFocusAFSettings()))
        #expect(await wire.writeCount == 3)
        model.debugSeedFocusAF(recording: false)
        #expect(await model.debugServiceFocusAFSettings())
        #expect(model.debugPendingCameraWriteCount == 1)
        let before = await wire.writeCount
        model.debugSeedFocusAF(recording: true)
        #expect(await model.debugServiceNextCameraWrite())
        #expect(await wire.writeCount == before)
        #expect(rack.afSettings.restoring && rack.afSettings.pending == nil)
        model.debugSeedFocusAF(recording: false)
        try await drain(model, rack: rack)
        #expect(await wire.values() == .init(mode: "AF-F", area: "Wide-S", subject: "People"))
    }

    @Test("A body change to another AF property revokes a queued automatic write")
    func crossPropertyBodyChangeRevokesReadiness() async throws {
        let (model, native, wire, rack) = try await fixture(
            values: .init(mode: "AF-S", area: "Wide-S", subject: "Off"))
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        rack.requestAFSetup()
        model.debugSeedFocusAF(recording: false)
        #expect(await model.debugServiceFocusAFSettings())
        #expect(rack.afSettings.pending?.property == .area)
        await wire.set(.mode, value: "AF-F")
        model.applyBootstrapObservation(.property(.movieFocusMode, Data([2])))
        #expect(await model.debugServiceNextCameraWrite())
        #expect(await wire.writeCount == 0)
        #expect(rack.afSettings.pending == nil && rack.afSettingsPending)
        try await drain(model, rack: rack)
        #expect(await wire.writeCount == 1)
        rack.closePanel()
        try await drain(model, rack: rack)
        #expect(await wire.values() == .init(mode: "AF-F", area: "Wide-S", subject: "Off"))
    }

    @Test("Bounded DeviceBusy polling never authorizes a property write or silently retries")
    func readinessFailureIsVisibleAndBounded() async throws {
        let (model, native, wire, rack) = try await fixture()
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        await wire.setReadiness(.deviceBusy)
        rack.requestAFSetup()
        for _ in 0..<8 { #expect(await model.debugServiceFocusAFSettings()) }
        #expect(await wire.writeCount == 0)
        #expect(rack.afSettingsFailure != nil && !rack.afSettingsPending)
        #expect(!(await model.debugServiceFocusAFSettings()))
        #expect(!rack.allowsAutofocus)
        await wire.setReadiness(.ok)
        rack.requestAFSetup()
        try await drain(model, rack: rack)
        #expect(await wire.writeCount == 3)
    }

    @Test(
        "An accepted write with mismatching readback owns nothing and does not automatically retry")
    func mismatchingWriteReadbackFailsClosed() async throws {
        let (model, native, wire, rack) = try await fixture()
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        await wire.setIgnoreWrites(true)
        rack.requestAFSetup()
        #expect(await model.debugServiceFocusAFSettings())
        #expect(await model.debugServiceNextCameraWrite())
        #expect(await wire.writeCount == 1)
        #expect(rack.afSettingsFailure != nil && !rack.afSettingsPending)
        #expect(!rack.allowsAutofocus)
        #expect(!(await model.debugServiceFocusAFSettings()))
        rack.closePanel()
        #expect(!rack.afSettingsPending)
        #expect(await wire.values() == .init(mode: "AF-F", area: "Wide-S", subject: "People"))
    }

    @Test("Already matching setup sends no writes, preserves marks, and leaves nothing to restore")
    func matchingSetupPreservesMarks() async throws {
        let (model, native, wire, rack) = try await fixture(values: .timedRack)
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        var state = FocusRackState.initial
        state.program.marks = [.init(id: "A", stepPosition: 0), .init(id: "B", stepPosition: 100)]
        rack.present(state)
        let revision = model.focusRackObservation().externalFocusRevision
        rack.requestAFSetup()
        try await drain(model, rack: rack)
        #expect(await wire.writeCount == 0)
        #expect(rack.state?.program.marks == state.program.marks)
        #expect(model.focusRackObservation().externalFocusRevision == revision)
        model.debugSeedFocusAF(recording: true)
        rack.closePanel()
        #expect(!rack.afSettingsPending && rack.allowsAutofocus)
    }

    @Test(
        "Closing waits for the entered driver chunk and discards marks without losing uncertainty",
        arguments: [NikonFocusRackDriveOutcome.cancelledReady, .cancelledUnconfirmed])
    func closeWaitsForFreshCleanupAcknowledgement(outcome: NikonFocusRackDriveOutcome) async throws
    {
        let (model, native, wire, rack) = try await fixture()
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        rack.requestAFSetup()
        try await drain(model, rack: rack)
        // Request a real setup change before the stale display misses an entered MF chunk.
        await wire.set(.area, value: "Wide-L")
        model.applyBootstrapObservation(
            .property(.movieFocusMeteringMode, Data(ByteCoding.uint16LE(0x8019))))
        model.debugSeedFocusAF(recording: false)
        rack.requestAFSetup()
        let held = FocusAFHeldChunk()
        let access = NikonFocusRackAccess(
            isCurrent: { true }, prepareRun: { _ in true }, requestStop: { _ in },
            driveChunk: { _, _, _ in await held.drive() },
            refreshSafety: {
                try .init(
                    reported: .init(
                        focalLength: "70", focalMinX100: 7000, focalMaxX100: 7000,
                        apertureMinX100: 280, focusMode: "AF-S", focusArea: "Auto",
                        focusSubject: "Off",
                        captureSelector: .video))
            })
        let ticks = AsyncStream<Void>.makeStream()
        let now = OSAllocatedUnfairLock(initialState: 100.0)
        defer { ticks.continuation.finish() }
        let controller = FocusRackController(
            driver: access,
            clock: .init(
                now: { now.withLock { $0 } },
                sleep: { _ in
                    _ = await ticks.stream.first { _ in true }
                }))
        var observation = FocusRackObservation(
            sessionID: model.focusRackObservation().sessionID, connected: true,
            foregroundOwner: true,
            recording: false, frameSequence: 1,
            focus: .init(
                trackingAFActive: false, subjectDetectionActive: false,
                boxCount: 1, selectedBoxIndex: nil), focusResult: "focused")
        await controller.observe(observation)
        for await state in await controller.states() {
            if state.capabilities.canNudge { break }
        }
        now.withLock { $0 += 0.01 }
        observation.frameSequence = 2
        try await controller.handle(
            .capture(markID: "A", expectedFrameSequence: 2), observation: observation)
        let displayedIdle = await controller.snapshot()
        #expect(displayedIdle.captures.map(\.markID) == ["A"])
        #expect(displayedIdle.capabilities.canNudge)
        try await controller.handle(.nudge(towardNear: false, steps: 1))
        ticks.continuation.yield(())
        await held.waitForDrive()
        rack.present(displayedIdle)
        rack.debugBindController(controller)
        await wire.holdNextRead(.movieFocusMode)
        let preparing = Task { await model.debugServiceFocusAFSettings() }
        await wire.waitForRead()
        rack.closePanel()
        #expect(!rack.isActive && rack.modeSwitchPending)
        #expect(!(await model.debugServiceFocusAFSettings()))
        #expect(await wire.writeCount == 3)
        await wire.releaseRead()
        #expect(await preparing.value)
        #expect(model.debugPendingCameraWriteCount == 0)
        #expect(rack.modeSwitchPending && rack.afSettings.pending == nil)
        if outcome == .cancelledReady {
            rack.open()
            #expect(rack.isActive && rack.modeSwitchPending)
            #expect(!(await model.debugServiceFocusAFSettings()))
        }
        await held.release(outcome)
        await rack.debugWaitForFocusStop()
        let settled = await controller.snapshot()
        #expect(settled.program.marks.isEmpty && settled.captures.isEmpty)
        if outcome == .cancelledUnconfirmed {
            #expect(settled.reconnectRequired)
            #expect(!rack.allowsAutofocus)
            #expect(!(await model.debugServiceFocusAFSettings()))
            #expect(await wire.writeCount == 3)
            await controller.close()
            return
        }
        #expect(!rack.modeSwitchPending)
        try await drain(model, rack: rack)
        #expect(await wire.values() == .timedRack)
        rack.closePanel()
        await rack.debugWaitForFocusStop()
        try await drain(model, rack: rack)
        #expect(await wire.values() == .init(mode: "AF-F", area: "Wide-L", subject: "People"))
        await controller.close()
    }

    @Test("Replacement sessions never inherit restoration ownership")
    func replacementAbandonsRestoration() async throws {
        let (model, native, wire, rack) = try await fixture()
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        rack.requestAFSetup()
        try await drain(model, rack: rack)
        rack.closePanel()
        #expect(await model.debugServiceFocusAFSettings())
        let replacementWire = FocusAFQueueTransport(values: .timedRack)
        let replacement = try await NativeCameraSession.establish(
            transport: replacementWire, host: "usb:SIMULATED-af-replacement",
            cameraName: "SIMULATED",
            requestPairing: false)
        defer { replacement.close() }
        model.debugAdoptEstablishedMediaSession(replacement)
        #expect(!rack.afSettingsPending && rack.afSettings.sessionID == nil)
        _ = await model.debugServiceNextCameraWrite()
        #expect(await replacementWire.writeCount == 0)
        #expect(await wire.writeCount == 3)
    }

    @Test(
        "An invalid or throwing AF pre-write read fails setup without inventing a camera control lock",
        arguments: [false, true])
    func failedAFPrewriteReadDoesNotLockFocusControl(readThrows: Bool) async throws {
        let (model, native, wire, rack) = try await fixture()
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        rack.requestAFSetup()
        #expect(await model.debugServiceFocusAFSettings())
        let change = try #require(rack.afSettings.pending)
        let write = try #require(change.property.write(change.value))
        if readThrows {
            await wire.failNextRead(write.property)
        } else {
            await wire.shortNextRead(write.property)
        }
        #expect(await model.debugServiceNextCameraWrite())
        #expect(await wire.writeCount == 0)
        #expect(rack.afSettingsFailure != nil)
        #expect(!model.lockedControls.contains(.focus))
        rack.requestAFSetup()
        try await drain(model, rack: rack)
        #expect(await wire.values() == .timedRack)
        #expect(await wire.writeCount == 3)
    }

    @Test("Authority-expiry queue pruning defers an unsent AF change so setup can resume")
    func authorityExpiryDefersQueuedAFChange() async throws {
        let (model, native, wire, rack) = try await fixture()
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        model.debugEnqueueCameraWrite(.movieBaseISO)
        rack.requestAFSetup()
        #expect(await model.debugServiceFocusAFSettings())
        #expect(model.debugPendingCameraWriteCount == 2)
        #expect(rack.afSettings.pending != nil)
        rack.revokeAFWrite()
        await wire.expireNextWrite(.movieBaseISO)
        #expect(await model.debugServiceNextCameraWrite())
        #expect(model.debugPendingCameraWriteCount == 0)
        #expect(rack.afSettings.pending == nil)
        #expect(rack.afSettingsPending)
        #expect(await wire.writeCount == 0)
        try await drain(model, rack: rack)
        #expect(await wire.values() == .timedRack)
    }

    private func drain(
        _ model: NativeAppModel, rack: FocusRackModel,
        result: PTPLiveViewFocusInfo.FocusResult = .focused
    ) async throws {
        for _ in 0..<12 {
            model.debugSeedFocusAF(recording: false, result: result)
            _ = await model.debugServiceFocusAFSettings()
            _ = await model.debugServiceNextCameraWrite()
            if !rack.afSettingsPending { break }
        }
        #expect(!rack.afSettingsPending)
        #expect(rack.afSettingsFailure == nil)
    }

    @Test("TIMED waits for the last power zoom release and focal length readback")
    func timedWaitsForRepeatedPowerZoom() async throws {
        let (model, native, wire, rack) = try await fixture(values: .timedRack)
        defer {
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        rack.closePanel()
        model.applyCameraRead(.lensTypeML, Data(ByteCoding.uint64LE(1 << 8)))
        try #require(model.showsPowerZoom && rack.canChangeMode)
        await wire.holdNextRead(.focalLength)
        model.startPowerZoom(.tele)
        model.stopPowerZoom()
        await wire.waitForRead()
        model.startPowerZoom(.tele)
        model.stopPowerZoom()
        await wire.holdNextRead(.focalLength)
        await wire.releaseRead()
        await wire.waitForRead()

        #expect(!model.focusRackObservation().externalFocusIdle)
        model.openFocusRack()
        #expect(!rack.isActive)
        let settled = AsyncStream<Void>.makeStream()
        withObservationTracking {
            _ = model.focusControlExternalFocusIdle
        } onChange: {
            settled.continuation.yield(())
        }
        await wire.releaseRead()
        if !model.focusControlExternalFocusIdle {
            var events = settled.stream.makeAsyncIterator()
            _ = await events.next()
        }
        #expect(model.focusRackObservation().externalFocusIdle)
        model.openFocusRack()
        #expect(rack.isActive)
    }

    private func fixture(
        values: FocusAFSettingsValues = .init(mode: "AF-F", area: "Wide-S", subject: "People")
    ) async throws -> (NativeAppModel, NativeCameraSession, FocusAFQueueTransport, FocusRackModel) {
        let wire = FocusAFQueueTransport(values: values)
        let native = try await NativeCameraSession.establish(
            transport: wire, host: "usb:SIMULATED-af-settings", cameraName: "SIMULATED",
            requestPairing: false)
        let model = NativeAppModel()
        model.debugAdoptEstablishedMediaSession(native)
        model.connection = .connected
        model.isMonitorPresented = true
        model.applyBootstrapObservation(.property(.liveViewSelector, Data([1])))
        for property in FocusAFProperty.allCases {
            let value = try #require(values[property])
            let write = try #require(property.write(value))
            model.applyBootstrapObservation(.property(write.property, write.data))
        }
        model.debugSeedFocusAF(recording: false)
        let rack = FocusRackModel(model: model)
        model.focusRack = rack
        return (model, native, wire, rack)
    }
}

private actor FocusAFQueueTransport: CameraTransport {
    nonisolated let kind = CameraTransportKind.usb
    private let establishment = LargeTransferTransport(operations: [
        .setDevicePropValue, .setDevicePropValueEx, .getDevicePropValue, .getDevicePropValueEx,
        .deviceReady, .changeAfArea, .powerZoomDrive,
    ])
    private var properties: [UInt32: Data] = [PTPPropertyCode.liveViewSelector.rawValue: Data([1])]
    private var readiness = PTPResponseCode.ok
    private var ignoreWrites = false
    private var shortRead: PTPPropertyCode?
    private var failedRead: PTPPropertyCode?
    private var expiredWrite: PTPPropertyCode?
    private var heldRead: PTPPropertyCode?
    private var readCompletion: CheckedContinuation<Void, Never>?
    private let readStarted = AsyncStream<Void>.makeStream()
    private(set) var writeCount = 0
    private(set) var readinessPollCount = 0
    private static let afProperties: Set<UInt32> = [
        PTPPropertyCode.movieFocusMode.rawValue, PTPPropertyCode.movieFocusMeteringMode.rawValue,
        PTPPropertyCode.movieAFSubjectDetection.rawValue,
    ]

    init(values: FocusAFSettingsValues) {
        for property in FocusAFProperty.allCases {
            if let value = values[property], let write = property.write(value) {
                properties[write.property.rawValue] = write.data
            }
        }
    }
    func set(_ property: FocusAFProperty, value: String) {
        if let write = property.write(value) { properties[write.property.rawValue] = write.data }
    }
    func setReadiness(_ value: PTPResponseCode) { readiness = value }
    func setIgnoreWrites(_ value: Bool) { ignoreWrites = value }
    func shortNextRead(_ property: PTPPropertyCode) { shortRead = property }
    func failNextRead(_ property: PTPPropertyCode) { failedRead = property }
    func expireNextWrite(_ property: PTPPropertyCode) { expiredWrite = property }
    func holdNextRead(_ property: PTPPropertyCode) { heldRead = property }
    func waitForRead() async { _ = await readStarted.stream.first { _ in true } }
    func releaseRead() {
        readCompletion?.resume()
        readCompletion = nil
    }
    func values() -> FocusAFSettingsValues {
        let snapshot = properties.reduce(PTPCameraPropertySnapshot()) { snapshot, entry in
            guard let property = PTPPropertyCode(rawValue: entry.key) else { return snapshot }
            return snapshot.applying(property: property, data: entry.value)
        }
        return .init(
            mode: snapshot.focusMode, area: snapshot.focusArea, subject: snapshot.focusSubject)
    }
    func executeTransaction(
        operationCode: PTPOperationCode, transactionID: UInt32?, parameters: [UInt32],
        dataPhase: PTPDataPhase, dataOut: Data?, deadline: Duration?
    ) async throws -> PTPIPTransactionResult {
        try await transact(
            operationCode, transactionID, parameters, dataPhase, dataOut, deadline, admission: nil)
    }
    func executeTransaction(
        operationCode: PTPOperationCode, transactionID: UInt32?, parameters: [UInt32],
        dataPhase: PTPDataPhase, dataOut: Data?, deadline: Duration?,
        admission: NikonCommandAdmission
    ) async throws -> PTPIPTransactionResult {
        try await transact(
            operationCode, transactionID, parameters, dataPhase, dataOut, deadline,
            admission: admission)
    }
    private func transact(
        _ operation: PTPOperationCode, _ transaction: UInt32?, _ parameters: [UInt32],
        _ phase: PTPDataPhase, _ output: Data?, _ deadline: Duration?,
        admission: NikonCommandAdmission?
    ) async throws -> PTPIPTransactionResult {
        try admission?.requireCurrent()
        if operation == .getDeviceInfo {
            return try await establishment.executeTransaction(
                operationCode: operation, transactionID: transaction, parameters: parameters,
                dataPhase: phase, dataOut: output, deadline: deadline)
        }
        let property = parameters.first ?? 0
        if failedRead?.rawValue == property,
            operation == .getDevicePropValue || operation == .getDevicePropValueEx
        {
            failedRead = nil
            throw CocoaError(.fileReadUnknown)
        }
        if operation == .setDevicePropValue || operation == .setDevicePropValueEx {
            if expiredWrite?.rawValue == property {
                expiredWrite = nil
                throw NativeCameraSessionError.commandAuthorityExpired
            }
            if !ignoreWrites { properties[property] = output }
            if Self.afProperties.contains(property) { writeCount += 1 }
        }
        if operation == .getDevicePropValue, property == heldRead?.rawValue {
            heldRead = nil
            readStarted.continuation.yield(())
            await withCheckedContinuation { readCompletion = $0 }
        }
        if operation == .deviceReady { readinessPollCount += 1 }
        let code = operation == .deviceReady ? readiness : .ok
        let response = ByteCoding.uint16LE(code.rawValue) + ByteCoding.uint32LE(transaction ?? 1)
        var data =
            operation == .getDevicePropValue || operation == .getDevicePropValueEx
            ? properties[property] ?? Data() : Data()
        if shortRead?.rawValue == property,
            operation == .getDevicePropValue || operation == .getDevicePropValueEx
        {
            shortRead = nil
            data = Data()
        }
        return .init(operationResponse: try .init(payloadBytes: response), data: data)
    }
    func nextEvent() async throws -> PTPEvent { throw NativeCameraSessionError.connectionClosed }
    nonisolated func close() {}
}

private actor FocusAFHeldChunk {
    private let started = AsyncStream<Void>.makeStream()
    func waitForDrive() async { _ = await started.stream.first { _ in true } }
    private var completion: CheckedContinuation<NikonFocusRackDriveOutcome, Never>?
    func drive() async -> NikonFocusRackDriveOutcome {
        started.continuation.yield(())
        return await withCheckedContinuation { completion = $0 }
    }
    func release(_ outcome: NikonFocusRackDriveOutcome) {
        completion?.resume(returning: outcome)
        completion = nil
    }
}
