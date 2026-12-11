package com.opencapture.openzcine

import com.opencapture.monitorui.MonitorZebraUnit
import com.opencapture.opencine.media.ScopeDisplayScale
import com.opencapture.opencine.media.MonitorTransfer
import com.opencapture.openzcine.bridge.SwiftCore
import kotlin.math.roundToInt

/** Label the applied native read: the facade supplies built-in looks for the two log curves. */
internal fun FeedFalseColorReference.curveLabel(read709: Boolean): String = when (curveOrdinal) {
    ExposureCurveOrdinals.SRGB -> "sRGB"
    ExposureCurveOrdinals.HLG -> "HLG"
    ExposureCurveOrdinals.REC709 -> "709"
    ExposureCurveOrdinals.NIKON_NLOG -> if (read709) "709" else "N-Log"
    ExposureCurveOrdinals.RED_LOG3G10 -> if (read709) "709" else "L3G10"
    else -> error("Invalid validated false-color reference curve $curveOrdinal")
}

/**
 * Camera-aware signal mapping resolved by the shared Swift exposure core.
 * Kotlin carries this opaque record between the renderer, clean scope sampler,
 * and settings editor; it does not infer a curve, black point, or clip point.
 */
data class ExposureAssistMapping(
    val curveOrdinal: Int,
    val blackNative: Float,
    val middleGrayNative: Float,
    val clipNative: Float,
) {
    /** The shared monitor transfer naming this curve, which every shared assist reads (Swift `monitorTransfer`). */
    val transfer: MonitorTransfer
        get() = exposureCurveTransfer(curveOrdinal)

    /** The camera's clip on the shared 0...255 tap axis: the ceiling the shared assists take. */
    val clipByte: Int get() = clipNative.roundToInt().coerceIn(1, 255)

    companion object {
        private const val FIELD_COUNT = 4

        /** Validates the versionless fixed-size payload returned by Swift. */
        fun parse(values: FloatArray): ExposureAssistMapping {
            require(values.size == FIELD_COUNT) { "exposure mapping length ${values.size}" }
            require(values.all(Float::isFinite)) { "non-finite exposure mapping" }
            val curve = values[0].toInt()
            require(values[0] == curve.toFloat() && curve in ExposureCurveOrdinals.range) {
                "invalid exposure curve ${values[0]}"
            }
            require(values[1] in 0f..255f) { "invalid exposure black ${values[1]}" }
            require(values[3] in values[1]..255f) { "invalid exposure clip ${values[3]}" }
            require(values[2] in values[1]..values[3]) {
                "invalid exposure middle gray ${values[2]}"
            }
            return ExposureAssistMapping(curve, values[1], values[2], values[3])
        }
    }
}

/**
 * Stable Swift shader record for peaking and the two independently configured
 * zebra zones. The fields deliberately contain only renderer-ready values;
 * all exposure/colour policy was resolved before this reaches Kotlin.
 */
data class FeedEffectsRenderConfiguration(
    val curveOrdinal: Int,
    val clipNative: Float,
    val deLogCurve: FloatArray,
    val peakingRatioThreshold: Float,
    val peakingNoiseGate: Float,
    val peakingColor: FloatArray,
    val highlightEnabled: Boolean,
    val highlightCode: Float,
    val highlightColor: FloatArray,
    val midtoneEnabled: Boolean,
    val midtoneCode: Float,
    val midtoneColor: FloatArray,
) {
    companion object {
        /** Mirrors `FeedEffectsWire.renderConfigurationFieldCount`. */
        const val FIELD_COUNT = 22

        /** Decodes one strict Swift record and refuses malformed uniform data. */
        fun parse(values: FloatArray): FeedEffectsRenderConfiguration {
            require(values.size == FIELD_COUNT) { "feed effects configuration length ${values.size}" }
            require(values.all(Float::isFinite)) { "non-finite feed effects configuration" }
            val curveOrdinal = values[0].toInt()
            require(values[0] == curveOrdinal.toFloat() && curveOrdinal in ExposureCurveOrdinals.range) {
                "invalid feed effects curve ${values[0]}"
            }
            require(values[1] in 0f..255f) { "invalid feed effects clip ${values[1]}" }
            val deLogCurve = values.copyOfRange(2, 7)
            require(
                deLogCurve.all { it in 0f..1f } &&
                    deLogCurve.indices.drop(1).all { index ->
                        deLogCurve[index] >= deLogCurve[index - 1]
                    } &&
                    deLogCurve.first() < deLogCurve.last(),
            ) {
                "invalid de-log curve"
            }
            // Ratio threshold lives strictly between "fully defocused" (1) and the ceiling a
            // perfectly sharp edge saturates at (`Peaking.ratioCeiling`, 4). The noise gate is a
            // SQUARED code-value slope — see `Peaking.Sensitivity.noiseGate` — and arrives already
            // scaled for the feed's encoding, so the shaders hold no mode policy of their own.
            require(values[7] > 1f && values[7] < 4f && values[8] > 0f && values[8] <= 1f) {
                "invalid peaking controls"
            }
            requireFlag(values[12], "highlight enabled")
            requireFlag(values[17], "midtone enabled")
            requireCode(values[13], "highlight")
            requireCode(values[18], "midtone")
            requireRgb(values, 9, "peaking")
            requireRgb(values, 14, "highlight")
            requireRgb(values, 19, "midtone")
            return FeedEffectsRenderConfiguration(
                curveOrdinal = curveOrdinal,
                clipNative = values[1],
                deLogCurve = deLogCurve,
                peakingRatioThreshold = values[7],
                peakingNoiseGate = values[8],
                peakingColor = values.copyOfRange(9, 12),
                highlightEnabled = values[12] == 1f,
                highlightCode = values[13],
                highlightColor = values.copyOfRange(14, 17),
                midtoneEnabled = values[17] == 1f,
                midtoneCode = values[18],
                midtoneColor = values.copyOfRange(19, FIELD_COUNT),
            )
        }

        private fun requireFlag(value: Float, name: String) {
            require(value == 0f || value == 1f) { "invalid $name $value" }
        }

        private fun requireCode(value: Float, name: String) {
            require(value in 0f..1f) { "invalid $name code $value" }
        }

        private fun requireRgb(values: FloatArray, start: Int, name: String) {
            require(values.sliceArray(start until start + 3).all { it in 0f..1f }) {
                "invalid $name colour"
            }
        }
    }
}

/** One core-derived colored interval in the optional false-colour key. */
data class FeedFalseColorReferenceSegment(
    val lowerFraction: Float,
    val upperFraction: Float,
    val color: FloatArray,
)

/** Camera-aware palette geometry used only for the optional false-colour key. */
data class FeedFalseColorReference(
    val curveOrdinal: Int,
    val segments: List<FeedFalseColorReferenceSegment>,
    val stopMarkerFractions: FloatArray,
    val stopMarkerLabels: List<String> = listOf("Min", "−2", "−1", "18%", "+1", "+2", "Clip").take(stopMarkerFractions.size),
) {
    companion object {
        private const val VERSION = 1
        private const val HEADER_COUNT = 4
        private const val SEGMENT_STRIDE = 5

        /** Decodes the strict renderer-ready geometry returned by Swift. */
        fun parse(
            values: FloatArray,
            scale: FeedFalseColorScale,
            expectedCurveOrdinal: Int,
        ): FeedFalseColorReference {
            require(values.size >= HEADER_COUNT && values.all(Float::isFinite)) {
                "invalid false-color reference"
            }
            val version = values[0].toInt()
            val curve = values[1].toInt()
            val segmentCount = values[2].toInt()
            val markerCount = values[3].toInt()
            require(values[0] == version.toFloat() && version in VERSION..2) { "invalid false-color version" }
            require(values[1] == curve.toFloat() && curve in ExposureCurveOrdinals.range) {
                "invalid false-color curve"
            }
            require(curve == expectedCurveOrdinal) { "mismatched false-color curve" }
            // CineStop trims zones at the calibrated clip. Display-referred stills can omit
            // its highlights zone, so accept the bounded canonical shape rather than inventing
            // a clipping policy in Kotlin. Video, IRE and Limits have fixed canonical counts.
            val validSegmentCount =
                when (scale) {
                    FeedFalseColorScale.STOPS -> segmentCount in 3..9
                    FeedFalseColorScale.VIDEO -> segmentCount == 9
                    FeedFalseColorScale.IRE -> segmentCount == 6
                    FeedFalseColorScale.LIMITS -> segmentCount == 4
                }
            val expectedMarkerCount = if (scale == FeedFalseColorScale.STOPS) 7 else 0
            require(values[2] == segmentCount.toFloat() && validSegmentCount) {
                "invalid false-color segment count"
            }
            val validMarkers = if (version == VERSION) markerCount == expectedMarkerCount
                else if (scale == FeedFalseColorScale.STOPS) markerCount in 1..32 else markerCount == 0
            require(values[3] == markerCount.toFloat() && validMarkers) {
                "invalid false-color marker count"
            }
            val markerStride = if (version == VERSION) 1 else 3
            require(values.size == HEADER_COUNT + segmentCount * SEGMENT_STRIDE + markerCount * markerStride) {
                "invalid false-color reference length ${values.size}"
            }
            var previousUpper = 0f
            val segments =
                (0 until segmentCount).map { index ->
                    val start = HEADER_COUNT + index * SEGMENT_STRIDE
                    val lower = values[start]
                    val upper = values[start + 1]
                    require(lower in 0f..1f && upper in lower..1f) {
                        "invalid false-color segment geometry"
                    }
                    require(index == 0 || lower >= previousUpper) {
                        "non-monotonic false-color segments"
                    }
                    previousUpper = upper
                    val color = values.copyOfRange(start + 2, start + SEGMENT_STRIDE)
                    require(color.all { it in 0f..1f }) { "invalid false-color reference colour" }
                    FeedFalseColorReferenceSegment(lower, upper, color)
                }
            val markerStart = HEADER_COUNT + segmentCount * SEGMENT_STRIDE
            val labels = mutableListOf<String>()
            val markers = FloatArray(markerCount) { index ->
                if (version == VERSION) values[markerStart + index] else {
                    val start = markerStart + index * 3
                    val kind = values[start]
                    val stop = values[start + 1]
                    require(kind == if (index == markerCount - 1) 1f else 0f) { "invalid source marker kind" }
                    require(stop in -128f..128f) { "invalid source marker stop" }
                    if (kind == 0f) {
                        require(stop == stop.toInt().toFloat() && stop.toInt() == -6 + index * 2) {
                            "invalid source marker cadence"
                        }
                    }
                    labels += if (kind == 1f) "clip" else if (stop == 0f) "18%"
                        else if (stop < 0) "−${(-stop).toInt()}" else "+${stop.toInt()}"
                    values[start + 2]
                }
            }
            require(markers.all { it in 0f..1f }) { "invalid false-color marker geometry" }
            require(markers.asList().zipWithNext().all { (lower, upper) -> lower <= upper }) {
                "non-monotonic false-color markers"
            }
            return if (version == VERSION) FeedFalseColorReference(curve, segments, markers)
                else FeedFalseColorReference(curve, segments, markers, labels)
        }
    }
}

/** Calls the Swift core exactly once for the current camera metadata. */
fun resolveExposureAssistMapping(input: ExposureAssistCameraInput): ExposureAssistMapping? {
    if (!SwiftCore.isAvailable) return null
    return runCatching {
        ExposureAssistMapping.parse(
            SwiftCore.exposureAssistMapping(
                input.codec,
                input.movieTone,
                input.isoWireValue,
                input.baseIso,
                input.stillsToneMode,
            ),
        )
    }.getOrNull()
}

/** Resolves the optional colour key from the same Swift mapping as the GPU cube. */
fun resolveFalseColorReference(
    scale: FeedFalseColorScale,
    input: ExposureAssistCameraInput,
    read709: Boolean = false,
): FeedFalseColorReference? {
    val mapping = resolveExposureAssistMapping(input) ?: return null
    return runCatching {
        val payload =
            requireNotNull(
                SwiftCore.monitorFalseColorReference(
                    scale.wireOrdinal + if (read709) 4 else 0, mapping.curveOrdinal, mapping.clipNative,
                ),
            ) { "missing false-color reference" }
        FeedFalseColorReference.parse(payload, scale, mapping.curveOrdinal)
    }.getOrNull()
}

/**
 * Returns a camera-aware editor value; `null` preserves a valid saved setting on bridge failure.
 * [highlight] lets a native code above the camera's assumed white (N-Log 234) be shown (#393).
 */
fun zebraEditorValue(
    input: ExposureAssistCameraInput,
    unit: MonitorZebraUnit,
    monitorPercent: Float,
    highlight: Boolean = false,
): Float? {
    if (!SwiftCore.isAvailable) return null
    val value = SwiftCore.zebraEditorValue(
        input.codec,
        input.movieTone,
        input.isoWireValue,
        input.baseIso,
        input.stillsToneMode,
        unit.ordinal,
        monitorPercent,
        highlight,
    )
    val maximum = if (unit == MonitorZebraUnit.NATIVE) 255f else 100f
    return value.takeIf { it.isFinite() && it in 0f..maximum }
}

/**
 * Converts a user editor value through Swift without locally duplicating its mapping policy.
 * A [highlight] native code above the camera's white maps above 100 instead of snapping to it.
 */
fun zebraMonitorPercent(
    input: ExposureAssistCameraInput,
    unit: MonitorZebraUnit,
    editorValue: Float,
    highlight: Boolean = false,
): Float? {
    if (!SwiftCore.isAvailable) return null
    return SwiftCore.zebraMonitorPercent(
        input.codec,
        input.movieTone,
        input.isoWireValue,
        input.baseIso,
        input.stillsToneMode,
        unit.ordinal,
        editorValue,
        highlight,
    ).takeIf { it.isFinite() && it in 0f..zebraPercentCeiling(highlight) }
}

/** Highest canonical zebra percent: code 255 for the highlight, the 0 to 100 axis otherwise. */
internal fun zebraPercentCeiling(highlight: Boolean): Float =
    if (highlight) ScopeDisplayScale.ZEBRA_HIGHLIGHT_CEILING_PERCENT.toFloat() else 100f

/** The shared monitor transfer naming a Swift exposure curve ordinal (Swift `monitorTransfer`). */
internal fun exposureCurveTransfer(curveOrdinal: Int): MonitorTransfer =
    when (curveOrdinal) {
        ExposureCurveOrdinals.NIKON_NLOG -> MonitorTransfer.NLOG
        ExposureCurveOrdinals.RED_LOG3G10 -> MonitorTransfer.LOG3G10
        ExposureCurveOrdinals.HLG -> MonitorTransfer.HDR
        ExposureCurveOrdinals.REC709 -> MonitorTransfer.REC709
        else -> MonitorTransfer.SRGB
    }
