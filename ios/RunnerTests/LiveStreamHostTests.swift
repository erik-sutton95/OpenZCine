import Observation
import OpenZCineCore
import Testing
import UIKit
import XCTest
import os

@testable import OpenCineNikon
@testable import Runner

/// Live streaming's host values in OpenZCine: no route without a live picture, the shared
/// coordinator on the root model, and a clean look that never carries assists. SIMULATED (no
/// camera).
@MainActor
final class LiveStreamHostTests: XCTestCase {
    func testNoCameraMeansNoRouteAndTheControlSaysToConnectOne() throws {
        let model = NativeAppModel()
        XCTAssertNil(model.liveStreamRoute)
        XCTAssertNil(model.liveStreamSource)
        let stream = try XCTUnwrap(model.liveStream)
        XCTAssertEqual(stream.settingsState.eligibilityNote, "Connect a camera to go live.")
    }

    func testTheCleanLookCarriesNoAssists() {
        let effects = NativeAppModel().liveStreamEffects
        XCTAssertFalse(effects.peaking || effects.zebra || effects.falseColor)
        XCTAssertFalse(effects.splitComparison)
    }
}

@MainActor
@Suite("Public stream picture ownership")
struct LiveStreamPictureTests {
    @MainActor private final class RecordingPublisher {
        private(set) var widths: [Int] = []

        func start(on model: NativeAppModel) async throws {
            try #require(await model.authorizeLiveStreamPicture { true })
            model.attachLiveStreamPicture { image, _ in self.widths.append(image.width) }
        }
    }

    private func camera() async throws -> NativeCameraSession {
        try await NativeCameraSession.establish(
            transport: LargeTransferTransport(operations: []), host: "usb:SIMULATED",
            cameraName: "SIMULATED", requestPairing: false)
    }

    private func connectedModel(_ camera: NativeCameraSession) -> NativeAppModel {
        let model = NativeAppModel()
        model.debugAdoptEstablishedMediaSession(camera)
        model.debugDeclareSessionPath(.usbC)
        model.connection = .connected
        return model
    }

    private func picture(width: Int) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(
            size: CGSize(width: CGFloat(width), height: 8), format: format
        ).image { context in
            context.fill(CGRect(x: 0, y: 0, width: CGFloat(width), height: 8))
        }
    }

    @Test func recordingEventDuringDecodeWinsOverEarlierStandby() async throws {
        let camera = try await camera()
        defer { camera.close() }
        let model = connectedModel(camera)
        let event = try PTPEvent(payloadBytes: [0x0A, 0xC1, 0, 0, 0, 0])
        let frame = PTPLiveViewFrame(jpeg: Data([1]), timecode: nil, isRecording: false)
        let consumed = await model.consumeCameraFrame(
            frame,
            delivery: .init(first: false, headerOnly: false, frameCounter: 1, bodyBusy: false),
            session: camera, incident: nil
        ) {
            #expect(model.reportedRecording == false)
            return await withCheckedContinuation { resume in
                Task { @MainActor in
                    model.handlePolledDeviceEvent(event, session: camera)
                    resume.resume(returning: picture(width: 16))
                }
            }
        }
        #expect(consumed)
        #expect(model.isRecording)
        #expect(
            !NativeAppModel.backgroundEndsBodyLiveView(reportedRecording: model.reportedRecording))
    }

    @Test func equalGeometryDoesNotInvalidateStreamingChrome() async throws {
        let camera = try await camera()
        defer { camera.close() }
        let model = connectedModel(camera)
        func publish(_ width: Int) {
            let frame = picture(width: width)
            model.publishNativeFrame(frame, clean: frame, owner: .camera(camera))
        }
        publish(16)
        let changes = OSAllocatedUnfairLock(initialState: 0)
        withObservationTracking {
            _ = model.liveStream?.monitorState
            _ = model.liveStream?.settingsState
            _ = model.liveStreamSource
        } onChange: {
            changes.withLock { $0 += 1 }
        }
        for _ in 0..<12 { publish(16) }
        #expect(changes.withLock { $0 } == 0)
        publish(32)
        #expect(changes.withLock { $0 } == 1)
        #expect(model.liveStreamSource?.width == 32)
    }

    @Test func commandRequiresAPictureForExternalOutputs() async throws {
        let camera = try await camera()
        defer { camera.close() }
        let model = connectedModel(camera)
        model.isMonitorPresented = true
        model.operatorSession.declare(modes: [.live, .clean, .command])
        model.setDisplayMode(.command)
        try #require(model.displayMode == .command)
        #expect(!model.currentWatchRelayState().feedLive)
        let publisher = RecordingPublisher()
        try await publisher.start(on: model)
        #expect(model.currentWatchRelayState().feedLive)
        model.endLiveStream()
        #expect(!model.currentWatchRelayState().feedLive)
        model.isRelayBroadcasting = true
        #expect(model.currentWatchRelayState().feedLive)
    }

    @Test("Disconnecting and watching a relay keeps its pictures on the monitor only")
    func cameraToWatcher() async throws {
        let camera = try await camera()
        defer { camera.close() }
        let model = connectedModel(camera)
        let local = picture(width: 16)
        let watched = picture(width: 32)
        let client = MonitorRelayClient()
        let publisher = RecordingPublisher()
        model.publishNativeFrame(local, clean: local, owner: .camera(camera))
        try await publisher.start(on: model)
        model.publishNativeFrame(local, clean: local, owner: .camera(camera))
        #expect(publisher.widths == [16])

        model.clearCameraSessionState(resetConnection: true)
        model.videoSource = .relay
        model.connection = .connected
        model.publishNativeFrame(watched, clean: watched, owner: .relay(client))
        #expect(model.liveFrameImage === watched)
        #expect(model.liveStreamRoute == nil)
        let allowed = await model.authorizeLiveStreamPicture { true }
        #expect(!allowed)
        #expect(publisher.widths == [16])
    }

    @Test("An eligible camera route cannot authorize a relay picture at submission")
    func unexpectedRelayPicture() async throws {
        let camera = try await camera()
        defer { camera.close() }
        let model = connectedModel(camera)
        let frame = picture(width: 16)
        let client = MonitorRelayClient()
        let publisher = RecordingPublisher()
        try await publisher.start(on: model)
        model.publishNativeFrame(frame, clean: frame, owner: .camera(camera))
        model.submitLiveStreamPicture(picture(width: 32), owner: .relay(client))
        model.publishNativeFrame(frame, clean: frame, owner: .camera(camera))
        #expect(publisher.widths == [16])
    }

    @Test("A replacement camera on the same route needs a new Go live")
    func replacementCamera() async throws {
        let first = try await camera()
        let next = try await camera()
        defer {
            first.close()
            next.close()
        }
        let model = connectedModel(first)
        let frame = picture(width: 16)
        let replacement = picture(width: 32)
        model.publishNativeFrame(frame, clean: frame, owner: .camera(first))
        let publisher = RecordingPublisher()
        try await publisher.start(on: model)
        model.publishNativeFrame(frame, clean: frame, owner: .camera(first))
        model.clearCameraSessionState(resetConnection: false, preserveMonitorSurface: true)
        #expect(model.liveFrameImage === frame)
        model.debugAdoptEstablishedMediaSession(next)
        #expect(model.liveStreamSource == nil)
        model.publishNativeFrame(replacement, clean: replacement, owner: .camera(next))
        #expect(publisher.widths == [16])

        try await publisher.start(on: model)
        model.publishNativeFrame(replacement, clean: replacement, owner: .camera(next))
        #expect(publisher.widths == [16, 32])
    }

    @Test("Retiring the picture ends publication even if the same camera resumes")
    func retiredPicture() async throws {
        let camera = try await camera()
        defer { camera.close() }
        let model = connectedModel(camera)
        let frame = picture(width: 16)
        let publisher = RecordingPublisher()
        try await publisher.start(on: model)
        model.publishNativeFrame(frame, clean: frame, owner: .camera(camera))
        model.liveFrameImage = nil
        model.publishNativeFrame(frame, clean: frame, owner: .camera(camera))
        #expect(publisher.widths == [16])
    }

    @Test("Switching cameras during microphone permission cancels the pending start")
    func sourceChangesDuringPermission() async throws {
        let first = try await camera()
        let next = try await camera()
        defer {
            first.close()
            next.close()
        }
        let model = connectedModel(first)
        let allowed = await model.authorizeLiveStreamPicture {
            model.debugAdoptEstablishedMediaSession(next)
            return true
        }
        #expect(!allowed)
    }
}
