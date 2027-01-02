import OpenZCineCore
import Testing
import UIKit
import XCTest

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
