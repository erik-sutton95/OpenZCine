package com.opencapture.openzcine

import androidx.compose.runtime.Immutable
import com.opencapture.monitorui.MonitorZebraUnit
import com.opencapture.opencine.media.MonitorLUTCube
import com.opencapture.opencine.media.MonitorPeakingColor
import com.opencapture.opencine.media.MonitorPeakingSensitivityScale
import com.opencapture.opencine.media.MonitorTransfer
import com.opencapture.opencine.media.MonitorZebraMidtoneTarget
import com.opencapture.opencine.media.MonitorZebraPaint
import com.opencapture.openzcine.lut.StoredLutSelection

/**
 * Built-in monitor looks. [wireOrdinal] mirrors `FeedEffectsWire.look` in the
 * Swift facade — the core generates each look's cube, Kotlin only uploads it.
 *
 * [credit] mirrors `MonitorLUT.credit`: null for the looks derived from published math in this
 * repo, and the contributor's line for a community-contributed table (see THIRD-PARTY-NOTICES.md).
 */
enum class FeedLut(
    val id: String,
    val wireOrdinal: Int,
    val label: String,
    val credit: String? = null,
) {
    LOG3G10_709("log3g10", 0, "Log3G10→709"),
    NLOG_709("nlog", 1, "N-Log→709"),
    MONO("mono", 2, "Mono"),
    R3D_NE_MONITOR("r3d_ne", 3, "R3D NE Monitor", "Contributed by Wang Yuehua"),
    ;

    companion object {
        fun fromId(id: String): FeedLut? = entries.firstOrNull { it.id == id }
    }
}

/**
 * The LUT selected for monitoring. Built-ins retain their existing stable JNI ordinal; stored
 * selections carry only the generated app-private category/file identity. The latter is resolved
 * and packed by the shared Swift parser through [com.opencapture.openzcine.lut.AndroidLutLibrary],
 * never by Kotlin colour code or a duplicated cache-key format.
 */
sealed interface FeedLutSelection {
    /** One of the procedural shared-core looks already available in every build. */
    data class BuiltIn(val value: FeedLut) : FeedLutSelection

    /** An operator-selected file retained only in app-private LUT storage. */
    data class Stored(val value: StoredLutSelection) : FeedLutSelection

    /**
     * A relay viewer following its broadcaster's imported look: the cube the host shared. Live
     * rendering only, never an operator's saved pick or an export choice.
     */
    data class SharedByHost(val name: String, val cube: MonitorLUTCube) : FeedLutSelection
}

/**
 * The monitoring look a recording needs to reach Rec.709 when the operator has not picked one
 * (#426). iOS `RecordingLUT`, checked against the same vectors.
 *
 * Log3G10 (R3D NE) gets Log3G10 to Rec.709, preferring RED's own IPP2 preset once the pack is
 * downloaded; N-Log gets N-Log to Rec.709; SDR and HLG are already display-referred and get no
 * conversion. A body that has not reported its tone reads its codec: R3D is Log3G10, anything else
 * is N-Log, the log every Z body records. [tone] is the shared `NikonMovieTone` raw value.
 */
object RecordingLut {
    fun builtIn(tone: String?, codec: String?): FeedLut? = when (tone) {
        "Log3G10" -> FeedLut.LOG3G10_709
        "N-Log" -> FeedLut.NLOG_709
        "SDR", "HLG" -> null
        else -> if (codec != null && isRedLog3G10Codec(codec)) FeedLut.LOG3G10_709 else FeedLut.NLOG_709
    }

    fun selection(tone: String?, codec: String?, redDefault: StoredLutSelection?): FeedLutSelection? {
        val look = builtIn(tone, codec) ?: return null
        return if (look == FeedLut.LOG3G10_709 && redDefault != null) FeedLutSelection.Stored(redDefault)
        else FeedLutSelection.BuiltIn(look)
    }

    /** Swift `PTPCameraPropertyDecoders.isRedLog3G10Codec`. */
    private fun isRedLog3G10Codec(codec: String): Boolean =
        codec.uppercase().let { it.contains("R3D") || it.contains("LOG3G10") }

    /**
     * RED's default output transform from a downloaded set (iOS `LUTLibraryIndex.defaultRedLUT`):
     * Rec.709 BT.1886, medium contrast, medium highlight roll-off, then the plain soft roll-off
     * (not very soft), then any medium-contrast Rec.709, any Rec.709 and any preset.
     */
    fun defaultRedFileName(fileNames: List<String>): String? {
        fun String.has(needle: String) = uppercase().contains(needle)
        val rec709 = fileNames.filter { it.has("REC709") || it.has("REC.709") }
        val medium = rec709.filter { it.has("MEDIUM_CONTRAST") || it.has("MEDIUM CONTRAST") }
        val mediumRollOff = medium.firstOrNull {
            it.has("R_2_MEDIUM") || it.has("MEDIUM_HIGHLIGHT") || it.has("MEDIUM HIGHLIGHT")
        }
        val soft = medium.firstOrNull { it.has("SOFT") && !it.has("VERYSOFT") && !it.has("VERY_SOFT") }
        return mediumRollOff ?: soft ?: medium.firstOrNull() ?: rec709.firstOrNull() ?: fileNames.firstOrNull()
    }
}

/** What a following LUT reads from the body (#426): its tone, codec and RED's default preset. */
data class RecordingLutSource(
    val tone: String? = null,
    val codec: String? = null,
    val redDefault: StoredLutSelection? = null,
)

/** False-colour scales. [wireOrdinal] mirrors `FeedEffectsWire.bakedFalseColor`. */
enum class FeedFalseColorScale(val id: String, val wireOrdinal: Int, val label: String) {
    STOPS("stops", 0, "CineStop"),
    IRE("ire", 1, "IRE"),
    /**
     * Crush/clip-only false colour. Unlike STOPS/IRE it composites over the
     * selected monitor look, matching iOS `FalseColorScale.limits`.
     */
    LIMITS("limits", 2, "Limits"),
    VIDEO("video", 3, "Video");

    companion object {
        fun fromId(id: String): FeedFalseColorScale? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Camera-owned values forwarded untouched into the Swift exposure-assist
 * facade. Kotlin never selects a tone curve or derives a clip endpoint from
 * these fields; the shared core resolves that camera policy.
 */
@Immutable
data class ExposureAssistCameraInput(
    val codec: String? = null,
    /**
     * The tone the body reports for the active codec (`CameraPropertySnapshot.movieTone`:
     * `SDR`, `HLG`, `N-Log` or `Log3G10`). Swift keys the movie curve on it, so an SDR or HLG
     * movie is never measured as N-Log; null while unreported.
     */
    val movieTone: String? = null,
    val iso: Long? = null,
    val baseIso: String? = null,
    /**
     * Non-null while the body's photo selector is active: the camera-reported
     * stills tone mode (`SDR`/`HLG`), or empty when it has not been read yet.
     * Swift then anchors the assists on the display-referred stills preview
     * instead of the movie codec's log curve (iOS `exposureSignalMapping`).
     */
    val stillsToneMode: String? = null,
) {
    /** JNI sentinel for a camera that has not reported ISO yet. */
    val isoWireValue: Long
        get() = iso ?: -1L
}

/** Signal-curve wire ordinals owned by the Swift facade (`FeedEffectsWire.curve`). */
internal object ExposureCurveOrdinals {
    const val RED_LOG3G10 = 0
    const val NIKON_NLOG = 1
    const val SRGB = 2
    const val HLG = 3
    const val REC709 = 4

    /** Added to a curve ordinal when false colour reads through the built-in look (Swift `readThroughLookOffset`). */
    const val READ_THROUGH_LOOK_OFFSET = 8

    /** Every ordinal the Swift facade can emit; parsers refuse anything else. */
    val range = RED_LOG3G10..REC709
}

/**
 * How the 50/50 Log-vs-LUT comparison divides the monitor image — the Kotlin mirror of the shared
 * core's `SplitComparisonOrientation`.
 *
 * The boundary is the centre of the **visible image rectangle**, never of the surface: every
 * backend already sets its viewport to the fitted content rect (`nativeFeedContentRect` on GLES,
 * the letterbox clamp in `live_feed_vk_renderer.cpp`), so splitting at the halfway line of feed
 * space excludes pillarbox, letterbox and monitor chrome by construction.
 */
enum class FeedSplitOrientation(val label: String) {
    /** Vertical boundary — Log on the left, LUT on the right. */
    VERTICAL("Left / Right"),

    /** Horizontal boundary — Log on the top, LUT on the bottom. */
    HORIZONTAL("Top / Bottom"),
    ;

    internal companion object {
        /** Edge label for the ungraded half — `SplitComparison.logLabel` in shared core. */
        const val LOG_LABEL: String = "LOG"

        /** Edge label for the graded half — `SplitComparison.lutLabel` in shared core. */
        const val LUT_LABEL: String = "LUT"

        fun fromStoredName(value: String?): FeedSplitOrientation? =
            entries.firstOrNull { it.name == value }
    }
}

/**
 * Persistable operator configuration for image assists. Thresholds remain on
 * the shared core's normalized 0…100 monitor axis even while the UI edits
 * them in native code values; the conversion lives at the Swift wire. The
 * option enums are the shared ones; their ordinals are the Swift facade's wire values.
 */
@Immutable
data class FeedEffectsConfiguration(
    val falseColorReferenceEnabled: Boolean = true,
    /** The operator's 0 to 100% (`MonitorPeakingSensitivityScale`); the Swift wire resolves it. */
    val peakingSensitivityPercent: Int = MonitorPeakingSensitivityScale.DEFAULT_PERCENT,
    val peakingColor: MonitorPeakingColor = MonitorPeakingColor.RED,
    /** Greys the picture under the marks while peaking is on. */
    val peakingMonoBackground: Boolean = false,
    val zebraUnit: MonitorZebraUnit = MonitorZebraUnit.IRE,
    val zebraHighlightEnabled: Boolean = true,
    val zebraHighlightIre: Float = 99f,
    val zebraHighlightColor: MonitorZebraPaint = MonitorZebraPaint.WHITE,
    val zebraMidtoneEnabled: Boolean = true,
    val zebraMidtoneIre: Float = 55f,
    val zebraMidtoneColor: MonitorZebraPaint = MonitorZebraPaint.AMBER,
    /** What the midtone zebra stripes: [zebraMidtoneIre], or the source curve's 18% grey (#470). */
    val zebraMidtoneTarget: MonitorZebraMidtoneTarget = MonitorZebraMidtoneTarget.LEVEL,
) {
    /** The midtone zebra's monitor IRE on [transfer] (Swift `MonitorZebraMidtoneTarget.monitorIRE`). */
    fun midtoneMonitorIre(transfer: MonitorTransfer): Float =
        zebraMidtoneTarget.monitorIRE(
            zebraMidtoneIre.toDouble(), MonitorZebraMidtoneTarget.middleGrayIRE(transfer),
        ).toFloat()

    /** Keeps corruption or a stale preference from producing an invalid core request. */
    fun normalized(): FeedEffectsConfiguration =
        copy(
            peakingSensitivityPercent = MonitorPeakingSensitivityScale.clamp(peakingSensitivityPercent),
            // A highlight may sit above the camera's white, up to code 255 (#393).
            zebraHighlightIre =
                zebraHighlightIre.takeIf(Float::isFinite)?.coerceIn(0f, zebraPercentCeiling(highlight = true))
                    ?: 99f,
            zebraMidtoneIre =
                zebraMidtoneIre.takeIf(Float::isFinite)?.coerceIn(0f, 100f) ?: 55f,
        )
}

/**
 * Which analysis effects the live feed bakes in, mirroring the iOS shell's
 * `LiveImageEffects`. LUT and false-colour activation are independent, just
 * like iOS. The renderer gives STOPS/IRE false colour visual precedence while
 * preserving the active look so disabling False resumes it; LIMITS composites
 * only crush/clip zones over that look.
 *
 * The shared [NikonAssists] owns this in normal operation. Debug intent extras
 * (see `DemoHarness`) still seed deterministic sessions: `--es zc.assist
 * lut,falsecolor,peaking,zebra`, plus `--es zc.lut <log3g10|nlog|mono>` and
 * `--es zc.fc.scale <stops|ire|limits>`.
 */
data class FeedEffects(
    val lut: FeedLutSelection? = null,
    val falseColor: FeedFalseColorScale? = null,
    val peaking: Boolean = false,
    val zebra: Boolean = false,
    /** The operator's 50/50 comparison choice, carried even while there is no LUT to apply it to. */
    val splitComparison: FeedSplitOrientation? = null,
    val falseColorRec709: Boolean = false,
    /** Match Exposure (#448): the snapped pull before [lut], in the recording curve. 0 with no LUT. */
    val lutExposureStops: Double = 0.0,
) {
    /**
     * The comparison actually rendered. Derived rather than stored so it can never outlive the
     * grade: a mode filter that drops [lut] (clean view without a LUT pin) drops the split with
     * it, exactly as `LUTResolution.splitComparison` does on iOS.
     */
    val activeSplitComparison: FeedSplitOrientation?
        get() = splitComparison?.takeIf { lut != null }

    /** True when the feed renders untouched — the renderer skips the GPU chain. */
    val isIdentity: Boolean
        get() = lut == null && falseColor == null && !peaking && !zebra

    companion object {
        val NONE = FeedEffects()

        /**
         * Parses the debug intent extras. [assist] is a comma-separated token
         * list (`lut`, `falsecolor`, `peaking`, `zebra`; unknown tokens are
         * ignored); [lutId]/[falseColorScaleId] select variants, falling back
         * to the iOS defaults (Log3G10→709, Stops) when absent or unknown.
         */
        fun parse(assist: String?, lutId: String?, falseColorScaleId: String?): FeedEffects {
            val tokens =
                assist.orEmpty()
                    .split(',')
                    .map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() }
                    .toSet()
            val falseColor =
                if ("falsecolor" in tokens) {
                    falseColorScaleId?.let(FeedFalseColorScale::fromId)
                        ?: FeedFalseColorScale.STOPS
                } else {
                    null
                }
            return FeedEffects(
                // Toolbar activation is independent: STOPS/IRE render before
                // the look, but turning False off must reveal the same active
                // selection without a second tap. Limits paints over it.
                lut =
                    if ("lut" in tokens) {
                        FeedLutSelection.BuiltIn(
                            lutId?.let(FeedLut::fromId) ?: FeedLut.LOG3G10_709,
                        )
                    } else {
                        null
                    },
                falseColor = falseColor,
                peaking = "peaking" in tokens,
                zebra = "zebra" in tokens,
            )
        }
    }
}
