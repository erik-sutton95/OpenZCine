import Foundation
import OpenCineMedia
import OpenCineRelay
import OpenZCineCore
import XCTest

@testable import Runner

private typealias MonitorAssistTool = OpenZCineCore.MonitorAssistTool

/// A watched feed follows the broadcaster's look by default; Off and This Device override it,
/// an older broadcaster leaves this device's own LUT, and playback never follows the host.
@MainActor
final class RelayViewerLookTests: XCTestCase {
    private var savedChoice: Any?

    override func setUp() async throws {
        savedChoice = UserDefaults.standard.object(forKey: NativeAppModel.relayViewerLookKey)
        UserDefaults.standard.removeObject(forKey: NativeAppModel.relayViewerLookKey)
    }

    override func tearDown() async throws {
        UserDefaults.standard.set(savedChoice, forKey: NativeAppModel.relayViewerLookKey)
    }

    private func watcher(ownLUT: Bool) -> NativeAppModel {
        let model = NativeAppModel(assist: .scratch())
        model.assistConfiguration.selectedLUT = .builtIn(.log3G10Rec709)
        model.assist.set(.lut, visible: ownLUT, context: .liveView)
        model.videoSource = .relay
        return model
    }

    func testFollowHostIsTheDefaultAndShowsTheHostsLookWithTheLUTToolOff() {
        let model = watcher(ownLUT: false)
        XCTAssertEqual(model.relayViewerLook, .followHost)
        model.relayHostRevision = MonitorRelayProtocol.revision
        model.relayHostLook = MonitorRelayLook(builtInID: "Mono", name: "Mono", cube: nil)
        XCTAssertEqual(model.liveImageEffects.lut, .builtIn(.monochrome))

        model.relayHostLook = .off
        XCTAssertNil(model.liveImageEffects.lut)
    }

    func testUntilTheHostsLookArrivesAndForAnOlderHostThisDevicesLUTApplies() {
        let model = watcher(ownLUT: true)
        XCTAssertEqual(model.liveImageEffects.lut, .builtIn(.log3G10Rec709))
        model.relayHostRevision = 0
        XCTAssertEqual(model.liveImageEffects.lut, .builtIn(.log3G10Rec709))
    }

    func testOffAndThisDeviceOverrideTheHost() {
        let model = watcher(ownLUT: true)
        model.relayHostRevision = MonitorRelayProtocol.revision
        model.relayHostLook = MonitorRelayLook(builtInID: "Mono", name: "Mono", cube: nil)
        model.relayViewerLook = .off
        XCTAssertNil(model.liveImageEffects.lut)
        model.relayViewerLook = .own
        XCTAssertEqual(model.liveImageEffects.lut, .builtIn(.log3G10Rec709))
        XCTAssertEqual(
            UserDefaults.standard.string(forKey: NativeAppModel.relayViewerLookKey), "own")
    }

    func testAnImportedHostCubeRendersFromTheSharedStore() throws {
        let model = watcher(ownLUT: false)
        let cube = MonitorLUT.monochrome.cube(size: 3)
        model.relayHostRevision = MonitorRelayProtocol.revision
        model.relayHostLookGeneration = HostSharedLUTStore.shared.adopt(cube)
        model.relayHostLook = MonitorRelayLook(builtInID: nil, name: "Show LUT", cube: cube)
        let selection = try XCTUnwrap(model.liveImageEffects.lut)
        XCTAssertEqual(
            selection,
            .sharedByHost(name: "Show LUT", generation: model.relayHostLookGeneration))
        XCTAssertEqual(model.armedLUT(selection: selection, exposure: nil)?.cube, cube)
    }

    func testPlaybackAndTheOwnCameraIgnoreTheHostsLook() {
        let model = watcher(ownLUT: false)
        model.relayHostRevision = MonitorRelayProtocol.revision
        model.relayHostLook = MonitorRelayLook(builtInID: "Mono", name: "Mono", cube: nil)
        XCTAssertNotEqual(model.playbackImageEffects.lut, .builtIn(.monochrome))
        model.videoSource = .cameraLiveView
        XCTAssertNil(model.liveImageEffects.lut)
    }
}
