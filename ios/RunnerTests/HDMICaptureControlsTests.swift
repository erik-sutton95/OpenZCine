import Foundation
import OpenCineApple
import OpenZCineCore
import Testing

@testable import Runner

/// The iPad HDMI controls (#443): the monitor pill, the signal-loss copy and the per-device mode
/// memory.
@MainActor
@Suite struct HDMICaptureControlsTests {
    @Test func thePillReadsOffStartingOrOn() {
        let streaming = UVCVideoSourceState.streaming(deviceName: "Link", format: nil)
        #expect(HDMIPillState(source: .hdmiCapture, capture: streaming) == .on)
        #expect(HDMIPillState(source: .hdmiCapture, capture: .starting) == .starting)
        #expect(HDMIPillState(source: .hdmiCapture, capture: .waitingForDevice) == .off)
        #expect(HDMIPillState(source: .hdmiCapture, capture: .failed(reason: "x")) == .off)
        // The camera's own live view is the picture: HDMI is off whatever capture last said.
        #expect(HDMIPillState(source: .cameraLiveView, capture: streaming) == .off)
        #expect(HDMIPillState.on.label == "ON")
        #expect(HDMIPillState.starting.label == "STARTING")
    }

    /// The toolbar stays clean without a capture device; HDMI as the source keeps the pill so the
    /// operator can always switch back.
    @Test func thePillShowsWhileADeviceIsAttachedOrHDMIIsTheSource() {
        #expect(
            HDMIPillState.isShown(
                supportedHardware: true, deviceAttached: true, source: .cameraLiveView))
        #expect(
            !HDMIPillState.isShown(
                supportedHardware: true, deviceAttached: false, source: .cameraLiveView))
        #expect(
            HDMIPillState.isShown(
                supportedHardware: true, deviceAttached: false, source: .hdmiCapture))
        #expect(
            !HDMIPillState.isShown(
                supportedHardware: false, deviceAttached: true, source: .cameraLiveView))
    }

    @Test func aTapSwitchesTheSourceOrOpensSettings() {
        #expect(HDMIPillTap(source: .cameraLiveView, canSwitch: true) == .switchTo(.hdmiCapture))
        #expect(HDMIPillTap(source: .hdmiCapture, canSwitch: true) == .switchTo(.cameraLiveView))
        // A capture-only monitor has no camera picture to switch to.
        #expect(HDMIPillTap(source: .hdmiCapture, canSwitch: false) == .openSettings)
    }

    /// A live picture that stops says the signal was lost until a frame arrives again; a first
    /// start is just starting.
    @Test func signalLossIsNamedUntilThePictureReturns() {
        let live = UVCVideoSourceState.streaming(deviceName: "Link", format: nil)
        var recovering = false
        let sequence: [(UVCVideoSourceState, Bool)] = [
            (.starting, false), (live, false), (.starting, true), (.starting, true),
            (live, false), (.waitingForDevice, false), (.starting, false),
        ]
        var previous = UVCVideoSourceState.waitingForDevice
        for (next, expected) in sequence {
            recovering = UVCVideoSourceState.isRecoveringSignal(
                previous: previous, next: next, wasRecovering: recovering)
            #expect(recovering == expected, "\(previous) -> \(next)")
            previous = next
        }
    }

    @Test func aChosenModeIsRememberedPerDevice() throws {
        let suite = "hdmi-capture-tests-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = HDMICaptureModeStore(defaults: defaults)
        let fast = UVCCaptureMode(width: 1920, height: 1080, framesPerSecond: 60)
        store.setMode(fast, for: "dongle-a")
        #expect(store.mode(for: "dongle-a") == fast)
        #expect(store.mode(for: "dongle-b") == nil)
        // A relaunch reads the same choice.
        #expect(HDMICaptureModeStore(defaults: defaults).mode(for: "dongle-a") == fast)
        store.setMode(nil, for: "dongle-a")
        #expect(store.mode(for: "dongle-a") == nil)
    }

    @Test func modesReadAsTheOperatorKnowsThem() {
        #expect(
            UVCCaptureMode(width: 1920, height: 1080, framesPerSecond: 60_000.0 / 1_001)
                .operatorLabel == "1080p 59.94")
        #expect(
            UVCCaptureMode(width: 3840, height: 2160, framesPerSecond: 30).operatorLabel
                == "2160p 30")
        #expect(
            UVCCaptureMode(width: 4096, height: 2160, framesPerSecond: 24_000.0 / 1_001)
                .operatorLabel == "4096×2160 23.98")
        #expect(
            UVCCaptureMode(width: 1920, height: 1080, framesPerSecond: 29.5).operatorLabel
                == "1080p 29.5")
    }

    @Test func twoIdenticalDevicesGetDistinctNames() {
        let names = HDMICaptureDeviceNames.distinct([
            (id: "a", name: "USB3 Video"), (id: "b", name: "USB3 Video"),
            (id: "c", name: "Cam Link"),
        ])
        #expect(names.map(\.name) == ["USB3 Video", "USB3 Video 2", "Cam Link"])
        #expect(names.map(\.id) == ["a", "b", "c"])
    }
}
