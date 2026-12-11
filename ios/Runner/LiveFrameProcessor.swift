import CoreImage
import OpenCineApple
import OpenCineMedia
import OpenZCineCore
import UIKit
import os

import class OpenCineCameraVocabulary.CustomLUTStore

/// Process-wide memo of generated/parsed LUT cubes, keyed by `LUTSelection.cacheKey` (or a
/// false-colour scale key). The log-look cubes run ~10⁵ `pow`/`exp` calls to build, so generating
/// each only once — and ideally off the main thread via `prewarmBuiltIns()` — keeps switching and
/// scrolling the LUT drum smooth.
enum LUTCubeCache {
    private struct State {
        var cache: [String: CubeLUT] = [:]
        var revisions: [String: UInt] = [:]
        /// Access order, least-recent first — drives the LRU eviction.
        var order: [String] = []

        mutating func markUsed(_ key: String) {
            if order.last == key { return }
            if let index = order.firstIndex(of: key) { order.remove(at: index) }
            order.append(key)
        }
    }

    /// Bounded so an operator auditioning many stored `.cube` files can't grow the memo without
    /// limit (a 33³ float cube is ~0.5 MB). Far above the built-in look count, so prewarmed cubes
    /// only ever evict under real pressure.
    private static let maxEntries = 24
    private static let state = OSAllocatedUnfairLock(initialState: State())

    /// Adds the current revision to a stable selection key so long-lived renderers cannot reuse a
    /// stale filter after a stored LUT is deleted and later re-imported under the same file name.
    static func versionedKey(forKey key: String) -> String {
        state.withLock { "\(key)#\($0.revisions[key, default: 0])" }
    }

    /// Invalidates a stored selection across the process. Existing renderer-local filters become
    /// unreachable because their revision suffix no longer matches.
    static func invalidate(forKey key: String) {
        state.withLock { state in
            let oldKey = "\(key)#\(state.revisions[key, default: 0])"
            state.cache.removeValue(forKey: oldKey)
            state.order.removeAll { $0 == oldKey }
            state.revisions[key, default: 0] &+= 1
        }
    }

    static func cube(forKey key: String, _ make: () -> CubeLUT?) -> CubeLUT? {
        let key = versionedKey(forKey: key)
        let cached = state.withLock { state -> CubeLUT? in
            guard let cube = state.cache[key] else { return nil }
            state.markUsed(key)
            return cube
        }
        if let cached { return cached }
        guard let cube = make() else { return nil }
        state.withLock { state in
            state.cache[key] = cube
            state.markUsed(key)
            while state.order.count > maxEntries {
                state.cache.removeValue(forKey: state.order.removeFirst())
            }
        }
        return cube
    }

    /// The cache key of a look with Match Exposure before it. It carries the base look's revision,
    /// so re-importing a stored cube also retires its compensated copies.
    static func key(for selection: LUTSelection, exposure: LUTInputExposure?) -> String {
        guard let exposure else { return selection.cacheKey }
        return versionedKey(forKey: selection.cacheKey) + exposure.cacheSuffix
    }

    /// A look's cube with Match Exposure before it, built once from the cached base cube.
    static func cube(
        for selection: LUTSelection, exposure: LUTInputExposure?, _ make: () -> CubeLUT?
    ) -> CubeLUT? {
        guard let exposure else { return cube(forKey: selection.cacheKey, make) }
        return cube(forKey: key(for: selection, exposure: exposure)) {
            cube(forKey: selection.cacheKey, make).map(exposure.apply)
        }
    }

    /// Builds every built-in look's cube into the cache. Safe to call off the main actor (the cube
    /// math is pure) so the first scroll onto a log look doesn't hitch.
    static func prewarmBuiltIns() {
        for look in MonitorLUT.allCases {
            _ = cube(forKey: LUTSelection.builtIn(look).cacheKey) { look.cube() }
        }
    }
}

/// Per-frame monitor settings for the analysis tools that modify the displayed image: the creative
/// LUT, plus false colour, focus peaking, and zebra. Derived from the active assist tools each
/// frame; `isIdentity` lets the renderer skip Core Image entirely when nothing is on.
struct LiveImageEffects: Equatable, Sendable {
    var lut: LUTSelection?
    /// Match Exposure (#448): the pull before `lut`. Nil at 0.0 and whenever there is no LUT.
    var lutExposure: LUTInputExposure?
    var falseColor: FalseColorSettings?
    var peaking: PeakingSettings?
    var zebra: ZebraSettings?
    /// Softens JPEG block steps before the look. Display path only — see `outputCIImage`.
    var blockSmoothing: BlockSmoothingSettings?
    /// Masks whatever block structure survives, after the look.
    var blockDither: BlockDitherSettings?
    /// When set, `lut` grades only its half of the frame (see ``SplitComparison``). Never affects
    /// `isIdentity`: with no LUT there is nothing to compare, so the split alone changes nothing.
    var splitComparison: SplitComparisonOrientation?
    /// Where the split's divider sits, 0 to 1 along the split axis (OpenCine's
    /// `MonitorSplitComparison`); centered unless the operator dragged it.
    var splitBoundary: Double = MonitorSplitComparison.centered

    var isIdentity: Bool {
        lut == nil && falseColor == nil && peaking == nil && zebra == nil
            && blockSmoothing == nil && blockDither == nil
    }
}

/// Match Exposure (S02-015): input-referred stops applied before the creative cube, in the
/// recording curve's linear light, so ETTR footage lands on the cube's mid-grey. The shared core
/// owns the range, the snap and the remap (`LUTExposureCompensation`); the camera EV is untouched.
struct LUTInputExposure: Equatable, Sendable {
    var stops: Double
    var transfer: MonitorTransfer

    /// The operator's pull for a look, or nil when it changes nothing.
    init?(stops: Double, transfer: MonitorTransfer) {
        let snapped = LUTExposureCompensation.snap(stops)
        guard snapped != 0 else { return nil }
        self.stops = snapped
        self.transfer = transfer
    }

    var cacheSuffix: String { "@ev\(stops):\(transfer.rawValue)" }

    func apply(_ cube: CubeLUT) -> CubeLUT {
        cube.compensatingExposure(stops: stops, transfer: transfer)
    }
}

/// Variance-gated smoothing of flat areas, to soften JPEG block steps.
///
/// Trial values are driven from the demo harness so they can be swept on hardware without a
/// rebuild — these are the only numbers in the feature and none of them have been calibrated
/// against a real camera frame yet.
struct BlockSmoothingSettings: Equatable, Sendable {
    /// Tap offset in pixels. 2 gives a 5 px span from 9 taps — enough to ramp an 8 px block step.
    var radius: Double = 2
    /// Neighbourhood mean-absolute-deviation, in levels out of 255, at which the filter fully
    /// disengages. Below this a region counts as flat; above it, detail is left alone.
    var gateLevels: Double = 5
    /// How far toward the local mean a fully-flat region is pulled, 0…1.
    var strength: Double = 0.8
}

/// Masking noise added after the look to break up residual block periodicity.
struct BlockDitherSettings: Equatable, Sendable {
    /// Peak-to-peak amplitude in levels out of 255. Wants to be comparable to the block step it is
    /// masking — a few levels, not a visible grain overlay.
    var levels: Double = 3
}

/// False colour replaces the creative look with flat exposure-zone colours, so it carries which
/// ramp and signal curve to read against.
struct FalseColorSettings: Equatable, Sendable {
    var scale: FalseColorScale = .stops
    var curve: ExposureToneCurve = .redLog3G10
    var clipNative: Double? = nil
    var read709: Bool = false

    init(scale: FalseColorScale, curve: ExposureToneCurve) {
        self.init(scale: scale, curve: curve, clipNative: nil)
    }

    init(
        scale: FalseColorScale, curve: ExposureToneCurve, clipNative: Double?, read709: Bool = false
    ) {
        self.scale = scale
        self.curve = curve
        self.clipNative = clipNative
        self.read709 = read709
    }

    var mapping: ExposureSignalMapping {
        ExposureSignalMapping(curve: curve, clipNative: clipNative ?? curve.defaultClipNative)
    }
}

struct PeakingSettings: Equatable, Sendable {
    var color: Peaking.Color = .red  // reads clearly over almost any scene
    /// The operator's 0 to 100% setting. The detector constants behind it live in shared core
    /// (`MonitorPeakingSensitivityScale`), which is also what the Android shells resolve.
    var sensitivityPercent: Int = MonitorPeakingSensitivityScale.defaultPercent
    /// Greys the picture under the marks while peaking is on (`MonitorPeakingOptions`).
    var monoBackground = false
    /// Multiplies the sensitivity's noise gate, in the gate's own (squared) domain.
    ///
    /// The RATIO the detector thresholds is near-invariant to the camera's encoding, but the gate is
    /// an absolute magnitude, so it is not — see `Peaking.displayReferredGradientScale`. This is how
    /// a step keeps meaning the same thing on the photography feed, which is display-referred, as it
    /// does on the log video feed the gates were calibrated against.
    var gateScale: Double = 1

    init(
        color: Peaking.Color = .red,
        sensitivityPercent: Int = MonitorPeakingSensitivityScale.defaultPercent,
        monoBackground: Bool = false, gateScale: Double = 1
    ) {
        self.color = color
        self.sensitivityPercent = MonitorPeakingSensitivityScale.clamp(sensitivityPercent)
        self.monoBackground = monoBackground
        self.gateScale = gateScale
    }

    /// One of the calibrated steps the parity fixtures are named after.
    init(color: Peaking.Color = .red, sensitivity: Peaking.Sensitivity, gateScale: Double = 1) {
        self.init(color: color, sensitivityPercent: sensitivity.percent, gateScale: gateScale)
    }

    var detectorSensitivity: MonitorPeakingSensitivity {
        MonitorPeakingSensitivity(
            ratioThreshold: MonitorPeakingSensitivityScale.ratioThreshold(
                percent: sensitivityPercent),
            noiseGate: MonitorPeakingSensitivityScale.noiseGate(percent: sensitivityPercent))
    }
}

struct ZebraSettings: Equatable, Sendable {
    var unit: AssistConfiguration.Zebra.Unit = .ire
    var highlightEnabled: Bool = true
    /// Clip point as *reference* IRE — converted to native luma through the signal `curve`.
    var highlightIRE: Double = 100
    var highlightColor: MonitorZebraPaint = .white
    var midtoneEnabled: Bool = true
    var midtoneIRE: Double = 55
    var midtoneColor: MonitorZebraPaint = .amber
    var curve: ExposureToneCurve = .redLog3G10
    var clipNative: Double? = nil

    var mapping: ExposureSignalMapping {
        ExposureSignalMapping(curve: curve, clipNative: clipNative ?? curve.defaultClipNative)
    }
}

extension NativeAppModel {
    /// Transfer curve false colour should measure, derived from the active camera signal.
    var falseColorToneCurve: ExposureToneCurve {
        exposureSignalMapping.curve
    }

    /// Shared 0–100 black-to-clip mapping used by every live exposure assist. In photography
    /// mode the live view is a display-referred preview, so the mapping follows the stills
    /// tone mode (sRGB, or HLG when the body reports it) — the movie codec's log curve would
    /// anchor mid grey and the clip line in the wrong places. Video follows the movie tone the
    /// body reports for the active codec (SDR on Rec.709, HLG on HLG, N-Log, R3D NE on
    /// Log3G10 with Nikon's base-circuit/metadata-ISO warning table).
    var exposureSignalMapping: ExposureSignalMapping {
        if isPhotographyMode {
            return .stills(toneMode: cameraPropertySnapshot.stillToneMode)
        }
        return videoExposureSignalMapping
    }

    /// The movie-signal mapping, independent of the active selector — playback of video clips
    /// keeps anchoring by the recording codec even while the body sits in photo mode.
    private var videoExposureSignalMapping: ExposureSignalMapping {
        ExposureSignalMapping.camera(
            codec: cameraState.codec,
            movieTone: activeMovieTone,
            iso: cameraPropertySnapshot.iso,
            baseISO: cameraPropertySnapshot.baseISO)
    }

    /// The mapping playback assists use. Clips do not yet persist a verified tone profile, so
    /// this follows the connected camera like every other assist; with no camera at all it
    /// takes the shared unreported-movie fallback (N-Log), the same one Android resolves.
    var playbackExposureSignalMapping: ExposureSignalMapping {
        guard isConnected || isDemoSession else {
            return ExposureSignalMapping(curve: ExposureToneCurve.unreportedMovieFallback)
        }
        return videoExposureSignalMapping
    }

    /// The image effects to bake into the live frame, derived from which assist tools are on. False
    /// colour, peaking, and zebra use their default parameters for now (the tools are on/off
    /// toggles); the LUT follows the operator's picked look.
    var playbackImageEffects: LiveImageEffects {
        imageEffects(
            for: assist.playbackTools, mapping: playbackExposureSignalMapping,
            photographyPreview: false)
    }

    /// `live` is the monitored picture, where a watched feed follows the Look setting; playback
    /// of this device's own media always uses this device's LUT.
    private func imageEffects(
        for visible: Set<MonitorAssistTool>, mapping: ExposureSignalMapping,
        photographyPreview: Bool, live: Bool = false
    ) -> LiveImageEffects {
        let lut =
            live
            ? liveLUTSelection(visibleTools: visible)
            : LUTResolution.active(visibleTools: visible, selected: effectiveLUTSelection)
        return LiveImageEffects(
            lut: lut,
            lutExposure: lut == nil ? nil : lutInputExposure(mapping: mapping),
            falseColor: visible.contains(.falseColor)
                ? FalseColorSettings(
                    scale: assist.falseColorScale.nikonScale,
                    curve: mapping.curve,
                    clipNative: mapping.clipNative,
                    read709: assist.falseColorRec709) : nil,
            peaking: visible.contains(.peaking)
                ? PeakingSettings(
                    color: assist.peakingColor,
                    sensitivityPercent: assist.peakingSensitivityPercent,
                    monoBackground: assist.peakingMonoBackground,
                    // The photography feed is a display-referred preview, so its gradients run
                    // larger than the log video feed the gates were calibrated on. Shared core
                    // owns the squaring, so both shells resolve the same number.
                    gateScale: photographyPreview
                        ? Peaking.gateScale(
                            gradientScale: Peaking.displayReferredGradientScale) : 1) : nil,
            zebra: visible.contains(.zebra)
                ? ZebraSettings(
                    unit: assistConfiguration.zebra.unit,
                    highlightEnabled: assist.zebraHighlight,
                    highlightIRE: assist.zebraHighlightIRE,
                    highlightColor: assist.zebraHighlightColor,
                    midtoneEnabled: assist.zebraMidtone,
                    // A mid-grey target stripes this curve's 18% grey, not the level (#470).
                    midtoneIRE: assist.zebraMidtoneTarget.monitorIRE(
                        level: assist.zebraMidtoneIRE,
                        middleGrayIRE: MonitorZebraMidtoneTarget.middleGrayIRE(
                            transfer: mapping.curve.monitorTransfer, clipByte: mapping.clipByte)),
                    midtoneColor: assist.zebraMidtoneColor,
                    curve: mapping.curve,
                    clipNative: mapping.clipNative) : nil,
            blockSmoothing: DemoHarness.blockSmoothStrength.map { strength in
                BlockSmoothingSettings(
                    gateLevels: DemoHarness.blockSmoothGateLevels ?? 5,
                    strength: strength)
            },
            blockDither: DemoHarness.blockDitherLevels.map { BlockDitherSettings(levels: $0) },
            splitComparison: LUTResolution.splitComparison(
                visibleTools: visible, enabled: assist.splitComparison,
                vertical: assist.splitVertical, muted: splitComparisonMuted),
            splitBoundary: assist.splitBoundary)
    }

    var liveImageEffects: LiveImageEffects {
        // The photo-filtered set: a creative LUT (or any cinema-only effect) left on in video
        // must not ride into the photo feed — it cannot even be turned off from the photo
        // toolbar. It comes back untouched on the flip to video.
        imageEffects(
            for: renderedLiveAssistTools, mapping: exposureSignalMapping,
            photographyPreview: isPhotographyMode, live: true)
    }

    /// Audition the selected tool without changing the live assist switches or its calibration.
    func inspectorImageEffects(tool: MonitorAssistTool) -> LiveImageEffects {
        var visible: Set<MonitorAssistTool> = []
        if renderedLiveAssistTools.contains(.lut) || tool == .lut { visible.insert(.lut) }
        if [.falseColor, .peaking, .zebra].contains(tool) { visible.insert(tool) }
        return imageEffects(
            for: visible, mapping: exposureSignalMapping, photographyPreview: isPhotographyMode,
            live: true)
    }

    /// Inspector demand uses the existing tap without enabling an assist on the monitor.
    var scopeSamplingLiveAssistTools: Set<MonitorAssistTool> {
        var visible = renderedLiveAssistTools
        if let selection = assist.configureTool,
            let tool = MonitorAssistTool(rawValue: selection.rawValue),
            [.waveform, .parade, .histogram, .vectorscope, .trafficLights].contains(tool),
            nativeInspectorMeaning(tool: tool) != nil
        {
            visible.insert(tool)
        }
        return visible
    }

    /// Whether any scope tool is on, so the frame loop only pays for sampling when a scope is shown.
    var scopesActive: Bool {
        let visible = scopeSamplingLiveAssistTools
        return visible.contains(.waveform) || visible.contains(.parade)
            || visible.contains(.histogram) || visible.contains(.vectorscope)
            || visible.contains(.trafficLights)
    }

    /// Whether the horizon level overlay is visible — gates per-frame virtual-horizon updates.
    var levelAssistActive: Bool {
        renderedLiveAssistTools.contains(.level)
    }

    /// The shared assist engine's policy for the scopes shown now (and an open scope inspector),
    /// on the operator's crush/clip compensation. The picture effects stay on the Nikon image
    /// graph, and every scope reads the camera signal, never the monitoring LUT. `full` samples
    /// every scope regardless of the tools on (demo seeds).
    func liveScopePolicy(full: Bool = false) -> MonitorAssistPolicy {
        let visible = scopeSamplingLiveAssistTools
        var policy = MonitorAssistPolicy()
        policy.histogram = full || visible.contains(.histogram)
        policy.waveform = full || visible.contains(.waveform)
        policy.parade = full || visible.contains(.parade)
        policy.vectorscope = full || visible.contains(.vectorscope)
        policy.trafficLights = full || visible.contains(.trafficLights)
        policy.trafficThreshold = assist.crushClipCompensation.pixelFractionThreshold
        return policy
    }

    /// One packed copy of an armed cube a GPU picture renderer can consume, for the shared
    /// playback picture.
    static func packedForRenderer(_ armed: (key: String, cube: CubeLUT)) -> (size: Int, rgba: Data)
    {
        let packed = armedRendererLUTMemo.withLock { memo -> PackedLUT in
            if let memo, memo.key == armed.key { return memo }
            let cube = armed.cube.preparedForRenderer()
            let rgba = cube.rgbaComponents.withUnsafeBytes { Data($0) }
            let next: PackedLUT = (armed.key, cube.size, rgba)
            memo = next
            return next
        }
        return (packed.size, packed.rgba)
    }

    /// Match Exposure (#448) for a look read on `mapping`'s curve: the operator's pull, or nil.
    func lutInputExposure(mapping: ExposureSignalMapping) -> LUTInputExposure? {
        LUTInputExposure(stops: assist.lutExposureStops, transfer: mapping.curve.monitorTransfer)
    }

    /// The operator's LUT when the LUT tool is on, with Match Exposure before it, keyed by its
    /// stored revision and the pull. `playback` reads the playback signal's curve.
    func armedLUT(visibleTools: Set<MonitorAssistTool>, playback: Bool) -> (
        key: String, cube: CubeLUT
    )? {
        armedLUT(
            selection: LUTResolution.active(
                visibleTools: visibleTools, selected: effectiveLUTSelection),
            exposure: lutInputExposure(
                mapping: playback ? playbackExposureSignalMapping : exposureSignalMapping))
    }

    /// `selection`'s cube with `exposure` (Match Exposure) before it, keyed by its stored
    /// revision and the pull; nil `exposure` is the look itself.
    func armedLUT(selection: LUTSelection?, exposure: LUTInputExposure?) -> (
        key: String, cube: CubeLUT
    )? {
        guard let selection,
            let cube = LUTCubeCache.cube(
                for: selection, exposure: exposure,
                {
                    switch selection {
                    case .builtIn(let look): return look.cube()
                    case .stored(let category, let fileName):
                        return self.lutFileStore.cube(category: category, fileName: fileName)
                    case .sharedByHost(_, let generation):
                        return HostSharedLUTStore.shared.cube(generation: generation)
                    }
                })
        else { return nil }
        return (
            LUTCubeCache.versionedKey(
                forKey: LUTCubeCache.key(for: selection, exposure: exposure)), cube
        )
    }

    func clearScopeAssist() {
        publishLiveScopeBundle(.empty)
    }

    /// Demo / mock-feed path: the still runs the live scope tap once (no live JPEG loop) and
    /// this waits for its bundle. `full` samples every scope regardless of the tools on, for
    /// screenshot seeds.
    func refreshScopes(from image: UIImage, full: Bool = false) async {
        openStillScopeSource()
        let before = scopeAssist.revision
        // ponytail: bounded polling; the engine may drop a still that lands inside its cadence,
        // so a missed one is offered again. Demo and tests only.
        for _ in 0..<8 where scopeAssist.revision == before {
            sampleScopesIfDue(clean: image, full: full) { true }
            for _ in 0..<15 where scopeAssist.revision == before {
                try? await Task.sleep(for: .milliseconds(10))
            }
        }
    }
}

/// The Nikon source facts the shared assist engine reads (A1-05). The transfer and the clip
/// travel with each frame; this supplies the display cube VECTOR maps log through, whatever
/// monitoring LUT the operator arms.
extension MonitorAssistConfiguration {
    static let nikonMonitor = MonitorAssistConfiguration(
        defaultScopeLook: { NikonScopeLook.display(for: $0) }, logSubsystem: "OpenZCine")
}

enum NikonScopeLook {
    /// The built-in log to Rec.709 look for a camera log curve; display-referred stills need
    /// none.
    static func display(for transfer: MonitorTransfer) -> CubeLUT? {
        let look: MonitorLUT
        switch transfer {
        case .log3G10: look = .log3G10Rec709
        case .nlog: look = .nLogRec709
        default: return nil
        }
        return LUTCubeCache.cube(forKey: LUTSelection.builtIn(look).cacheKey) { look.cube() }
    }
}

/// One packed copy of the armed LUT for the playback picture, which is rebuilt per frame.
private typealias PackedLUT = (key: String, size: Int, rgba: Data)
private let armedRendererLUTMemo = OSAllocatedUnfairLock<PackedLUT?>(initialState: nil)

/// Source cube and calibration facts; shared native runtime owns the complete image graph and memo.
final class LiveFrameProcessor {
    private let fileStore: CustomLUTStore
    private let native = MonitorUIImageGraphProcessor<LiveImageEffects>(
        beginReadback: { LiveViewSignposts.beginCreateCGImageReadback() },
        endReadback: { LiveViewSignposts.endCreateCGImageReadback() })

    init(fileStore: CustomLUTStore) { self.fileStore = fileStore }

    func render(_ image: UIImage, effects: LiveImageEffects) -> UIImage {
        native.render(image, settings: effects, identity: effects.isIdentity) {
            graph(for: effects)
        }
    }

    func evictRenderCache() { native.evictRenderCache() }

    func outputCIImage(for image: UIImage, effects: LiveImageEffects) -> CIImage? {
        guard !effects.isIdentity else { return nil }
        return native.outputCIImage(for: image, graph: graph(for: effects))
    }

    /// A missing stored cube is unavailable in the inspector, rather than an ungraded audition.
    func outputInspectorCIImage(for image: UIImage, effects: LiveImageEffects) -> CIImage? {
        if let selection = effects.lut,
            LUTCubeCache.cube(forKey: selection.cacheKey, { self.cube(for: selection) }) == nil
        {
            return nil
        }
        return outputCIImage(for: image, effects: effects)
    }

    private func graph(for effects: LiveImageEffects) -> MonitorUIImageGraph {
        var graph = MonitorUIImageGraph()
        graph.splitBoundary = effects.splitBoundary
        let split = effects.splitComparison.map { $0 == .vertical }
        let grade = effects.lut.map { lut in
            let exposure = effects.lutExposure
            return request(key: LUTCubeCache.key(for: lut, exposure: exposure)) {
                guard let exposure else { return self.cube(for: lut) }
                return LUTCubeCache.cube(forKey: lut.cacheKey) { self.cube(for: lut) }
                    .map(exposure.apply)
            }
        }
        if let falseColor = effects.falseColor, falseColor.scale == .limits {
            let mappingKey =
                "\(falseColor.curve.rawValue):\(falseColor.mapping.clipNative):\(falseColor.read709)"
            graph.look = .limits(
                grade: grade, splitVertical: split,
                paint: request(key: "limitsPaint:\(mappingKey)") {
                    FalseColorMap.limitsPaintCube(
                        mapping: falseColor.mapping, read709: falseColor.read709)
                },
                weight: request(key: "limitsWeight:\(mappingKey)") {
                    FalseColorMap.limitsWeightCube(
                        mapping: falseColor.mapping, read709: falseColor.read709)
                })
        } else if let falseColor = effects.falseColor {
            graph.look = .replacement(
                request(
                    key:
                        "false:\(falseColor.scale.rawValue):\(falseColor.curve.rawValue):\(falseColor.mapping.clipNative):\(falseColor.read709)"
                ) {
                    FalseColorMap.cube(
                        scale: falseColor.scale, mapping: falseColor.mapping,
                        read709: falseColor.read709)
                })
        } else if let grade {
            graph.look = .grade(grade, splitVertical: split)
        }
        graph.smoothing = effects.blockSmoothing.map {
            MonitorBlockSmoothing(
                radius: $0.radius, gateLevels: $0.gateLevels, strength: $0.strength)
        }
        graph.dither = effects.blockDither.map { MonitorBlockDither(levels: $0.levels) }
        graph.peaking = effects.peaking.map {
            _ = ImageEffectsCompositor.fusedPeakingAvailable
            return MonitorPeakingOverlay(
                color: MonitorRGB($0.color.rgb),
                sensitivity: $0.detectorSensitivity, gateScale: $0.gateScale,
                fusedWindowPolicy: .admittedKernel, monoBackground: $0.monoBackground)
        }
        graph.zebra = effects.zebra.map { ImageEffectsCompositor.resolvedZebra(settings: $0) }
        return graph
    }

    private func request(key: String, makeCube: @escaping () -> CubeLUT?)
        -> MonitorNativeCubeRequest
    {
        MonitorNativeCubeRequest(key: LUTCubeCache.versionedKey(forKey: key)) {
            guard let cube = LUTCubeCache.cube(forKey: key, makeCube)?.preparedForRenderer() else {
                return nil
            }
            return (cube.size, cube.rgbaComponents.withUnsafeBytes { Data($0) })
        }
    }

    private func cube(for selection: LUTSelection) -> CubeLUT? {
        switch selection {
        case .builtIn(let look): return look.cube()
        case .stored(let category, let fileName):
            return fileStore.cube(category: category, fileName: fileName)
        case .sharedByHost(_, let generation):
            return HostSharedLUTStore.shared.cube(generation: generation)
        }
    }
}
