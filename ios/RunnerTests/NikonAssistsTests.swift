import MonitorPresentation
import OpenCineAppKit
import OpenCineApple
import OpenCineHostedAccessibility
import OpenCineMedia
import OpenCineNikon
import SwiftUI
import UIKit
import XCTest

import class OpenCineCameraVocabulary.CustomLUTStore

@testable import OpenZCineCore
@testable import Runner

private typealias MonitorAssistTool = OpenZCineCore.MonitorAssistTool

extension MonitorAssistState where Looks == NikonMonitorLooks {
    /// A state on its own throwaway defaults suite, so tests never read or write the app's.
    static func scratch() -> NikonAssistState {
        restore(storage: UserDefaults(suiteName: "NikonAssists.\(UUID().uuidString)")!)
    }
}

/// Nikon's assists on the shared Pocket / Insta `MonitorAssistState`: the Nikon-only mapping, the
/// DISP 2 pin filter, and the one-time copy of the operator's Nikon blobs.
@MainActor
final class NikonAssistsTests: XCTestCase {
    private var defaults: UserDefaults!
    private var suite = ""

    override func setUp() async throws {
        suite = "NikonAssistsTests.\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: suite)
    }

    override func tearDown() async throws {
        defaults.removePersistentDomain(forName: suite)
    }

    /// A second, untouched install inside one test.
    private func reinstall() {
        defaults.removePersistentDomain(forName: suite)
        suite = "NikonAssistsTests.\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: suite)
    }

    private func relaunch() -> NikonAssistState { .restore(storage: defaults) }

    /// Writes the Nikon blobs a pre-migration build left behind, then launches once.
    private func migrate(preferences: [String: Any] = [:], configuration: [String: Any] = [:])
        throws -> NikonAssistState
    {
        defaults.set(
            try JSONSerialization.data(withJSONObject: preferences),
            forKey: NikonAssistState.legacyPreferencesKey)
        defaults.set(
            try JSONSerialization.data(withJSONObject: configuration),
            forKey: NikonAssistState.legacyConfigurationKey)
        return relaunch()
    }

    private func crushClip(_ configuration: [String: Any]) throws -> MonitorCrushClipCompensation {
        try migrate(configuration: configuration).crushClipCompensation
    }

    // MARK: - Mapping

    func testEveryNikonToolSavesUnderItsSharedName() {
        for tool in MonitorAssistTool.allCases {
            XCTAssertEqual(tool.selection.rawValue, tool.rawValue)
        }
        XCTAssertFalse(MonitorAssistTool.nikonCleanPinCases.contains(.evMeter))
        XCTAssertEqual(MonitorFalseColorSelection.stops.nikonScale, .video)
        XCTAssertEqual(MonitorFalseColorSelection.sceneStops.nikonScale, .stops)
    }

    func testCanonicalFalseColorChoicesReachDistinctNativeScalesAndPersistRead() {
        let state = relaunch()
        XCTAssertEqual(
            NikonAssistMenuAdapter.falseColorScales.map(\.referenceScaleLabel),
            ["CineStop", "Video", "IRE", "Limits"])
        XCTAssertEqual(
            NikonAssistMenuAdapter.falseColorScales.map(\.nikonScale),
            [.stops, .video, .ire, .limits])
        XCTAssertFalse(state.falseColorRec709)
        for scale in NikonAssistMenuAdapter.falseColorScales {
            state.falseColorScale = scale
            state.falseColorRec709 = true
            state.persist()
            let restored = relaunch()
            XCTAssertEqual(restored.falseColorScale, scale)
            XCTAssertTrue(restored.falseColorRec709)
        }
    }

    func testMirrorOptionsPersistBothAxesWithoutActivatingPlayback() {
        let state = relaunch()
        XCTAssertTrue(MonitorAssistTool.mirror.hasConfiguration)
        XCTAssertTrue(state.mirrorHorizontal)
        XCTAssertFalse(state.mirrorVertical)
        state.mirrorHorizontal = false
        state.mirrorVertical = true
        state.set(.mirror, visible: true, context: .liveView)
        state.persist()
        let restored = relaunch()
        XCTAssertFalse(restored.mirrorHorizontal)
        XCTAssertTrue(restored.mirrorVertical)
        XCTAssertTrue(restored.isVisible(.mirror))
        XCTAssertFalse(restored.isPlaybackVisible(.mirror))
    }

    /// ZAA-227 / ZAA-228 twin: Z shipped 100 IRE highlight zebras and a quarter stop of crush/clip
    /// tolerance; the shared 99 IRE and zero are Pocket's.
    func testAFreshInstallTakesTheSharedDefaultsWithNikonZebraAndCompensation() {
        let state = relaunch()
        XCTAssertEqual(state.liveTools, [.lut])
        XCTAssertTrue(state.playbackTools.isEmpty)
        XCTAssertTrue(state.lutEnabled)
        XCTAssertFalse(state.splitComparison)
        XCTAssertTrue(state.splitVertical)
        XCTAssertEqual(state.zebraHighlightIRE, 100)
        XCTAssertEqual(state.crushClipCompensation, .quarter)
        XCTAssertEqual(state.cleanViewPinnedTools, [.lut, .peaking, .desqueeze, .mirror])
    }

    /// SIMULATED: real model and compositor; no session or native camera is created.
    func testVideoPlaybackKeepsItsCalibrationWhileLivePhotoAndOfflineMappingsDiffer() throws {
        for connected in [true, false] {
            let model = NativeAppModel(assist: relaunch())
            model.connection = connected ? .connected : .disconnected
            // SIMULATED: a body that reports R3D NE. The chrome no longer starts from the
            // preview fixture (A1-03), so the reported codec is stated here.
            model.cameraState = .preview
            model.applyDemoProperty(.liveViewSelector, data: Data([0]))
            XCTAssertTrue(model.isPhotographyMode)
            XCTAssertFalse(model.isDemoSession)
            XCTAssertEqual(model.exposureSignalMapping.curve, .srgb)
            // Connected: the body's R3D NE. Offline: the shared unreported-movie fallback.
            XCTAssertEqual(
                model.playbackExposureSignalMapping.curve, connected ? .redLog3G10 : .nikonNLog)
            // A saved pair from before #470: a fresh turn-on makes false colour and zebra take
            // turns, but a restored pair still draws both, so both mappings are checked at once.
            model.assist.playbackVisibleTools.formUnion([.falseColor, .zebra])
            model.assist.set(.peaking, visible: true, context: .playback)
            model.assist.set(.peaking, visible: true, context: .liveView)
            XCTAssertEqual(
                try XCTUnwrap(model.liveImageEffects.peaking).gateScale,
                Peaking.gateScale(gradientScale: Peaking.displayReferredGradientScale))
            for scale in NikonAssistMenuAdapter.falseColorScales {
                model.assist.falseColorScale = scale
                for read709 in [false, true] {
                    model.assist.falseColorRec709 = read709
                    let effects = model.playbackImageEffects
                    XCTAssertEqual(try XCTUnwrap(effects.peaking).gateScale, 1)
                    let falseColor = try XCTUnwrap(effects.falseColor)
                    XCTAssertEqual(falseColor.mapping, model.playbackExposureSignalMapping)
                    XCTAssertEqual(falseColor.scale, scale.nikonScale)
                    XCTAssertEqual(falseColor.read709, read709)
                    XCTAssertEqual(
                        try XCTUnwrap(effects.zebra).mapping,
                        model.playbackExposureSignalMapping)
                }
            }
            // Verify what the shared playback engine draws, not only the input projection.
            model.assist.falseColorScale = .stops
            model.assist.falseColorRec709 = true
            let mapping = model.playbackExposureSignalMapping
            let projected = model.nikonPlaybackEffects(model.assist.playbackEffects)
            XCTAssertEqual(projected.transfer, mapping.curve.monitorTransfer)
            XCTAssertEqual(projected.resolvedClipByte, mapping.clipByte)
            XCTAssertTrue(projected.falseColor && projected.zebra && projected.peaking)
            XCTAssertEqual(projected.nativeImagePlan.peakingGateScale, 1)
            func paint(_ lookCurves: [MonitorTransfer: [Double]]) -> CubeLUT {
                MonitorFalseColorMapper(lookCurves: lookCurves).overlayPaintCube(
                    scale: projected.falseColorScale.liveScale, transfer: projected.transfer,
                    rec709: true, clipByte: projected.resolvedClipByte)
            }
            XCTAssertNotNil(MonitorAssistConfiguration.nikonPlayback.lookCurves[projected.transfer])
            XCTAssertNotEqual(
                paint(MonitorAssistConfiguration.nikonPlayback.lookCurves), paint([:]),
                "the Rec.709 read draws through the Nikon look on the shared engine")
        }
    }

    // MARK: - Persistence

    func testLiveAndPlaybackToolsPersistIndependently() {
        let state = relaunch()
        state.set(.lut, visible: false, context: .liveView)
        state.set(.falseColor, visible: true, context: .liveView)
        state.set(.peaking, visible: true, context: .liveView)
        state.set(.lut, visible: true, context: .playback)
        state.set(.histogram, visible: true, context: .playback)

        let reloaded = relaunch()
        XCTAssertEqual(reloaded.liveTools, [.falseColor, .peaking])
        XCTAssertEqual(reloaded.playbackTools, [.lut, .histogram])
    }

    func testWiredViewAssistOptionsSurviveARelaunch() {
        let state = relaunch()
        state.falseColorScale = .limits
        state.zebraHighlightIRE = 88
        state.zebraMidtone = false
        state.peakingColor = .green
        state.peakingSensitivity = .high
        state.crushClipCompensation = .threeQuarter
        state.persist()

        let reloaded = relaunch()
        XCTAssertEqual(reloaded.falseColorScale, .limits)
        XCTAssertEqual(reloaded.zebraHighlightIRE, 88)
        XCTAssertFalse(reloaded.zebraMidtone)
        XCTAssertEqual(reloaded.peakingColor, .green)
        XCTAssertEqual(reloaded.peakingSensitivity, .high)
        XCTAssertEqual(reloaded.crushClipCompensation, .threeQuarter)
    }

    /// OpenCine #438: the percent, Yellow and the mono background survive a relaunch, reach the
    /// live feed effects, and reset to 85%, Red and off. SIMULATED: no camera session.
    func testPeakingPercentYellowAndMonoBackgroundReachTheFeedAndReset() throws {
        let state = relaunch()
        state.peakingSensitivityPercent = 62
        state.peakingColor = .yellow
        state.peakingMonoBackground = true
        state.persist()

        let reloaded = relaunch()
        XCTAssertEqual(reloaded.peakingSensitivityPercent, 62)
        XCTAssertEqual(reloaded.peakingColor, .yellow)
        XCTAssertTrue(reloaded.peakingMonoBackground)

        let model = NativeAppModel(assist: reloaded)
        model.assist.set(.peaking, visible: true, context: .liveView)
        let peaking = try XCTUnwrap(model.liveImageEffects.peaking)
        XCTAssertEqual(peaking.sensitivityPercent, 62)
        XCTAssertEqual(peaking.color, .yellow)
        XCTAssertTrue(peaking.monoBackground)
        XCTAssertEqual(
            peaking.detectorSensitivity.ratioThreshold,
            MonitorPeakingSensitivityScale.ratioThreshold(percent: 62))

        reloaded.resetOptions(.peaking)
        XCTAssertEqual(reloaded.peakingSensitivityPercent, 85)
        XCTAssertEqual(reloaded.peakingColor, .red)
        XCTAssertFalse(reloaded.peakingMonoBackground)
    }

    /// Reset lands on the Nikon values, and a migrated operator who never moved them keeps them.
    func testResetsAndUntouchedMigrationsKeepTheNikonZebraAndCompensation() throws {
        let state = relaunch()
        state.zebraHighlightIRE = 80
        state.crushClipCompensation = .one
        state.resetOptions(.zebra)
        state.resetOptions(.histogram)
        XCTAssertEqual(state.zebraHighlightIRE, 100)
        XCTAssertEqual(state.crushClipCompensation, .quarter)
        state.crushClipCompensation = .one
        state.resetOptions(.trafficLights)
        XCTAssertEqual(state.crushClipCompensation, .quarter)

        reinstall()
        let untouched = try migrate(configuration: ["grid": ["thirds": true]])
        XCTAssertEqual(untouched.zebraHighlightIRE, 100)
        XCTAssertEqual(untouched.crushClipCompensation, .quarter)
    }

    func testAnExplicitZeroCompensationRoundTrips() {
        let state = relaunch()
        state.crushClipCompensation = .half
        state.persist()
        state.crushClipCompensation = .zero
        state.persist()
        XCTAssertEqual(relaunch().crushClipCompensation, .zero)
    }

    func testCleanViewPinsRoundTrip() {
        let state = relaunch()
        for tool in state.cleanViewPinnedTools { state.toggleCleanViewPin(tool) }
        state.toggleCleanViewPin(MonitorAssistTool.guides.selection)
        state.toggleCleanViewPin(MonitorAssistTool.histogram.selection)
        state.toggleCleanViewPin(MonitorAssistTool.histogram.selection)  // second toggle un-pins
        XCTAssertEqual(relaunch().cleanViewPinnedTools, [.guides])
    }

    func testTheCameraEVMeterCannotBePinned() {
        let state = relaunch()
        state.toggleCleanViewPin(MonitorAssistTool.evMeter.selection)
        XCTAssertFalse(state.cleanViewPinnedTools.contains(.evMeter))
    }

    // MARK: - DISP 2 pins

    func testCleanShowsTheStockPinsAndHidesEveryOtherTool() {
        let state = relaunch()
        for tool in MonitorAssistTool.activeCases {
            state.set(tool, visible: true, context: .liveView)
        }
        let stock = NikonAssistState.cleanViewDefaultPinnedTools
        for tool in MonitorAssistTool.activeCases {
            // #470: zebra came on after false colour, so false colour took its turn off.
            XCTAssertEqual(
                state.isVisible(tool.selection), tool != .falseColor, "\(tool) in live")
        }
        state.clean = true
        for tool in MonitorAssistTool.activeCases {
            XCTAssertEqual(
                state.isVisible(tool.selection), stock.contains(tool.selection),
                "\(tool) in clean must follow the stock pin set")
        }
    }

    func testCommandShowsNoFeedTool() {
        let model = NativeAppModel(assist: .restore(storage: defaults))
        model.assist.set(.peaking, visible: true, context: .liveView)
        model.operatorSession.declare(modes: [.live, .clean, .command])
        model.setDisplayMode(.command)
        XCTAssertTrue(model.renderedLiveAssistTools.isEmpty)
    }

    func testCleanShowsExactlyThePinnedToolsAndRestoresOnLeaving() {
        let state = relaunch()
        state.set(.lut, visible: false, context: .liveView)
        for tool in [MonitorAssistTool.histogram, .peaking, .guides] {
            state.set(tool, visible: true, context: .liveView)
        }
        state.cleanViewPinnedTools = [.peaking]
        state.clean = true
        XCTAssertEqual(
            MonitorAssistTool.activeCases.filter { state.isVisible($0.selection) }, [.peaking])
        // Leaving clean restores the operator's set untouched; the pin only ever filters.
        state.clean = false
        XCTAssertEqual(state.liveTools, [.histogram, .peaking, .guides])
    }

    func testAPinCannotResurrectASwitchedOffTool() {
        let state = relaunch()
        state.toggleCleanViewPin(MonitorAssistTool.waveform.selection)
        state.clean = true
        XCTAssertFalse(state.isVisible(MonitorAssistTool.waveform.selection))
    }

    func testPinsAreLiveViewOnly() {
        let state = relaunch()
        state.set(.histogram, visible: true, context: .playback)
        state.clean = true
        XCTAssertEqual(state.playbackTools, [.histogram])
    }

    // MARK: - 50/50 comparison

    func testSplitComparisonFollowsTheCleanViewPinLikeTheLUTItself() {
        let state = relaunch()
        state.splitComparison = true
        state.set(.lut, visible: true, context: .liveView)
        state.cleanViewPinnedTools = []
        func split() -> SplitComparisonOrientation? {
            LUTResolution.splitComparison(
                visibleTools: Set(
                    MonitorAssistTool.activeCases.filter { state.isVisible($0.selection) }),
                enabled: state.splitComparison, vertical: state.splitVertical)
        }
        XCTAssertNotNil(split())
        // Clean drops the tool unless pinned, so the comparison leaves with it.
        state.clean = true
        XCTAssertNil(split())
        state.cleanViewPinnedTools = [.lut]
        XCTAssertNotNil(split())
    }

    func testSplitOrientationSurvivesSwitchingTheComparisonOff() {
        let state = relaunch()
        state.splitComparison = true
        state.splitVertical = false
        state.persist()
        state.splitComparison = false
        state.persist()

        let reloaded = relaunch()
        XCTAssertFalse(reloaded.splitComparison)
        XCTAssertFalse(reloaded.splitVertical)
    }

    func testPlaybackToolsDoNotTouchTheScopeOrder() {
        let model = NativeAppModel(assist: .restore(storage: defaults))
        // The preferences live in the host app's defaults, which a demo launch may have written.
        model.preferences.scopeActivationOrder = []
        model.setAssist(.waveform, visible: true, context: .playback)
        XCTAssertTrue(model.preferences.scopeActivationOrder.isEmpty)
    }

    // MARK: - Palette

    func testPhotographyLeadsWithInstantPlaybackThenTheEVMeter() {
        let model = NativeAppModel(assist: .restore(storage: defaults))
        model.applyDemoProperty(.liveViewSelector, data: Data([0]))
        let photo = model.liveAssistPaletteTools.map(\.rawValue)
        let ranked = MonitorToolUsage().rankedIDs(in: photo, seed: nikonAssistUsageSeed)
        XCTAssertEqual(Array(ranked.prefix(2)), ["PLAY", "EV"])
    }

    /// A1-19: photography keeps the display tools Pocket, Insta and the Pocket baseline keep.
    func testPhotographyKeepsTheDisplayTools() {
        let model = NativeAppModel(assist: .restore(storage: defaults))
        model.applyDemoProperty(.liveViewSelector, data: Data([0]))
        XCTAssertTrue(model.isPhotographyMode)
        for tool in [
            MonitorAssistTool.guides, .crosshair, .grid, .level, .desqueeze, .mirror, .peaking,
            .falseColor, .zebra, .histogram,
        ] {
            XCTAssertTrue(model.liveAssistPaletteTools.contains(tool), "\(tool) leaves photo mode")
        }
        model.assist.set(.guides, visible: true, context: .liveView)
        XCTAssertTrue(model.renderedLiveAssistTools.contains(.guides))
    }

    /// ZIA-011..013: the cinema analysis tools leave Photo like the LUT (baseline
    /// `appliesToPhotography`, and Android Z), and the flip back to video restores them untouched.
    func testPhotographyDropsTheCinemaAnalysisToolsAndVideoRestoresThem() {
        let model = NativeAppModel(assist: .restore(storage: defaults))
        let analysis: [MonitorAssistTool] = [
            .waveform, .parade, .vectorscope, .trafficLights, .audioMeters,
        ]
        for tool in analysis { model.assist.set(tool, visible: true, context: .liveView) }
        model.applyDemoProperty(.liveViewSelector, data: Data([0]))
        XCTAssertTrue(model.isPhotographyMode)
        for tool in analysis {
            XCTAssertFalse(model.liveAssistPaletteTools.contains(tool), "\(tool) offered in photo")
            XCTAssertFalse(model.renderedLiveAssistTools.contains(tool), "\(tool) drawn in photo")
            XCTAssertTrue(model.assist.isVisible(tool.selection), "the saved switch stays on")
        }
        model.applyDemoProperty(.liveViewSelector, data: Data([1]))
        XCTAssertFalse(model.isPhotographyMode)
        for tool in analysis {
            XCTAssertTrue(model.liveAssistPaletteTools.contains(tool), "\(tool) missing in video")
        }
    }

    /// ZIA-039: a Fill chosen for video never crops the stills image area, and Photo offers no
    /// fit/fill key; the saved choice returns with video.
    func testPhotographyLaysOutTheWholeStillAndOffersNoFitFillChoice() {
        let model = NativeAppModel(assist: .restore(storage: defaults))
        let saved = model.preferences.portraitFeedAspect
        defer { model.preferences.portraitFeedAspect = saved }
        model.preferences.portraitFeedAspect = .fill
        XCTAssertEqual(model.livePortraitAspect, .fill)
        model.applyDemoProperty(.liveViewSelector, data: Data([0]))
        XCTAssertTrue(model.isPhotographyMode)
        XCTAssertNil(model.livePortraitAspect)
        XCTAssertEqual(model.preferences.portraitFeedAspect, .fill)
        model.applyDemoProperty(.liveViewSelector, data: Data([1]))
        XCTAssertEqual(model.livePortraitAspect, .fill)
    }

    /// S02-001 (#448): a director's first view of a log body is graded, as on Android. The preview
    /// is phone side only, and an operator who turns it off keeps it off across launches.
    func testAFreshInstallStartsWithTheLUTPreviewOn() {
        let state = relaunch()
        XCTAssertTrue(state.isOn(.lut))
        XCTAssertEqual(state.liveTools, [.lut])
        state.set(.lut, visible: false, context: .liveView)
        XCTAssertFalse(relaunch().isOn(.lut))
    }

    /// S02-015 (#448): Match Exposure pulls the recording's linear light before the cube on the
    /// live look, the playback look and the stream look. At 0 the look is the plain cube.
    func testMatchExposureReachesEveryLookInTheRecordingCurve() throws {
        let model = NativeAppModel(assist: relaunch())
        XCTAssertFalse(model.isPhotographyMode)
        XCTAssertNotNil(model.liveImageEffects.lut)
        XCTAssertNil(model.liveImageEffects.lutExposure, "0.0 grades with the plain cube")
        let plainKey = try XCTUnwrap(model.armedLUT(visibleTools: [.lut], playback: false)).key

        model.assist.nudgeLUTExposure(-1)
        let live = try XCTUnwrap(model.liveImageEffects.lutExposure)
        XCTAssertEqual(live.stops, -1)
        XCTAssertEqual(live.transfer, model.exposureSignalMapping.curve.monitorTransfer)
        model.assist.set(.lut, visible: true, context: .playback)
        let playback = try XCTUnwrap(model.playbackImageEffects.lutExposure)
        XCTAssertEqual(playback.transfer, model.playbackExposureSignalMapping.curve.monitorTransfer)
        let pulled = try XCTUnwrap(model.armedLUT(visibleTools: [.lut], playback: false))
        XCTAssertNotEqual(pulled.key, plainKey, "the stream and playback pictures re-pack the cube")

        model.assist.set(.lut, visible: false, context: .liveView)
        XCTAssertNil(model.liveImageEffects.lutExposure, "no LUT, nothing to pull")
    }

    /// S02-015: the pull happens before the cube, so a one-stop pull of an N-Log grey renders
    /// darker through the same look, and the compensated cube is the shared core's.
    func testMatchExposureDarkensTheGradedPictureBeforeTheCube() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let processor = LiveFrameProcessor(fileStore: CustomLUTStore(root: root))
        let grey = UIGraphicsImageRenderer(size: CGSize(width: 8, height: 8)).image { context in
            UIColor(white: 0.5, alpha: 1).setFill()
            context.fill(CGRect(x: 0, y: 0, width: 8, height: 8))
        }
        func luma(_ stops: Double?) throws -> Double {
            var effects = LiveImageEffects()
            effects.lut = .builtIn(.nLogRec709)
            effects.lutExposure = stops.flatMap { LUTInputExposure(stops: $0, transfer: .nlog) }
            let image = try XCTUnwrap(CIImage(image: processor.render(grey, effects: effects)))
            var rgba = [UInt8](repeating: 0, count: 4)
            CIContext(options: [.workingColorSpace: NSNull(), .outputColorSpace: NSNull()])
                .render(
                    image, toBitmap: &rgba, rowBytes: 4,
                    bounds: CGRect(x: 4, y: 4, width: 1, height: 1), format: .RGBA8,
                    colorSpace: nil)
            return Double(rgba[0]) + Double(rgba[1]) + Double(rgba[2])
        }
        let plain = try luma(nil)
        let pulled = try luma(-1)
        let pushed = try luma(1)
        XCTAssertLessThan(pulled, plain - 3)
        XCTAssertGreaterThan(pushed, plain + 3)
    }

    /// #470: a mid-grey midtone zebra stripes the recording curve's 18% grey on the live and
    /// playback pictures, and the operator's level waits for a switch back.
    func testMidGreyZebraStripesTheCurvesGrey() throws {
        let model = NativeAppModel(assist: relaunch())
        model.assist.set(.zebra, visible: true, context: .liveView)
        model.assist.set(.zebra, visible: true, context: .playback)
        model.assist.zebraMidtoneIRE = 70
        XCTAssertEqual(try XCTUnwrap(model.liveImageEffects.zebra).midtoneIRE, 70)

        model.assist.setZebraMidtoneTarget(.middleGray)
        func grey(_ mapping: ExposureSignalMapping) -> Double {
            MonitorZebraMidtoneTarget.middleGrayIRE(
                transfer: mapping.curve.monitorTransfer, clipByte: mapping.clipByte)
        }
        let live = try XCTUnwrap(model.liveImageEffects.zebra).midtoneIRE
        XCTAssertEqual(live, grey(model.exposureSignalMapping), accuracy: 1e-9)
        XCTAssertNotEqual(live, 70, accuracy: 0.5)
        XCTAssertEqual(
            try XCTUnwrap(model.playbackImageEffects.zebra).midtoneIRE,
            grey(model.playbackExposureSignalMapping), accuracy: 1e-9)

        let restored = relaunch()
        XCTAssertEqual(restored.zebraMidtoneTarget, .middleGray)
        XCTAssertEqual(restored.zebraMidtoneIRE, 70)
    }

    /// #470: false colour and zebra both repaint the picture, so turning one on turns the other
    /// off, live and in playback.
    func testFalseColourAndZebraTakeTurns() {
        let state = relaunch()
        state.set(.falseColor, visible: true, context: .liveView)
        state.set(.zebra, visible: true, context: .liveView)
        XCTAssertFalse(state.liveTools.contains(.falseColor))
        XCTAssertTrue(state.liveTools.contains(.zebra))
        state.set(.zebra, visible: true, context: .playback)
        state.set(.falseColor, visible: true, context: .playback)
        XCTAssertEqual(state.playbackTools.intersection([.falseColor, .zebra]), [.falseColor])
    }

    /// #469: Z builds its own scope menus, so each offers the plate opacity the four scopes share,
    /// and the histogram offers the calibration band switches the waveform has.
    func testZScopeMenusOfferTheSharedOpacityAndHistogramGuides() async throws {
        let model = NativeAppModel(assist: relaunch())
        let menus = NikonAssistMenuAdapter(model: model, compact: true)
        func labels(_ view: some View) async throws -> [String] {
            let scene = try XCTUnwrap(
                UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
            let host = UIHostingController(rootView: AnyView(view.environment(model)))
            let window = UIWindow(windowScene: scene)
            window.frame = CGRect(x: 0, y: 0, width: 420, height: 900)
            window.rootViewController = host
            window.isHidden = false
            defer {
                window.isHidden = true
                window.rootViewController = nil
            }
            for _ in 0..<50 {
                host.view.layoutIfNeeded()
                await Task.yield()
            }
            return HostedAccessibility.leaves(in: host.view).compactMap(\.accessibilityLabel)
        }
        let scopes: [(String, AnyView)] = [
            ("WAVE", AnyView(menus.waveform)), ("PARADE", AnyView(menus.parade)),
            ("VECTOR", AnyView(menus.vectorscope)), ("HISTO", AnyView(menus.histogram)),
        ]
        for (name, menu) in scopes {
            let shown = try await labels(menu)
            XCTAssertTrue(shown.contains { $0.hasPrefix("Opacity") }, "\(name): \(shown)")
        }
        let histogram = try await labels(menus.histogram)
        for guide in ["Safe clip", "Safe crush", "Middle gray"] {
            XCTAssertTrue(histogram.contains { $0.hasPrefix(guide) }, "\(guide): \(histogram)")
        }
    }

    /// ZT-01: a LUT left on in video never grades the display-referred stills feed, and the
    /// flip back to video brings it back without the operator touching it.
    func testPhotographyDropsTheLUTAndVideoRestoresIt() {
        let model = NativeAppModel(assist: .restore(storage: defaults))
        model.assist.set(.lut, visible: true, context: .liveView)
        XCTAssertFalse(model.isPhotographyMode)
        XCTAssertTrue(model.renderedLiveAssistTools.contains(.lut))
        XCTAssertNotNil(model.liveImageEffects.lut)
        model.applyDemoProperty(.liveViewSelector, data: Data([0]))
        XCTAssertTrue(model.isPhotographyMode)
        XCTAssertFalse(model.liveAssistPaletteTools.contains(.lut))
        XCTAssertFalse(model.renderedLiveAssistTools.contains(.lut))
        XCTAssertNil(model.liveImageEffects.lut)
        XCTAssertNil(model.liveImageEffects.splitComparison)
        XCTAssertTrue(model.assist.isVisible(.lut), "the saved switch stays on")
        model.applyDemoProperty(.liveViewSelector, data: Data([1]))
        XCTAssertFalse(model.isPhotographyMode)
        XCTAssertNotNil(model.liveImageEffects.lut)
    }

    /// The dragged LUT split divider reaches the live grade, so the picture splits where the
    /// line is drawn rather than at the middle.
    func testTheSplitDividerReachesTheLiveGrade() {
        let model = NativeAppModel(assist: .restore(storage: defaults))
        model.assist.set(.lut, visible: true, context: .liveView)
        model.assist.splitComparison = true
        XCTAssertEqual(model.liveImageEffects.splitBoundary, MonitorSplitComparison.centered)
        model.assist.splitBoundary = 0.3
        XCTAssertNotNil(model.liveImageEffects.splitComparison)
        XCTAssertEqual(model.liveImageEffects.splitBoundary, 0.3, accuracy: 1e-9)
    }

    /// #468: the tray's TURN chip holds the live picture over the body's orientation report and
    /// the Auto-Rotate Feed switch; Auto gives the picture back to the camera.
    func testTheTurnChipHoldsTheLiveFeedRotation() {
        let model = NativeAppModel(assist: .restore(storage: defaults))
        let stored = model.operatorSession.feedRotation
        defer { model.operatorSession.feedRotation = stored }
        XCTAssertTrue(model.operatorSession.offersFeedRotationSwitch)
        model.operatorSession.feedRotation = .auto
        model.liveFeedRotation = .portraitGripUp
        XCTAssertEqual(
            model.displayedFeedRotation,
            PTPLiveViewRotation.portraitGripUp.displayed(
                autoRotateEnabled: model.preferences.autoRotateFeedEnabled))
        model.operatorSession.feedRotation = .upsideDown
        XCTAssertEqual(model.displayedFeedRotation, .upsideDown, "FLIP for an inverted rig")
        model.operatorSession.feedRotation = .clockwise
        model.liveFeedRotation = .landscape
        XCTAssertEqual(model.displayedFeedRotation, .portraitGripDown)
        XCTAssertTrue(model.displayedFeedRotation.isVertical)
    }

    /// Nikon's own assist entries are typed declarations on the shared list (EV and PLAY for
    /// stills, two level styles, no ND), and its level style is the shared one.
    func testNikonDeclaresItsOwnAssistsOnTheSharedList() {
        let nikon = MonitorAssistCapabilities.nikon
        XCTAssertEqual(nikon.photographyOnly, [.instantReview, .evMeter])
        XCTAssertEqual(
            nikon.videoOnly, [.lut, .waveform, .parade, .vectorscope, .trafficLights, .audioMeters])
        XCTAssertEqual(nikon.levelStyles, [.horizon, .gauge])
        XCTAssertTrue(nikon.unavailable.contains(.ndMeter))
        XCTAssertTrue(AssistConfiguration.Level.Style.self == MonitorLevelStyle.self)
        let model = NativeAppModel(assist: .restore(storage: defaults))
        XCTAssertFalse(model.isPhotographyMode)
        XCTAssertFalse(model.liveAssistPaletteTools.contains(.evMeter))
        XCTAssertFalse(model.liveAssistPaletteTools.contains(.instantReview))
        XCTAssertTrue(model.liveAssistPaletteTools.contains(.level))
        model.applyDemoProperty(.liveViewSelector, data: Data([0]))
        XCTAssertTrue(model.liveAssistPaletteTools.contains(.evMeter))
        XCTAssertTrue(model.liveAssistPaletteTools.contains(.instantReview))
    }

    func testPlaybackOffersNoCameraFedTool() {
        let tools = NativeAppModel(assist: .restore(storage: defaults)).playbackAssistPaletteTools
        for tool in [MonitorAssistTool.level, .evMeter, .instantReview, .magnification] {
            XCTAssertFalse(tools.contains(tool), "\(tool) needs a camera")
        }
        XCTAssertTrue(tools.contains(.waveform))
    }

    // MARK: - Migration from the Nikon blobs

    func testMigrationReadsTheLegacySingleContextToolKey() throws {
        let state = try migrate(preferences: ["visibleAssistTools": ["PEAK", "WAVE"]])
        XCTAssertEqual(state.liveTools, [.peaking, .waveform])
        XCTAssertTrue(state.playbackTools.isEmpty)
        XCTAssertFalse(state.lutEnabled)
    }

    func testMigrationCopiesToolsPinsAndSplitOnce() throws {
        let state = try migrate(preferences: [
            "liveViewVisibleAssistTools": ["LUT", "ZEBRA", "EV"],
            "playbackVisibleAssistTools": ["HISTO", "EV"],
            "cleanViewPinnedTools": ["ZEBRA", "EV"],
            "splitComparisonEnabled": true,
            "splitComparisonOrientation": "Top / Bottom",
        ])
        XCTAssertEqual(state.liveTools, [.lut, .zebra, .evMeter])
        XCTAssertEqual(state.playbackTools, [.histogram])
        XCTAssertEqual(state.cleanViewPinnedTools, [.zebra])
        XCTAssertTrue(state.splitComparison)
        XCTAssertFalse(state.splitVertical)

        // The shared snapshot now exists, so a later launch never re-reads the Nikon blob.
        state.set(.zebra, visible: false, context: .liveView)
        XCTAssertEqual(relaunch().liveTools, [.lut, .evMeter])
        XCTAssertEqual(relaunch().cleanViewPinnedTools, [.zebra])
    }

    func testMigrationWithoutPinsKeepsTheStockSetAndSplitOff() throws {
        let state = try migrate(preferences: ["liveViewVisibleAssistTools": ["PEAK"]])
        XCTAssertEqual(state.cleanViewPinnedTools, NikonAssistState.cleanViewDefaultPinnedTools)
        XCTAssertFalse(state.splitComparison)
        XCTAssertTrue(state.splitVertical)
    }

    func testMigrationKeepsTheOperatorsOptions() throws {
        let state = try migrate(configuration: [
            "guides": ["family": "Film", "selectedRatios": ["2.39:1"], "maskEnabled": true],
            "grid": ["thirds": false, "phi": true, "diagonal": true],
            "falseColorScale": "Limits",
            "falseColorReferenceEnabled": false,
            "zebra": [
                "highlightEnabled": true, "midtoneEnabled": false, "highlightIRE": 100,
                "midtoneIRE": 60, "highlightColor": "Red", "midtoneColor": "White",
            ],
            "peakingColor": "Green", "peakingSensitivity": "High",
        ])
        XCTAssertEqual(state.selectedGuides, [.cinema])
        XCTAssertTrue(state.guideMask)
        XCTAssertEqual(state.gridOptions, [.phi, .diagonal])
        XCTAssertEqual(state.falseColorScale, .limits)
        XCTAssertFalse(state.falseColorReference)
        // A migrated operator keeps their zebra level; only fresh installs take the shared 99.
        XCTAssertEqual(state.zebraHighlightIRE, 100)
        XCTAssertFalse(state.zebraMidtone)
        XCTAssertEqual(state.zebraMidtoneIRE, 60)
        XCTAssertEqual(state.zebraHighlightColor, .red)
        XCTAssertEqual(state.zebraMidtoneColor, .white)
        XCTAssertEqual(state.peakingColor, .green)
        XCTAssertEqual(state.peakingSensitivity, .high)
    }

    func testMigrationReadsThePreZebraBlockHighlightLevel() throws {
        XCTAssertEqual(try migrate(configuration: ["zebraHighlightIRE": 95]).zebraHighlightIRE, 95)
    }

    func testMigrationTurnsNikonsShrunkAxisIntoTheSharedDirection() throws {
        // Nikon "Horizontal" shrank the width (pillarbox): the shared vertical direction.
        let pillarbox = try migrate(configuration: [
            "desqueeze": ["factor": 2.0, "orientation": "Horizontal"]
        ])
        XCTAssertEqual(pillarbox.desqueezeFactor, 2)
        XCTAssertFalse(pillarbox.desqueezeHorizontal)
        XCTAssertFalse(pillarbox.desqueezeCustom)
        XCTAssertEqual(
            pillarbox.desqueeze(visible: true), NikonDesqueeze(factor: 2, horizontal: false))
        XCTAssertEqual(pillarbox.desqueeze(visible: false), .off)
    }

    func testMigrationReadsTheOlderRatioAndLeavesAnUnchosenFactor() throws {
        let ratio = try migrate(configuration: [
            "desqueeze": ["ratio": "1.5x", "orientation": "Vertical"]
        ])
        XCTAssertEqual(ratio.desqueezeFactor, 1.5)
        XCTAssertTrue(ratio.desqueezeHorizontal)

        reinstall()
        let unchosen = try migrate(configuration: ["desqueeze": ["factor": 1.0]])
        XCTAssertEqual(unchosen.desqueezeFactor, 1.33)
    }

    func testMigrationSurvivesMalformedValues() throws {
        defaults.set(Data("not json".utf8), forKey: NikonAssistState.legacyPreferencesKey)
        defaults.set(
            try JSONSerialization.data(withJSONObject: [
                "zebra": ["highlightIRE": "high", "highlightColor": "Plaid"],
                "falseColorScale": 7,
                "desqueeze": ["factor": -2],
                "guides": ["selectedRatios": ["9:9"]],
                "scopes": ["crushClipCompensation": "x"],
            ]),
            forKey: NikonAssistState.legacyConfigurationKey)
        let state = relaunch()
        XCTAssertEqual(state.liveTools, [.lut], "an unreadable list is no saved choice")
        // Unreadable values fall back to Z's own defaults (ZAA-227, ZAA-228), as on Android.
        XCTAssertEqual(state.zebraHighlightIRE, 100)
        XCTAssertEqual(state.zebraHighlightColor, .white)
        XCTAssertEqual(state.falseColorScale, .sceneStops)
        XCTAssertEqual(state.desqueezeFactor, 1.33)
        XCTAssertEqual(state.crushClipCompensation, .quarter)
    }

    // MARK: - Crush / clip from every era of the Nikon blob

    func testMigrationClampsCompensationValuesFromTheOlderRange() throws {
        // The earlier range went to 2.0 stops (raw 15/20); they clamp to the 1.0-stop ceiling.
        XCTAssertEqual(try crushClip(["scopes": ["crushClipCompensation": 15]]), .one)
        reinstall()
        XCTAssertEqual(try crushClip(["scopes": ["crushClipCompensation": 20]]), .one)
        reinstall()
        XCTAssertEqual(try crushClip(["scopes": ["crushClipCompensation": 3]]), .zero)
    }

    func testMigrationReadsTheLegacyTrafficSensitivityPercent() throws {
        XCTAssertEqual(try crushClip(["scopes": ["histogramTrafficSensitivity": 15]]), .one)
    }

    func testMigrationHonorsACustomizedSplitEraHistogramValue() throws {
        XCTAssertEqual(
            try crushClip([
                "scopes": ["histogramNoiseFloorCompensation": 15],
                "trafficLights": ["scale": 1.2, "crushClipCompensation": 5],
            ]), .one)
    }

    func testMigrationFoldsInACustomizedTrafficLightsValue() throws {
        XCTAssertEqual(
            try crushClip([
                "scopes": ["histogramCrushClipCompensation": 0],
                "trafficLights": ["scale": 1.0, "crushClipCompensation": 7],
            ]), .threeQuarter)
    }

    func testMigrationReadsTheRenamedHistogramKey() throws {
        XCTAssertEqual(
            try crushClip([
                "scopes": ["histogramCrushClipCompensation": 5], "trafficLights": ["scale": 1.0],
            ]), .half)
    }

    func testMigrationLeavesUntouchedSplitEraZerosOnTheNikonDefault() throws {
        // Stored zeros were the old default, so "never touched" takes Nikon's default (a quarter
        // stop, as the baseline migrated a legacy zero; ZAA-228).
        XCTAssertEqual(
            try crushClip([
                "scopes": ["histogramCrushClipCompensation": 0],
                "trafficLights": ["scale": 1.0, "crushClipCompensation": 0],
            ]), .quarter)
    }

    func testMigrationKeepsAnExplicitSharedZero() throws {
        XCTAssertEqual(
            try crushClip([
                "scopes": ["crushClipCompensation": 0, "histogramCrushClipCompensation": 10]
            ]), .zero)
    }

    // MARK: - Scope panels on the shared stores

    /// Writes the Nikon scope blobs a pre-migration build left behind, then launches once.
    private func scopePanels(
        scopes: Any = [String: Any](), trafficLights: Any? = nil, positions: Any? = nil
    ) throws -> NikonScopePanels {
        var configuration: [String: Any] = ["scopes": scopes]
        configuration["trafficLights"] = trafficLights
        defaults.set(
            try JSONSerialization.data(withJSONObject: configuration),
            forKey: NikonScopePanels.legacyConfigurationKey)
        if let positions {
            defaults.set(
                try JSONSerialization.data(withJSONObject: positions),
                forKey: NikonScopePanels.legacyPositionsKey)
        }
        return NikonScopePanels(storage: defaults)
    }

    func testAFreshInstallTakesTheSharedScopeDefaults() {
        let panels = NikonScopePanels(storage: defaults)
        XCTAssertEqual(panels.waveform.options, .default)
        XCTAssertEqual(panels.parade.options, .default)
        XCTAssertEqual(panels.vectorscope.options, .default)
        XCTAssertEqual(panels.histogram.options, .default)
        XCTAssertEqual(panels.trafficLights.scale, 1)
        XCTAssertNil(panels.trafficLights.position)
    }

    func testScopeMigrationCopiesTheOperatorsSettingsOnce() throws {
        let panels = try scopePanels(scopes: [
            "waveformMode": "RGB", "waveformScale": 1.4,
            "waveformGuides": ["clip": true, "crush": false, "middle": true],
            "waveformBrightness": 150, "paradeMode": "YRGB",
            "paradeGuides": ["clip": true, "crush": true, "middle": false],
            "paradeBrightness": 80, "histogramScale": 0.7, "histogramTrafficLights": false,
            "vectorscopeZoom": "2x", "waveformParadeBrightnessCalibrationVersion": 2,
        ])
        XCTAssertEqual(panels.waveform.options.mode, .rgb)
        XCTAssertEqual(panels.waveform.options.scale, 1.4)
        XCTAssertTrue(panels.waveform.options.hasCustomScale)
        XCTAssertFalse(panels.waveform.options.guides.crush)
        XCTAssertTrue(panels.waveform.options.guides.clip)  // untouched flags stay on
        XCTAssertEqual(panels.waveform.options.brightness, 150)
        XCTAssertEqual(panels.parade.options.mode, .yrgb)
        XCTAssertFalse(panels.parade.options.guides.middle)
        XCTAssertEqual(panels.parade.options.brightness, 80)
        XCTAssertEqual(panels.vectorscope.options.zoom, .x2)
        XCTAssertEqual(panels.histogram.options.scale, 0.7)
        XCTAssertFalse(panels.histogram.options.trafficLights)

        // The shared stores now exist, so a later launch never re-reads the Nikon blob.
        panels.waveform.options.mode = .luma
        XCTAssertEqual(NikonScopePanels(storage: defaults).waveform.options.mode, .luma)
        XCTAssertEqual(NikonScopePanels(storage: defaults).parade.options.brightness, 80)
    }

    func testScopeMigrationRaisesPreCalibrationTraceBrightness() throws {
        let panels = try scopePanels(scopes: [
            "waveformBrightness": 25, "paradeBrightness": 50, "vectorscopeBrightness": 25,
        ])
        XCTAssertEqual(panels.waveform.options.brightness, 100)
        XCTAssertEqual(panels.parade.options.brightness, 200)
        XCTAssertEqual(panels.vectorscope.options.brightness, 25)
    }

    func testScopeMigrationClampsBrightnessToTheVisualMaximum() throws {
        let raised = try scopePanels(scopes: ["waveformBrightness": 51, "paradeBrightness": 200])
        XCTAssertEqual(raised.waveform.options.brightness, 200)
        XCTAssertEqual(raised.parade.options.brightness, 200)

        reinstall()
        let calibrated = try scopePanels(scopes: [
            "waveformBrightness": 999, "paradeBrightness": -5,
            "waveformParadeBrightnessCalibrationVersion": 2,
        ])
        XCTAssertEqual(calibrated.waveform.options.brightness, 200)
        XCTAssertEqual(calibrated.parade.options.brightness, 0)

        reinstall()
        let unset = try scopePanels(scopes: ["waveformMode": "RGB"])
        XCTAssertEqual(unset.waveform.options.brightness, MonitorWaveformOptions.defaultBrightness)
        XCTAssertEqual(unset.parade.options.brightness, MonitorParadeOptions.defaultBrightness)
    }

    func testScopeMigrationClampsScaleAndLeavesAnUnsavedOneAutomatic() throws {
        let panels = try scopePanels(scopes: ["waveformScale": 99, "paradeScale": -5])
        XCTAssertEqual(panels.waveform.options.scale, 1.6)
        XCTAssertEqual(panels.parade.options.scale, 0.6)
        XCTAssertEqual(panels.histogram.options.scale, MonitorHistogramOptions.defaultScale)
        XCTAssertFalse(panels.histogram.options.hasCustomScale)
    }

    func testScopeMigrationIgnoresRetiredScopeKeys() throws {
        // Skin tone and the Small/Medium/Large size presets predate the continuous scale.
        let panels = try scopePanels(scopes: [
            "waveformSkinTone": ["enabled": true, "color": "Rose"],
            "waveformSize": "Large", "paradeSize": "Small", "waveformMode": "RGB",
        ])
        XCTAssertEqual(panels.waveform.options.mode, .rgb)  // a still-valid key is honoured
        XCTAssertEqual(panels.waveform.options.guides, .default)
        XCTAssertEqual(panels.waveform.options.scale, MonitorWaveformOptions.defaultScale)
        XCTAssertEqual(panels.parade.options.scale, MonitorParadeOptions.defaultScale)
    }

    func testScopeMigrationPlacesSavedPanelsInTheLandscapeSlot() throws {
        let panels = try scopePanels(
            trafficLights: ["scale": 1.2],
            positions: [
                "wave": ["xFraction": 0.25, "yFraction": 0.3],
                "traffic-lights": ["xFraction": 0.08, "yFraction": 0.58],
                "audio": ["xFraction": 0.9, "yFraction": 0.9],
            ])
        XCTAssertEqual(
            panels.waveform.options.storedCenter,
            MonitorScopeStoredCenter(xFraction: 0.25, yFraction: 0.3))
        XCTAssertNil(panels.waveform.options.storedCenterPortrait)
        XCTAssertNil(panels.parade.options.storedCenter)
        XCTAssertEqual(
            panels.trafficLights.position,
            MonitorScopeStoredCenter(xFraction: 0.08, yFraction: 0.58))
        XCTAssertEqual(panels.trafficLights.scale, 1.2)
    }

    func testScopeMigrationSurvivesMalformedValues() throws {
        let panels = try scopePanels(
            scopes: [
                "waveformMode": "Sparkle", "waveformBrightness": "bright", "vectorscopeZoom": 3,
                "waveformGuides": "on", "histogramTrafficLights": "yes",
            ],
            trafficLights: ["scale": "big"], positions: ["wave": "left"])
        XCTAssertEqual(panels.waveform.options.mode, .rgb)
        XCTAssertEqual(panels.waveform.options.brightness, MonitorWaveformOptions.defaultBrightness)
        XCTAssertEqual(panels.waveform.options.guides, .default)
        XCTAssertNil(panels.waveform.options.storedCenter)
        XCTAssertEqual(panels.vectorscope.options.zoom, .x1)
        XCTAssertTrue(panels.histogram.options.trafficLights)
        XCTAssertEqual(panels.trafficLights.scale, 1)
    }

    func testAMovedPanelSavesToTheSlotForItsOrientation() {
        let panels = NikonScopePanels(storage: defaults)
        let portrait = CGRect(x: 0, y: 0, width: 400, height: 800)
        panels.slot(for: .waveform).store(center: CGPoint(x: 100, y: 200), in: portrait)
        panels.slot(for: .trafficLights).store(center: CGPoint(x: 200, y: 400), in: portrait)
        let stored = MonitorScopeStoredCenter(xFraction: 0.25, yFraction: 0.25)
        XCTAssertEqual(panels.waveform.options.storedCenterPortrait, stored)
        XCTAssertNil(panels.waveform.options.storedCenter)
        XCTAssertEqual(
            panels.trafficLights.positionPortrait,
            MonitorScopeStoredCenter(xFraction: 0.5, yFraction: 0.5))
        XCTAssertNil(panels.trafficLights.position)
        let relaunched = NikonScopePanels(storage: defaults)
        XCTAssertEqual(relaunched.waveform.options.storedCenterPortrait, stored)
        XCTAssertEqual(
            relaunched.trafficLights.positionPortrait,
            MonitorScopeStoredCenter(xFraction: 0.5, yFraction: 0.5))
    }
}
