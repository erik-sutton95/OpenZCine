package com.opencapture.openzcine
import com.opencapture.opencine.runtime.MonitorAssistEngine
import com.opencapture.opencine.runtime.MonitorAssistScopeConfiguration
import com.opencapture.opencine.runtime.MonitorAssistScopeSource
import com.opencapture.opencine.media.ScopeTapPolicy

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.TextureView
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.opencapture.opencine.appkit.MonitorAssistState
import com.opencapture.opencine.media.MonitorLUTCube
import com.opencapture.opencine.media.MonitorTransfer
import com.opencapture.opencine.media.ScopeAssistBundle
import com.opencapture.opencine.media.ScopeClipSnapshot
import com.opencapture.opencine.media.ScopeLevelAxis
import com.opencapture.opencine.media.ScopeSampler
import com.opencapture.opencine.media.ScopeSamples
import com.opencapture.opencine.nikon.LiveFrame
import com.opencapture.opencine.nikon.LiveFrameSource
import com.opencapture.opencine.runtime.ScopeSampleBus
import com.opencapture.openzcine.bridge.SwiftCore
import com.opencapture.monitorui.MonitorRect
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


private const val NANOS_PER_SECOND = 1_000_000_000.0

/** Widest reduction frame handed to the core sampler (1280→160, 1024→128). */
private const val REDUCTION_MAX_WIDTH = 160

/** Sampling step in pixels, the iOS live tap's `ScopeAssistSampling.pointStride`. */
private const val SAMPLE_STRIDE = 2

/** Code values per level axis and per histogram channel. */
private const val LEVEL_AXIS_BINS = 256

/** Built-in vectorscope look size, as the feed's baked built-in LUTs. */
private const val VECTOR_LUT_SIZE = 33

/** Android mirror of iOS's canonical scope-tool order. */
enum class ScopeKind(val token: String) {
    WAVEFORM("wave"),
    PARADE("parade"),
    HISTOGRAM("histo"),
    VECTORSCOPE("vector"),
    TRAFFIC_LIGHTS("lights"),
    ;

    /**
     * Whether this scope is offered in still photography: only the histogram, since the
     * cinema scopes are video only (`nikonAssistCapabilities.videoOnly`, shared with iOS),
     * so a photography scope band must not bill them.
     */
    val appliesToPhotography: Boolean
        get() = assistTool.appliesToPhotography

    companion object {
        /** Canonical presentation order, matching `MonitorAssistTool.scopeTools` on iOS. */
        val canonical: List<ScopeKind> = entries.toList()

        /** Parses a persisted or debug-intent token, accepting old friendly aliases safely. */
        fun fromToken(value: String?): ScopeKind? =
            when (value?.trim()?.lowercase()) {
                "wave" -> WAVEFORM
                "parade" -> PARADE
                "histo", "histogram" -> HISTOGRAM
                "vector", "vectorscope" -> VECTORSCOPE
                "lights", "traffic", "traffic-lights", "trafficlights", "tl" -> TRAFFIC_LIGHTS
                else -> null
            }

        /**
         * Decodes comma-separated scope tokens in activation order. Unknown and
         * duplicate values are ignored; all-invalid input remains `null` so it
         * preserves the old intent semantics of falling back to saved state.
         */
        fun parseTokens(value: String?): List<ScopeKind>? {
            if (value == null) return null
            val parsed = value.split(',').mapNotNull(::fromToken).distinct()
            return parsed.takeIf { it.isNotEmpty() }
        }

        /** Persists an active set in stable canonical order. */
        fun tokens(selected: Set<ScopeKind>): String =
            canonical.filter(selected::contains).joinToString(",") { it.token }
    }
}

/** Which Swift payloads the shared monitor sampler must retain for visible scopes. */
data class ScopeSamplingDemand(
    val traces: Boolean,
    val vector: Boolean,
    val pointTrace: Boolean,
    val histogram: Boolean,
    /** Whether any visible surface needs the Swift-owned RGB edge reading. */
    val trafficLights: Boolean,
)

/** Pure scope-demand planner: no panel can require a redundant sampling loop. */
fun scopeSamplingDemand(
    selected: Set<ScopeKind>,
    histogramTrafficLightsEnabled: Boolean = true,
): ScopeSamplingDemand {
    val pointTrace = ScopeKind.WAVEFORM in selected || ScopeKind.PARADE in selected
    val histogram = ScopeKind.HISTOGRAM in selected
    val trafficLights =
        ScopeKind.TRAFFIC_LIGHTS in selected || (histogram && histogramTrafficLightsEnabled)
    return ScopeSamplingDemand(
        traces = pointTrace || histogram || trafficLights,
        vector = ScopeKind.VECTORSCOPE in selected,
        pointTrace = pointTrace,
        histogram = histogram,
        trafficLights = trafficLights,
    )
}

/**
 * Host thermal reports enter the shared scope cadence without a separate app scheduler. Battery
 * saver sheds scopes as a serious device does (never loosening a hotter tier); the picture keeps
 * its rate either way.
 */
internal fun scopePeriodNanos(
    activeScopeCount: Int, thermalTier: AndroidThermalTier, powerSave: Boolean = false,
): Long = ScopeSampler.minIntervalNs(activeScopeCount, thermalTier.scopeMultiplier(powerSave))

private fun AndroidThermalTier.scopeMultiplier(powerSave: Boolean): Double =
    ScopeSampler.thermalMultiplier(when (this) {
        AndroidThermalTier.NOMINAL, AndroidThermalTier.FAIR -> 0
        AndroidThermalTier.SERIOUS -> 3
        AndroidThermalTier.CRITICAL -> 4
    }, powerSave)

/** Keeps a floating panel wholly inside the physical viewport's safe drawing bounds. */
fun clampScopeFrame(frame: MonitorRect, bounds: MonitorRect): MonitorRect {
    val width = min(frame.width, bounds.width)
    val height = min(frame.height, bounds.height)
    val maxX = bounds.x + (bounds.width - width)
    val maxY = bounds.y + (bounds.height - height)
    return MonitorRect(
        x = frame.x.coerceIn(bounds.x, maxX),
        y = frame.y.coerceIn(bounds.y, maxY),
        width = width,
        height = height,
    )
}

/**
 * The vectorscope's look: the camera curve's built-in log to Rec.709 transform, never the
 * monitoring LUT, so VECTOR measures the camera signal as every other scope does. A
 * display-referred curve (sRGB or HLG stills) has no look and plots its codes as they are
 * (iOS `NikonScopeLook.display`).
 */
internal data class ScopeVectorLutRequest(val look: FeedLut?) {
    /** Curve ordinals and look ordinals are separate wire domains, so the curve picks the look. */
    constructor(transfer: MonitorTransfer) : this(when (transfer) {
        MonitorTransfer.LOG3G10 -> FeedLut.LOG3G10_709
        MonitorTransfer.NLOG -> FeedLut.NLOG_709
        else -> null
    })
}

/** The vectorscope's camera transform look as a shared cube; null is identity. */
internal fun ScopeVectorLutRequest.cube(): MonitorLUTCube? = look?.let { look ->
    SwiftCore.takeIf { it.isAvailable }?.bakeLut(look.wireOrdinal, VECTOR_LUT_SIZE)
        ?.let { MonitorLUTCube(VECTOR_LUT_SIZE, it) }
}

/** This camera's level axis for the shared plots (Swift `ScopeFrameWire.levelAxis`). */
private fun nikonScopeLevelAxis(curveOrdinal: Int, clipNative: Float): ScopeLevelAxis? {
    if (!SwiftCore.isAvailable) return null
    val flat = SwiftCore.scopeLevelAxis(curveOrdinal, clipNative)
    if (flat.size != LEVEL_AXIS_BINS + 1) return null
    return ScopeLevelAxis(flat.copyOf(LEVEL_AXIS_BINS), flat[LEVEL_AXIS_BINS].toDouble())
}

/** Everything one sampler run needs; a change restarts the run. */
internal data class ScopeTickInputs(
    val selected: Set<ScopeKind>,
    val histogramTrafficLightsEnabled: Boolean,
    /** The operator's crush/clip compensation as the shared lamps' pixel fraction. */
    val trafficThreshold: Double,
    /** The camera curve as the shared transfer and its stated clip: the only Nikon facts. */
    val transfer: MonitorTransfer,
    val clipByte: Int,
    val vectorLut: ScopeVectorLutRequest,
    val periodNanos: Long,
) {
    constructor(selected: Set<ScopeKind>, assist: MonitorAssistState, mapping: ExposureAssistMapping,
        vectorLut: ScopeVectorLutRequest, periodNanos: Long) : this(selected, assist.histoTrafficLights,
        assist.crushClipCompensation.pixelFractionThreshold, mapping.transfer, mapping.clipByte, vectorLut, periodNanos)

    val ceiling: ScopeClipSnapshot get() = ScopeClipSnapshot(transfer, clipByte)

    /** The camera's raw tap, sampled on its own curve. */
    fun samples(frame: ReducedScopeFrame, includePoints: Boolean): ScopeSamples =
        ScopeSampler.sampleRaw(frame.rgba, frame.width, frame.height, frame.bytesPerRow, transfer,
            includePoints = includePoints, stride = SAMPLE_STRIDE, includeSampleCoordinates = true,
            requireCompleteRows = true)

    val policy: ScopeTapPolicy get() = ScopeTapPolicy(
        waveform = ScopeKind.WAVEFORM in selected, parade = ScopeKind.PARADE in selected,
        histogram = ScopeKind.HISTOGRAM in selected, vectorscope = ScopeKind.VECTORSCOPE in selected,
        trafficLights = ScopeKind.TRAFFIC_LIGHTS in selected, trafficThreshold = trafficThreshold,
        transfer = transfer)

    fun configuration(look: MonitorLUTCube?): MonitorAssistScopeConfiguration =
        MonitorAssistScopeConfiguration(transfer, ceiling, look)

    /** Playback keeps its existing item owner and uses the same shared assist derivation as live. */
    fun bundle(samples: ScopeSamples, look: MonitorLUTCube?, previous: ScopeAssistBundle): ScopeAssistBundle =
        MonitorAssistEngine.bundle(samples, configuration(look), policy, previous)

}

// ── Shared monitor coordinator ──

/**
 * Renders every selected scope from one monitor-owned sampler that publishes
 * the shared [ScopeAssistBundle] on a [ScopeSampleBus]. A panel is a pure view
 * of the bus, so enabling five tools never creates five JPEG decoders, frame
 * collectors, or timer loops.
 */
@Composable
internal fun rememberNikonLiveScopeBundles(
    selectedScopes: Set<ScopeKind>, assist: MonitorAssistState,
    cameraInput: ExposureAssistCameraInput, thermalTier: AndroidThermalTier, source: LiveFrameSource,
    powerSave: Boolean = false,
): Flow<ScopeAssistBundle>? {
    val displayed = ScopeKind.canonical.filter(selectedScopes::contains)
    // This guard also stops all collection when no displayed panel exists.
    if (displayed.isEmpty()) return null
    // A scope cannot honor camera-dependent display mapping without the Swift
    // facade, so fail closed rather than locally selecting a fallback curve.
    val mapping = remember(cameraInput) { resolveExposureAssistMapping(cameraInput) } ?: return null
    val vectorLut = ScopeVectorLutRequest(mapping.transfer)
    val bus = remember { ScopeSampleBus() }
    val inputs = ScopeTickInputs(ScopeKind.canonical.filter(displayed::contains).toSet(), assist, mapping,
        vectorLut, scopePeriodNanos(displayed.size, thermalTier, powerSave))
    LaunchedEffect(source, inputs) {
        withContext(Dispatchers.Default) {
            pumpLiveScopes(source.frames, inputs, bus, thermalTier.scopeMultiplier(powerSave))
        }
    }
    return remember(bus) { bus.publications.map { it.bundle } }
}

/** Native source calibration borrowed by the complete shared playback scope session. */
internal data class NikonPlaybackScopeConfiguration(
    private val inputs: ScopeTickInputs,
    private val look: MonitorLUTCube?,
) {
    val cadenceMilliseconds: Long get() = (inputs.periodNanos / 1_000_000L).coerceAtLeast(1L)
    val transfer: MonitorTransfer get() = inputs.transfer
    val clipByte: Int get() = inputs.clipByte
    /** Points are walked only for a selected trace or vectorscope, as the live sampler does. */
    fun samples(frame: ReducedScopeFrame): ScopeSamples = inputs.samples(frame,
        scopeSamplingDemand(inputs.selected, inputs.histogramTrafficLightsEnabled)
            .let { it.pointTrace || it.vector })
    fun bundle(samples: ScopeSamples, previous: ScopeAssistBundle): ScopeAssistBundle =
        inputs.bundle(samples, look, previous)
}

@Composable
internal fun rememberNikonPlaybackScopeConfiguration(
    selected: Set<ScopeKind>, assist: MonitorAssistState, cameraInput: ExposureAssistCameraInput,
    thermalTier: AndroidThermalTier, powerSave: Boolean = false,
): NikonPlaybackScopeConfiguration? {
    val mapping = remember(cameraInput) { resolveExposureAssistMapping(cameraInput) } ?: return null
    val vector = ScopeVectorLutRequest(mapping.transfer)
    val wantsVector = ScopeKind.VECTORSCOPE in selected
    val look = remember(vector, wantsVector) { if (wantsVector) vector.cube() else null }
    return NikonPlaybackScopeConfiguration(ScopeTickInputs(selected, assist, mapping, vector,
        scopePeriodNanos(selected.size, thermalTier, powerSave)), look)
}

/**
 * Absolute-schedule live sampler: never gates by source-frame cadence, so it
 * retains the iOS wall-clock anti-aliasing policy while sharing one decoder.
 */
private suspend fun pumpLiveScopes(
    frames: Flow<LiveFrame>, inputs: ScopeTickInputs, bus: ScopeSampleBus, thermalMultiplier: Double,
): Unit = coroutineScope {
    val latest = AtomicReference<LiveScopeInput?>(null)
    var generation = 0L
    val collector = launch {
        frames.collect { frame ->
            generation += 1
            frame.picture()?.let { latest.set(LiveScopeInput(generation, it)) }
        }
    }
    val tap = ScopeFrameTap()
    var lastGeneration = Long.MIN_VALUE
    val look = if (inputs.policy.includeVectorPoints) inputs.vectorLut.cube() else null
    try {
        MonitorAssistEngine().run(MonitorAssistScopeSource { includePoints ->
            val next = latest.get() ?: return@MonitorAssistScopeSource null
            if (next.generation == lastGeneration) return@MonitorAssistScopeSource null
            lastGeneration = next.generation
            tap.reduce(next.picture)?.let { inputs.samples(it, includePoints) }
        }, inputs.configuration(look), inputs.policy, bus, thermalMultiplier)
    } finally {
        collector.cancel()
        tap.close()
    }
}

private data class LiveScopeInput(val generation: Long, val picture: FramePixels)

/** One reduced frame ready for the core sampler. */
internal class ReducedScopeFrame(
    val rgba: ByteArray,
    val width: Int,
    val height: Int,
    val bytesPerRow: Int,
    val publication: Long = 0L,
)

/** Read a bounded grid from the current capture lease into the sampler's reusable RGBA buffer. */
internal fun FramePixels.Decoded.reduceForScopes(reusable: ByteArray): ReducedScopeFrame? = read { pixels ->
    val w = min(width, REDUCTION_MAX_WIDTH)
    val h = (height * w / width).coerceAtLeast(1)
    val rgba = reusable.takeIf { it.size == w * h * 4 } ?: ByteArray(w * h * 4)
    var dest = 0
    for (y in 0 until h) {
        val row = (y * height / h) * width
        for (x in 0 until w) {
            val argb = pixels[row + x * width / w]
            rgba[dest++] = (argb shr 16).toByte()
            rgba[dest++] = (argb shr 8).toByte()
            rgba[dest++] = argb.toByte()
            rgba[dest++] = -1
        }
    }
    ReducedScopeFrame(rgba, w, h, w * 4)
}

/**
 * JPEG → small RGBA reduction, allocation-free in steady state: the JPEG is
 * decoded straight at 1/2ⁿ scale (`inSampleSize` — the DCT-domain fast path,
 * far cheaper than full decode + rescale, and independent of the feed
 * renderer's bitmap ring, so a tick can never observe a torn frame) into one
 * reused mutable bitmap, then copied into a reused RGBA byte array.
 */
private class ScopeFrameTap {
    private val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    private val options = BitmapFactory.Options().apply { inMutable = true }
    private var bitmap: Bitmap? = null
    private var rgba = ByteArray(0)

    fun close() {
        bitmap?.recycle()
        bitmap = null
        rgba = ByteArray(0)
    }

    fun reduce(picture: FramePixels): ReducedScopeFrame? = when (picture) {
        is FramePixels.Decoded -> picture.reduceForScopes(rgba)?.also { rgba = it.rgba }
        is FramePixels.Jpeg -> reduceJpeg(picture.bytes)
    }

    private fun reduceJpeg(jpeg: ByteArray): ReducedScopeFrame? {
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, boundsOptions)
        if (boundsOptions.outWidth <= 0) return null
        var sample = 1
        while (boundsOptions.outWidth / sample > REDUCTION_MAX_WIDTH) sample *= 2
        options.inSampleSize = sample
        options.inBitmap = bitmap
        val decoded =
            try {
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
            } catch (_: IllegalArgumentException) {
                // Pooled bitmap incompatible (feed size changed) — decode fresh.
                options.inBitmap = null
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
            } ?: return null
        bitmap = decoded
        val byteCount = decoded.rowBytes * decoded.height
        if (rgba.size != byteCount) rgba = ByteArray(byteCount)
        decoded.copyPixelsToBuffer(ByteBuffer.wrap(rgba))
        return ReducedScopeFrame(rgba, decoded.width, decoded.height, decoded.rowBytes)
    }
}

/**
 * Media3 TextureView → small RGBA reduction for playback scopes.
 *
 * Capture happens on the main thread as required by TextureView, directly
 * into a reused 160px-wide bitmap. The bitmap copy is the SurfaceTexture's
 * decoded image; a RenderEffect attached to the view is composited later by
 * RenderNode and is therefore absent from this clean scope input.
 */
internal class PlaybackScopeFrameTap {
    private var bitmap: Bitmap? = null
    private var rgba = ByteArray(0)
    private var lastFrameKey = Long.MIN_VALUE

    /** Allows a restarted analysis pipeline to sample the current paused frame once. */
    fun reset() {
        lastFrameKey = Long.MIN_VALUE
    }

    suspend fun capture(textureView: TextureView, frameKey: () -> Long): ReducedScopeFrame? =
        withContext(Dispatchers.Main.immediate) {
            if (!textureView.isAvailable || textureView.width <= 0 || textureView.height <= 0) {
                return@withContext null
            }
            val key = frameKey()
            if (key == lastFrameKey) return@withContext null
            val targetWidth = min(REDUCTION_MAX_WIDTH, textureView.width)
            val targetHeight =
                max(
                    1,
                    (textureView.height.toLong() * targetWidth / textureView.width).toInt(),
                )
            val target =
                bitmap?.takeIf { it.width == targetWidth && it.height == targetHeight }
                    ?: Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
            val captured =
                try {
                    textureView.getBitmap(target)
                } catch (_: IllegalStateException) {
                    null
                } ?: return@withContext null
            bitmap = captured
            val byteCount = captured.rowBytes * captured.height
            if (rgba.size != byteCount) rgba = ByteArray(byteCount)
            captured.copyPixelsToBuffer(ByteBuffer.wrap(rgba))
            lastFrameKey = key
            ReducedScopeFrame(rgba.copyOf(), captured.width, captured.height, captured.rowBytes, key)
        }
}

/** A clean decoded-frame source owned by a playback video effect. */
internal interface PlaybackScopeFrameSource {
    /** Allows a restarted analysis pipeline to consume the current paused frame once. */
    fun reset()

    /** Returns the newest unconsumed reduced frame, or null when no decoded frame changed. */
    suspend fun capture(): ReducedScopeFrame?
}

/** Cadence accounting: achieved rate plus per-tick cost every 5 seconds. */
private class ScopeTickStats(private val log: (String) -> Unit) {
    private var ticks = 0L
    private var totalNanos = 0L
    private var maxNanos = 0L
    private var windowStart = 0L

    fun tickCompleted(costNanos: Long, nowNanos: Long) {
        if (windowStart == 0L) windowStart = nowNanos
        ticks++
        totalNanos += costNanos
        maxNanos = max(maxNanos, costNanos)
        val elapsed = nowNanos - windowStart
        if (elapsed < 5_000_000_000L) return
        log(
            "scope pacing: %.1f Hz | tick avg %.1f ms max %.1f ms"
                .format(ticks * 1e9 / elapsed, totalNanos / ticks / 1e6, maxNanos / 1e6),
        )
        ticks = 0
        totalNanos = 0
        maxNanos = 0
        windowStart = nowNanos
    }
}
