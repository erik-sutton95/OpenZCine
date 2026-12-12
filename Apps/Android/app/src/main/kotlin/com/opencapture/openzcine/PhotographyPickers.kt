package com.opencapture.openzcine

import androidx.compose.ui.res.stringResource
import com.opencapture.opencine.cameracontrols.CaptureDrumWheel
import com.opencapture.opencine.nikon.NikonExposureCompensation
import com.opencapture.opencine.nikon.StillPickerLadders
import com.opencapture.opencine.nikon.NikonCapturePopupKind
import com.opencapture.opencine.nikon.NikonCapturePopupState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opencapture.opencine.nikon.CameraControl
import com.opencapture.opencine.nikon.NikonClockText
import com.opencapture.opencine.nikon.NikonFocusStack
import com.opencapture.opencine.nikon.NikonIntervalSequence
import com.opencapture.opencine.nikon.NikonOpenCaptureInfo
import com.opencapture.opencine.nikon.CameraPropertySnapshot
import com.opencapture.openzcine.settings.PanelCloseButton
import com.opencapture.opencine.cameracontrols.chromeClickable
import com.opencapture.monitorui.MonitorMaterial
import com.opencapture.monitorui.monitorMaterial

/**
 * Mode-aware write gates and drive rules for the photography (stills) pickers. The ladders the
 * pickers fall back to live in Core ([StillPickerLadders]); camera-advertised enums take
 * precedence at the presentation layer.
 */
internal object StillPickerPolicy {
    /** Drive modes that keep firing while the shutter stays pressed. */
    val CONTINUOUS_DRIVES: Set<String> =
        setOf("Continuous H", "Continuous L", "Continuous H+", "C15", "C30", "C60", "C120")

    /** The body's own self-timer release-mode label. */
    const val SELF_TIMER_LABEL: String = "Self-timer"

    private val USER_BANKS = setOf("U1", "U2", "U3", "U4")

    /**
     * Mode-aware manual gate for stills sensitivity (iOS `stillAllowsManualISO`):
     * the full-auto and scene programs own sensitivity outright, so Manual only
     * offers itself in P/S/A/M and the user banks.
     */
    fun allowsManualISO(exposureMode: String?): Boolean =
        exposureMode in listOf("P", "S", "A", "M") || exposureMode in USER_BANKS

    /** The stills program actually driving exposure: a U bank runs as its inner program. */
    fun effectiveProgram(exposureMode: String?, userModeProgram: String?): String {
        val mode = exposureMode.orEmpty()
        if (mode.startsWith("U")) return userModeProgram ?: mode
        return mode
    }

    /**
     * Mode-aware write gates for the stills exposure tiles (iOS
     * `stillAllowsShutterControl` / `stillAllowsIrisControl`): the body owns
     * shutter outside M/S and aperture outside M/A. An unknown program stays
     * enabled rather than guessing a lock. [verify-on-HW]
     */
    fun allowsShutterControl(exposureMode: String?, userModeProgram: String?): Boolean {
        val program = effectiveProgram(exposureMode, userModeProgram)
        return program.isEmpty() || program == "M" || program == "S"
    }

    fun allowsIrisControl(exposureMode: String?, userModeProgram: String?): Boolean {
        val program = effectiveProgram(exposureMode, userModeProgram)
        return program.isEmpty() || program == "M" || program == "A"
    }

    /** Whether the U banks' inner-program tab is settable (iOS `pickerModeDisabled`). */
    fun allowsUserModeProgram(exposureMode: String?): Boolean = exposureMode in USER_BANKS
}

/** The Timer tab's display value ("Off" / "5s") — iOS `photoTimerLabel`. */
internal fun photoTimerLabel(delaySeconds: Int): String =
    if (delaySeconds > 0) "${delaySeconds}s" else "Off"

/** The Drive picker's Stack tab title, which routes its picks to the stack settings. */
internal const val FOCUS_STACK_TAB = "Stack"

/** The Stack tab's drum: 2 to 100 frames. */
internal val FOCUS_STACK_FRAME_OPTIONS: List<String> = NikonFocusStack.FRAME_RANGE.map(Int::toString)

/** The Drive picker's Interval tab title, which routes its picks to the sequence gap (#459). */
internal const val INTERVAL_TAB = "Interval"

/** Parses an App-timer label back to seconds ("Off" → 0). */
internal fun photoTimerSeconds(label: String): Int =
    label.removeSuffix("s").toIntOrNull() ?: 0

/**
 * The Image-quality drum pair decomposed from / composed into the camera's
 * compression label (Kotlin mirror of core `StillQualityConfiguration`, keyed
 * on the label the snapshot already carries instead of the raw code).
 */
internal data class StillQualityConfig(
    val rawEnabled: Boolean,
    val tier: String,
    val starred: Boolean,
) {
    /** The write label for this pair; null for the unwritable both-off state. */
    fun compressionLabel(): String? {
        val star = if (starred && tier != TIER_OFF) "★" else ""
        return when {
            rawEnabled && tier == TIER_OFF -> "RAW"
            rawEnabled -> "RAW+JPEG $tier$star"
            tier != TIER_OFF -> "JPEG $tier$star"
            else -> null
        }
    }

    companion object {
        const val TIER_OFF = "Off"
        val TIER_OPTIONS: List<String> = listOf(TIER_OFF, "Basic", "Normal", "Fine")

        /** Decodes a snapshot compression label; null for TIFF/unknown forms. */
        fun parse(label: String?): StillQualityConfig? {
            if (label == null) return null
            if (label == "RAW") return StillQualityConfig(true, TIER_OFF, starred = false)
            val raw = label.startsWith("RAW+JPEG ")
            val jpeg = label.startsWith("JPEG ")
            if (!raw && !jpeg) return null
            val suffix = label.substringAfter(' ').substringAfter("JPEG ").ifEmpty { return null }
            val starred = suffix.endsWith("★")
            val tier = suffix.removeSuffix("★")
            if (tier !in TIER_OPTIONS || tier == TIER_OFF) return null
            return StillQualityConfig(rawEnabled = raw, tier = tier, starred = starred)
        }
    }
}

/**
 * Projects the photography capture strip's nine tiles with their stills
 * pickers (iOS `photographyCaptureValues` + the stills `CameraPicker` set):
 * MODE · ISO · SHUTTER · IRIS · DRIVE · FOCUS · WB · METER · PROFILE, in the
 * shared `MonitorCaptureSettingPresentation` shape so the movie strip's cells,
 * active states, and picker panel all reuse unchanged.
 *
 * The camera is source of truth: currents come from the polled snapshot,
 * camera-advertised enums (stills shutter, lens apertures) take precedence
 * over the iOS fallback ladders, and gating derives from the body's program.
 */
internal fun photographyCaptureSettings(
    properties: CameraPropertySnapshot,
    wbPicker: MonitorPickerPresentation?,
    photoTimerDelaySeconds: Int,
    focusStackFrames: Int = NikonFocusStack.DEFAULT_FRAMES,
    intervalGap: String = NikonClockText.duration(NikonIntervalSequence.Settings().gapSeconds),
): List<MonitorCaptureSettingPresentation> {
    val exposureMode = properties.exposureMode
    val userProgram = properties.userModeProgram

    /**
     * The connected body's advertised values for a control, in the body's order, falling back to
     * the conservative ladder only while the descriptor has not landed. The whole of #274 is that
     * these lists must come from the body, not from a union of the Z lineup.
     */
    fun advertised(control: CameraControl, fallback: List<String>): List<String> =
        properties.controlCapabilities.options(control).ifEmpty { fallback }

    fun flat(
        kind: MonitorPickerKind,
        title: String,
        subtitle: String,
        control: CameraControl,
        options: List<String>,
        current: String?,
        showsPicker: Boolean = true,
    ): MonitorPickerPresentation? {
        if (!showsPicker || options.isEmpty()) return null
        // Unknown stays blank: the drum seats on its first label without claiming it.
        val value = current?.takeIf { it in options }.orEmpty()
        return MonitorPickerPresentation(
            kind = kind,
            title = title,
            subtitle = subtitle,
            modes =
                listOf(
                    MonitorPickerModePresentation(
                        label = title,
                        request =
                            CommandControlRequest(
                                title = title,
                                control = control,
                                currentValue = value,
                                options = options,
                            ),
                    ),
                ),
        )
    }

    // MODE — the main program drum plus the U banks' inner program (iOS stillMode).
    val modeOptions =
        advertised(CameraControl.EXPOSURE_MODE, StillPickerLadders.MODE_OPTIONS)
    val userModeOptions =
        advertised(CameraControl.STILL_USER_MODE_PROGRAM, StillPickerLadders.USER_MODE_OPTIONS)
    val modePicker =
        MonitorPickerPresentation(
            kind = MonitorPickerKind.MODE,
            title = "MODE",
            subtitle = "Exposure program",
            modes =
                listOf(
                    MonitorPickerModePresentation(
                        label = "Mode",
                        request =
                            CommandControlRequest(
                                title = "MODE",
                                control = CameraControl.EXPOSURE_MODE,
                                currentValue = exposureMode?.takeIf { it in modeOptions }.orEmpty(),
                                options = modeOptions,
                            ),
                        applyValueOnActivate = false,
                    ),
                    MonitorPickerModePresentation(
                        label = "U Mode",
                        request =
                            CommandControlRequest(
                                title = "MODE",
                                control = CameraControl.STILL_USER_MODE_PROGRAM,
                                currentValue = userProgram.orEmpty(),
                                options = userModeOptions,
                            ),
                        applyValueOnActivate = false,
                        // A bank's inner program is settable only while that bank is active —
                        // and only on a body that has banks at all.
                        disabled = !StillPickerPolicy.allowsUserModeProgram(exposureMode),
                    ),
                ),
        )

    // ISO — Auto hands sensitivity to the body (drum tracks its live pick,
    // locked); Manual writes the stills ladder, mode-aware (iOS stillISO).
    val liveISO = properties.iso?.toString()
    // The body's own photo ISO list (OpenCine #433), the ladder while it lists none.
    val isoLadder =
        properties.controlCapabilities.options(CameraControl.STILL_ISO)
            .ifEmpty { StillPickerLadders.ISO_OPTIONS }
    val isoOptions =
        if (liveISO != null && liveISO !in isoLadder) {
            (isoLadder + liveISO)
                .sortedBy { it.toLongOrNull() ?: Long.MAX_VALUE }
        } else {
            isoLadder
        }
    val isoCurrent = liveISO?.takeIf { it in isoOptions }.orEmpty()
    val allowsManualISO = StillPickerPolicy.allowsManualISO(exposureMode)
    fun isoMode(auto: Boolean) =
        MonitorPickerModePresentation(
            label = if (auto) "Auto" else "Manual",
            request =
                CommandControlRequest(
                    title = "ISO",
                    control = CameraControl.STILL_ISO,
                    currentValue = isoCurrent,
                    options = isoOptions,
                ),
            activateRequest =
                CommandControlRequest(
                    title = "ISO",
                    control = CameraControl.STILL_ISO_AUTO,
                    currentValue = if (auto) "On" else "Off",
                    options = listOf("On", "Off"),
                ),
            // Auto: no ISO write on activate (the body owns the value).
            // Manual: iOS applies the drum value right after Auto Off.
            applyValueOnActivate = !auto,
            drumLocked = auto,
            disabled = !auto && !allowsManualISO,
        )
    val isoPicker =
        MonitorPickerPresentation(
            kind = MonitorPickerKind.ISO,
            title = "ISO",
            subtitle = "Sensitivity",
            modes = listOf(isoMode(auto = true), isoMode(auto = false)),
            // Camera truth: the body's Auto-ISO readback picks the open tab.
            initialModeIndex = if (properties.isoAuto == true) 0 else 1,
            popup = NikonCapturePopupState(
                kind = NikonCapturePopupKind.STILL_ISO, title = "ISO", subtitle = "Sensitivity", modes = emptyList(),
                circuitIndex = if (properties.isoAuto == true) 0 else 1, photography = true,
                liveIso = properties.iso?.toInt(), stillAllowsManualIso = allowsManualISO,
            ),
        )

    // SHUTTER — the body's stills speed enum with the iOS ladder fallback;
    // grayed while the program owns shutter (outside M/S).
    val allowsShutter =
        StillPickerPolicy.allowsShutterControl(exposureMode, userProgram)
    val cameraShutter =
        properties.controlCapabilities.options(CameraControl.STILL_SHUTTER)
            .takeIf { it.size > 1 }
    val shutterPicker =
        flat(
            kind = MonitorPickerKind.SHUTTER,
            title = "SHUTTER",
            subtitle = "Speed",
            control = CameraControl.STILL_SHUTTER,
            options = cameraShutter ?: StillPickerLadders.SHUTTER_OPTIONS,
            current = properties.shutterSpeed,
            showsPicker = allowsShutter,
        )

    // IRIS — lens-aware apertures; grayed while the program owns aperture (outside M/A).
    val allowsIris = StillPickerPolicy.allowsIrisControl(exposureMode, userProgram)
    val cameraApertures =
        properties.controlCapabilities.options(CameraControl.STILL_IRIS)
            .takeIf { it.isNotEmpty() }
    val irisPicker =
        flat(
            kind = MonitorPickerKind.IRIS,
            title = "IRIS",
            subtitle = "Aperture",
            control = CameraControl.STILL_IRIS,
            options = cameraApertures ?: StillPickerLadders.IRIS_OPTIONS,
            current = properties.iris,
            showsPicker = allowsIris,
        )

    // DRIVE — release mode plus the two mutually-exclusive timers (iOS stillDrive).
    val builtInTimerOn = properties.stillCaptureMode == StillPickerPolicy.SELF_TIMER_LABEL
    // The body's own release-mode order (Z6III: Single, CL, CH, CH+, …), minus the two positions
    // the app owns: Quick is dial-only and Self-timer belongs to the Built-in Timer tab.
    val driveOptions =
        StillPickerLadders.driveDrumOptions(
                advertised(CameraControl.STILL_DRIVE, StillPickerLadders.DRIVE_OPTIONS))
            .ifEmpty { StillPickerLadders.DRIVE_OPTIONS }
    val drivePicker =
        MonitorPickerPresentation(
            kind = MonitorPickerKind.DRIVE,
            title = "DRIVE",
            subtitle = "Release mode",
            modes =
                listOf(
                    MonitorPickerModePresentation(
                        label = "Drive",
                        request =
                            CommandControlRequest(
                                title = "DRIVE",
                                control = CameraControl.STILL_DRIVE,
                                currentValue =
                                    properties.stillCaptureMode?.takeIf { it in driveOptions }.orEmpty(),
                                options = driveOptions,
                            ),
                        applyValueOnActivate = false,
                        // An engaged body timer owns the release mode.
                        disabled = builtInTimerOn,
                    ),
                    MonitorPickerModePresentation(
                        label = "Built-in Timer",
                        request =
                            CommandControlRequest(
                                // The title routes this tab's writes to the
                                // engage/restore logic, never a raw drive write.
                                title = "Built-in Timer",
                                control = CameraControl.STILL_DRIVE,
                                currentValue =
                                    when (properties.stillCaptureMode) {
                                        null -> ""
                                        StillPickerPolicy.SELF_TIMER_LABEL -> "On"
                                        else -> "Off"
                                    },
                                options = listOf("Off", "On"),
                            ),
                        applyValueOnActivate = false,
                        disabled = photoTimerDelaySeconds > 0,
                        showsTimerShots = true,
                    ),
                    MonitorPickerModePresentation(
                        label = "App-timer",
                        request =
                            CommandControlRequest(
                                title = "App-timer",
                                control = CameraControl.STILL_DRIVE,
                                currentValue = photoTimerLabel(photoTimerDelaySeconds),
                                options = StillPickerLadders.APP_TIMER_OPTIONS,
                            ),
                        applyValueOnActivate = false,
                        disabled = builtInTimerOn,
                        showsTimerShots = true,
                    ),
                    // App-driven focus stacking (#458): the drum is the frame count; step,
                    // direction, Start Stack and the body's own focus shift sit in the footer.
                    MonitorPickerModePresentation(
                        label = "Stack",
                        request =
                            CommandControlRequest(
                                // The title routes this tab's picks to the stack settings,
                                // never a camera write.
                                title = FOCUS_STACK_TAB,
                                control = CameraControl.STILL_DRIVE,
                                currentValue = focusStackFrames.toString(),
                                options = FOCUS_STACK_FRAME_OPTIONS,
                            ),
                        applyValueOnActivate = false,
                        showsFocusStack = true,
                    ),
                    // App-timed interval sequence (#459): the drum is the gap; shutter, finish,
                    // delay, presets, Start and the body's own interval timer sit in the footer.
                    MonitorPickerModePresentation(
                        label = INTERVAL_TAB,
                        request =
                            CommandControlRequest(
                                // The title routes this tab's picks to the sequence settings,
                                // never a camera write.
                                title = INTERVAL_TAB,
                                control = CameraControl.STILL_DRIVE,
                                currentValue = intervalGap,
                                options = IntervalSequenceController.GAP_OPTIONS,
                            ),
                        applyValueOnActivate = false,
                        showsInterval = true,
                    ),
                ),
        )

    // FOCUS — Mode | Area | Subject, three independent stills settings. In photo mode the facade
    // describes the STILLS focus properties into these lists, so Area carries the body's
    // dynamic-area and 3D-tracking positions rather than the movie set.
    val focusModeOptions =
        advertised(CameraControl.STILL_FOCUS_MODE, StillPickerLadders.FOCUS_MODE_OPTIONS)
    val focusAreaOptions =
        advertised(CameraControl.STILL_FOCUS_AREA, StillPickerLadders.FOCUS_AREA_OPTIONS)
    val focusSubjectOptions =
        advertised(CameraControl.STILL_FOCUS_SUBJECT, StillPickerLadders.FOCUS_SUBJECT_OPTIONS)
    val focusPicker =
        MonitorPickerPresentation(
            kind = MonitorPickerKind.FOCUS,
            title = "FOCUS",
            subtitle = "AF mode",
            modes =
                listOf(
                    MonitorPickerModePresentation(
                        label = "Mode",
                        request =
                            CommandControlRequest(
                                title = "FOCUS",
                                control = CameraControl.STILL_FOCUS_MODE,
                                currentValue =
                                    properties.activeFocusMode(photography = true)
                                        ?.takeIf { it in focusModeOptions }.orEmpty(),
                                options = focusModeOptions,
                            ),
                        applyValueOnActivate = false,
                    ),
                    MonitorPickerModePresentation(
                        label = "Area",
                        request =
                            CommandControlRequest(
                                title = "FOCUS",
                                control = CameraControl.STILL_FOCUS_AREA,
                                currentValue =
                                    properties.focusArea?.takeIf { it in focusAreaOptions }.orEmpty(),
                                options = focusAreaOptions,
                            ),
                        applyValueOnActivate = false,
                    ),
                    MonitorPickerModePresentation(
                        label = "Subject",
                        request =
                            CommandControlRequest(
                                title = "FOCUS",
                                control = CameraControl.STILL_FOCUS_SUBJECT,
                                currentValue =
                                    properties.focusSubject?.takeIf { it in focusSubjectOptions }.orEmpty(),
                                options = focusSubjectOptions,
                            ),
                        applyValueOnActivate = false,
                    ),
                ),
        )

    val meterPicker =
        flat(
            kind = MonitorPickerKind.METER,
            title = "METER",
            subtitle = "Metering pattern",
            control = CameraControl.STILL_METER,
            options = advertised(CameraControl.STILL_METER, StillPickerLadders.METER_OPTIONS),
            current = properties.meteringMode,
        )

    val profilePicker =
        flat(
            kind = MonitorPickerKind.PROFILE,
            title = "PROFILE",
            subtitle = "Picture control",
            control = CameraControl.STILL_PICTURE_CONTROL,
            options =
                advertised(
                    CameraControl.STILL_PICTURE_CONTROL, StillPickerLadders.PICTURE_OPTIONS),
            current = properties.pictureControl,
        )

    fun tile(
        kind: MonitorPickerKind,
        label: String,
        value: String?,
        widestValue: String,
        picker: MonitorPickerPresentation?,
        dimmed: Boolean = false,
        unavailableReason: String? = null,
    ) = MonitorCaptureSettingPresentation(
        kind = kind,
        label = label,
        value = captureBarDisplayValue(value ?: "—"),
        widestValue = widestValue,
        picker = picker,
        unavailableReason = unavailableReason,
        dimmed = dimmed,
    )

    // EV (0x5010): the body's list or its step ladder, greyed in M with manual ISO, where it
    // changes nothing (OpenCine #434). The stills ISO auto state decides.
    val evReason =
        NikonExposureCompensation.unavailability(
            properties.exposureMode, properties.userModeProgram, properties.isoAuto,
        )?.notice("EV")
    val evPicker =
        flat(
            kind = MonitorPickerKind.EV,
            title = "EV",
            subtitle = "Exposure compensation",
            control = CameraControl.STILL_EXPOSURE_COMPENSATION,
            options = advertised(CameraControl.STILL_EXPOSURE_COMPENSATION, emptyList()),
            current = properties.exposureBias,
        )

    // iOS `photographyCaptureValues`: same tiles, same order, same width pins.
    return listOf(
        tile(MonitorPickerKind.MODE, "MODE", properties.exposureMode, "Auto", modePicker),
        tile(MonitorPickerKind.ISO, "ISO", properties.iso?.toString(), "25600", isoPicker),
        tile(
            MonitorPickerKind.SHUTTER,
            "SHUTTER",
            properties.shutterSpeed,
            "1/16000",
            shutterPicker,
            // The program owns shutter outside M/S — live readout, grayed tile.
            dimmed = !allowsShutter,
        ),
        tile(
            MonitorPickerKind.IRIS,
            "IRIS",
            properties.iris,
            "f/2.8",
            irisPicker,
            dimmed = !allowsIris,
        ),
        tile(
            MonitorPickerKind.EV,
            "EV",
            properties.exposureBias,
            "+5.0",
            evPicker,
            dimmed = evReason != null,
            unavailableReason = evReason,
        ),
        tile(
            MonitorPickerKind.DRIVE,
            "DRIVE",
            compactDriveLabel(properties.stillCaptureMode),
            "Single",
            drivePicker,
        ),
        tile(
            MonitorPickerKind.FOCUS,
            "FOCUS",
            // Stills AF mode only — leftover movie AF-F on this tile is #272.
            properties.activeFocusMode(photography = true),
            "Wide-L",
            focusPicker,
        ),
        tile(
            MonitorPickerKind.WHITE_BALANCE,
            "WB",
            stillWhiteBalanceValue(properties),
            "5560K",
            wbPicker?.let { picker ->
                picker.copy(popup = nikonCapturePopup(picker).copy(photography = true))
            },
        ),
        tile(MonitorPickerKind.METER, "METER", properties.meteringMode, "Matrix", meterPicker),
        tile(
            MonitorPickerKind.PROFILE,
            "PROFILE",
            compactPictureControlLabel(properties.pictureControl),
            "Auto",
            profilePicker,
        ),
    )
}

/**
 * The photo top-deck pill pickers (iOS `CameraPicker.isTopBar` stills set):
 * SIZE (Area | Size tabs) and QUALITY (the dual-drum panel).
 */
internal fun photographyTopBarPickers(
    properties: CameraPropertySnapshot,
): Map<MonitorPickerKind, MonitorPickerPresentation> {
    val cameraSizes =
        properties.controlCapabilities.options(CameraControl.STILL_IMAGE_SIZE)
            .takeIf { it.isNotEmpty() }
    val sizePicker =
        MonitorPickerPresentation(
            kind = MonitorPickerKind.SIZE,
            title = "SIZE",
            subtitle = "Area · size",
            modes =
                listOf(
                    MonitorPickerModePresentation(
                        label = "Area",
                        request =
                            CommandControlRequest(
                                title = "SIZE",
                                control = CameraControl.STILL_IMAGE_AREA,
                                currentValue =
                                    properties.imageArea
                                        ?.takeIf { it in StillPickerLadders.AREA_OPTIONS }.orEmpty(),
                                options = StillPickerLadders.AREA_OPTIONS,
                            ),
                        applyValueOnActivate = false,
                    ),
                    MonitorPickerModePresentation(
                        label = "Size",
                        request =
                            CommandControlRequest(
                                title = "SIZE",
                                control = CameraControl.STILL_IMAGE_SIZE,
                                currentValue =
                                    (cameraSizes ?: StillPickerLadders.SIZE_OPTIONS).let { all ->
                                        properties.imageSize?.takeIf { it in all }.orEmpty()
                                    },
                                options = cameraSizes ?: StillPickerLadders.SIZE_OPTIONS,
                            ),
                        applyValueOnActivate = false,
                    ),
                ),
        )
    val qualityPicker =
        MonitorPickerPresentation(
            kind = MonitorPickerKind.QUALITY,
            title = "QUALITY",
            subtitle = "RAW · JPEG/HEIF",
            modes =
                listOf(
                    MonitorPickerModePresentation(
                        label = "QUALITY",
                        request =
                            CommandControlRequest(
                                title = "QUALITY",
                                control = CameraControl.STILL_QUALITY,
                                currentValue = properties.compression.orEmpty(),
                                options = StillPickerLadders.QUALITY_OPTIONS,
                            ),
                    ),
                ),
        )
    return mapOf(
        MonitorPickerKind.SIZE to sizePicker,
        MonitorPickerKind.QUALITY to qualityPicker,
    )
}

/** `[−] n [+]` stepper for the photo timers' shot count (iOS `timerShotsRow`). */
@Composable
internal fun TimerShotsRow(
    count: Int,
    enabled: Boolean,
    onAdjust: (Int) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(LiveDesign.background.copy(alpha = 0.28f), ChromeShape)
            .border(1.dp, LiveDesign.hairline, ChromeShape)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .alpha(if (enabled) 1f else 0.35f),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.ui_shots),
            style = chromeStyle(12f, FontWeight.SemiBold).copy(letterSpacing = 1.sp),
            color = LiveDesign.muted,
        )
        Box(Modifier.weight(1f))
        TimerShotsStepButton("−", enabled = enabled && count > 1) { onAdjust(-1) }
        Text(
            "$count",
            style = chromeStyle(17f, FontWeight.SemiBold, mono = true),
            color = LiveDesign.text,
            modifier = Modifier.width(28.dp),
            maxLines = 1,
        )
        TimerShotsStepButton("+", enabled = enabled && count < 9) { onAdjust(1) }
    }
}

@Composable
private fun TimerShotsStepButton(
    symbol: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(32.dp)
            .background(LiveDesign.background.copy(alpha = 0.4f), CircleShape)
            .border(1.dp, LiveDesign.hairline, CircleShape)
            .chromeClickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.4f),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            symbol,
            style = chromeStyle(13f, FontWeight.Bold),
            color = if (enabled) LiveDesign.accent else LiveDesign.faint,
        )
    }
}

/**
 * The Drive picker's Stack tab footer (#458; iOS `NikonFocusStackFooter`): the step ladder, the
 * direction, Start or Cancel Stack with its progress, and the body's own focus shift when it has
 * one. [blockedReason] explains a stack that cannot start; null lets it start.
 */
@Composable
internal fun FocusStackFooter(
    settings: NikonFocusStack.Settings,
    progress: FocusStackController.Progress?,
    blockedReason: String?,
    cameraFocusShift: NikonOpenCaptureInfo?,
    cameraFocusShiftRunning: Boolean,
    enabled: Boolean,
    onAdjustStep: (Int) -> Unit,
    onDirection: (NikonFocusStack.Direction) -> Unit,
    onStartStack: () -> Unit,
    onCancelStack: () -> Unit,
    onStartFocusShift: () -> Unit,
    onStopFocusShift: () -> Unit,
) {
    val running = progress != null
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FocusStackRow(stringResource(R.string.ui_step), enabled = enabled && !running) {
            TimerShotsStepButton("−", enabled = enabled && !running && settings.step > 1) { onAdjustStep(-1) }
            Text(
                "${settings.step}",
                style = chromeStyle(17f, FontWeight.SemiBold, mono = true),
                color = LiveDesign.text,
                modifier = Modifier.width(28.dp),
                maxLines = 1,
            )
            TimerShotsStepButton("+", enabled = enabled && !running && settings.step < 32) { onAdjustStep(1) }
        }
        FocusStackRow(stringResource(R.string.ui_direction), enabled = enabled && !running) {
            NikonFocusStack.Direction.entries.forEach { direction ->
                FocusStackChip(
                    direction.label.uppercase(),
                    selected = settings.direction == direction,
                    enabled = enabled && !running,
                    tag = "focusStack.direction.${direction.name.lowercase()}",
                ) { onDirection(direction) }
            }
        }
        FocusStackRow(
            if (running) stringResource(R.string.ui_stacking_x, progress?.label.orEmpty()) else stringResource(R.string.ui_stack),
            enabled = true,
        ) {
            if (running) {
                FocusStackChip(
                    if (progress?.cancelling == true) stringResource(R.string.ui_cancelling) else stringResource(R.string.ui_cancel_stack),
                    selected = false,
                    enabled = progress?.cancelling != true,
                    tag = "focusStack.cancel",
                    onClick = onCancelStack,
                )
            } else {
                FocusStackChip(
                    stringResource(R.string.ui_start_stack),
                    selected = true,
                    enabled = enabled && blockedReason == null,
                    tag = "focusStack.start",
                    onClick = onStartStack,
                )
            }
        }
        Text(
            when {
                running -> "Cancel keeps the frames taken so far."
                blockedReason != null -> blockedReason
                else ->
                    "Takes ${settings.frames} frames, moving the lens ${settings.step} between them. " +
                        "Stops early at the focus limit."
            },
            style = chromeStyle(11f, FontWeight.Normal),
            color = LiveDesign.faint,
        )
        if (cameraFocusShift != null) {
            FocusStackRow(stringResource(R.string.ui_camera_focus_shift), enabled = enabled) {
                FocusStackChip(
                    if (cameraFocusShiftRunning) stringResource(R.string.ui_stop) else stringResource(R.string.ui_start),
                    selected = false,
                    enabled = enabled && (cameraFocusShiftRunning || !running),
                    tag = if (cameraFocusShiftRunning) "focusShift.stop" else "focusShift.start",
                    onClick = if (cameraFocusShiftRunning) onStopFocusShift else onStartFocusShift,
                )
            }
            Text(
                if (cameraFocusShiftRunning) {
                    "Running on the camera. Stop keeps the frames taken so far."
                } else {
                    "Runs the camera's own focus shift with its menu settings" +
                        if (cameraFocusShift.shots > 0) ": ${cameraFocusShift.shots} shots." else "."
                },
                style = chromeStyle(11f, FontWeight.Normal),
                color = LiveDesign.faint,
            )
        }
    }
}

/**
 * The Drive picker's Interval tab under its gap drum (#459; iOS `NikonIntervalFooter`): Start,
 * Pause or Resume and Stop with the live status, then the sequence settings, presets, display
 * options and, on bodies that have one, the camera's own interval timer.
 */
@Composable
internal fun IntervalSequenceFooter(
    settings: NikonIntervalSequence.Settings,
    state: IntervalSequenceController.State,
    statusLabel: () -> String?,
    blockedReason: String?,
    cameraExposure: Double?,
    presets: List<NikonIntervalSequence.Preset>,
    showsCountdown: Boolean,
    showsProgress: Boolean,
    redNightDisplay: Boolean,
    cameraIntervalTimer: NikonOpenCaptureInfo?,
    cameraIntervalTimerRunning: Boolean,
    enabled: Boolean,
    onStep: (NikonIntervalSequence.Field, Int) -> Unit,
    onShutter: (NikonIntervalSequence.Shutter) -> Unit,
    onFinish: (NikonIntervalSequence.Finish) -> Unit,
    onSpacing: (NikonIntervalSequence.Spacing) -> Unit,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onSavePreset: () -> Unit,
    onApplyPreset: (NikonIntervalSequence.Preset) -> Unit,
    onDeletePreset: (String) -> Unit,
    onShowsCountdown: (Boolean) -> Unit,
    onShowsProgress: (Boolean) -> Unit,
    onRedNightDisplay: (Boolean) -> Unit,
    onStartCameraTimer: () -> Unit,
    onStopCameraTimer: () -> Unit,
) {
    val running = state.running
    val editable = enabled && !running
    // The status line counts down between frames, so it redraws twice a second.
    var now by remember { mutableStateOf(0L) }
    LaunchedEffect(running) {
        while (running) {
            now++
            kotlinx.coroutines.delay(500)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val status = now.let { statusLabel() }
        FocusStackRow(if (running) status.orEmpty().uppercase() else stringResource(R.string.ui_sequence), enabled = true) {
            if (running) {
                FocusStackChip(
                    if (state.paused) stringResource(R.string.ui_resume) else stringResource(R.string.ui_pause),
                    selected = false,
                    enabled = !state.pauseRequested,
                    tag = if (state.paused) "interval.resume" else "interval.pause",
                    onClick = if (state.paused) onResume else onPause,
                )
                FocusStackChip(stringResource(R.string.ui_stop), selected = false, enabled = true, tag = "interval.stop", onClick = onStop)
            } else {
                FocusStackChip(
                    stringResource(R.string.ui_start),
                    selected = true,
                    enabled = enabled && blockedReason == null,
                    tag = "interval.start",
                    onClick = onStart,
                )
            }
        }
        Text(
            when {
                running -> "Stop keeps the frames taken so far."
                blockedReason != null -> blockedReason
                else -> intervalEstimate(settings, cameraExposure)
            },
            style = chromeStyle(11f, FontWeight.Normal),
            color = LiveDesign.faint,
        )
        Column(
            Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FocusStackRow(stringResource(R.string.camera_label_shutter), enabled = editable) {
                NikonIntervalSequence.Shutter.entries.forEach { shutter ->
                    FocusStackChip(
                        shutter.label.uppercase(),
                        selected = settings.shutter == shutter,
                        enabled = editable,
                        tag = "interval.shutter.${shutter.key}",
                    ) { onShutter(shutter) }
                }
            }
            if (settings.shutter.isOpenExposure) {
                IntervalStepRow(stringResource(R.string.ui_open), NikonIntervalSequence.Field.OPEN, settings, editable, onStep)
            }
            FocusStackRow(stringResource(R.string.ui_finish), enabled = editable) {
                NikonIntervalSequence.Finish.entries.forEach { finish ->
                    FocusStackChip(
                        finish.label.uppercase(),
                        selected = settings.finish == finish,
                        enabled = editable,
                        tag = "interval.finish.${finish.key}",
                    ) { onFinish(finish) }
                }
            }
            when (settings.finish) {
                NikonIntervalSequence.Finish.SHOTS ->
                    IntervalStepRow(stringResource(R.string.ui_shots), NikonIntervalSequence.Field.SHOTS, settings, editable, onStep)
                NikonIntervalSequence.Finish.DURATION ->
                    IntervalStepRow(stringResource(R.string.ui_duration), NikonIntervalSequence.Field.DURATION, settings, editable, onStep)
                NikonIntervalSequence.Finish.STOPPED -> Unit
            }
            FocusStackRow(stringResource(R.string.ui_spacing), enabled = editable) {
                NikonIntervalSequence.Spacing.entries.forEach { spacing ->
                    FocusStackChip(
                        spacing.label.uppercase(),
                        selected = settings.spacing == spacing,
                        enabled = editable,
                        tag = "interval.spacing.${spacing.key}",
                    ) { onSpacing(spacing) }
                }
            }
            IntervalStepRow(stringResource(R.string.ui_start_delay), NikonIntervalSequence.Field.DELAY, settings, editable, onStep)
            FocusStackRow(stringResource(R.string.ui_presets), enabled = true) {
                FocusStackChip(stringResource(R.string.ui_save), selected = false, enabled = true, tag = "interval.presets.save", onClick = onSavePreset)
            }
            presets.forEach { preset ->
                FocusStackRow(preset.name.uppercase(), enabled = !running) {
                    FocusStackChip(
                        stringResource(R.string.ui_load),
                        selected = false,
                        enabled = !running,
                        tag = "interval.preset.load",
                    ) { onApplyPreset(preset) }
                    FocusStackChip(
                        stringResource(R.string.ui_delete),
                        selected = false,
                        enabled = true,
                        tag = "interval.preset.delete",
                    ) { onDeletePreset(preset.name) }
                }
            }
            IntervalSwitchRow(stringResource(R.string.ui_show_countdown), showsCountdown, "interval.countdown", onShowsCountdown)
            IntervalSwitchRow(stringResource(R.string.ui_show_progress), showsProgress, "interval.progress", onShowsProgress)
            IntervalSwitchRow(stringResource(R.string.ui_red_night_display), redNightDisplay, "interval.redNight", onRedNightDisplay)
            if (cameraIntervalTimer != null) {
                FocusStackRow(stringResource(R.string.ui_camera_interval_timer), enabled = enabled) {
                    FocusStackChip(
                        if (cameraIntervalTimerRunning) stringResource(R.string.ui_stop) else stringResource(R.string.ui_start),
                        selected = false,
                        enabled = enabled && (cameraIntervalTimerRunning || !running),
                        tag = if (cameraIntervalTimerRunning) "interval.camera.stop" else "interval.camera.start",
                        onClick = if (cameraIntervalTimerRunning) onStopCameraTimer else onStartCameraTimer,
                    )
                }
                Text(
                    if (cameraIntervalTimerRunning) {
                        "Running on the camera. Stop keeps the frames taken so far."
                    } else {
                        "Runs, or resumes, the camera's own interval timer with its menu settings" +
                            if (cameraIntervalTimer.shots > 0) ": ${cameraIntervalTimer.shots} shots." else "."
                    },
                    style = chromeStyle(11f, FontWeight.Normal),
                    color = LiveDesign.faint,
                )
            }
        }
    }
}

/**
 * The sequence badge (frames taken and the time to the next frame, as the Interval tab's display
 * options say) and, outside a sequence, how long a Bulb or Time exposure has been open (#459; iOS
 * `ExposureClockBadge`). Never takes touches.
 */
@Composable
internal fun ExposureClockBadge(
    running: Boolean,
    overlayLabel: () -> String?,
    openShutterSince: Long?,
    modifier: Modifier = Modifier,
) {
    if (!running && openShutterSince == null) return
    var tick by remember { mutableStateOf(0L) }
    LaunchedEffect(running, openShutterSince) {
        while (true) {
            tick++
            kotlinx.coroutines.delay(500)
        }
    }
    val text =
        tick.let {
            if (running) {
                overlayLabel()
            } else {
                openShutterSince?.let { since ->
                    "Open " + NikonClockText.elapsed((System.nanoTime() / 1_000_000 - since) / 1000.0)
                }
            }
        } ?: return
    Text(
        text,
        style = chromeStyle(12f, FontWeight.SemiBold, mono = true),
        color = LiveDesign.text,
        modifier =
            modifier
                .testTag("monitor.exposureClock")
                .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                .padding(horizontal = 10.dp, vertical = 5.dp),
        maxLines = 1,
    )
}

/**
 * Red night display (#459): modulates what the monitor draws under it by red, keeping touches
 * below. A feed on the GPU path draws in its own surface, which the filter does not reach.
 * [verify-on-HW]
 */
@Composable
internal fun RedNightDisplayOverlay(modifier: Modifier = Modifier) {
    Box(modifier.drawBehind { drawRect(Color.Red, blendMode = BlendMode.Modulate) })
}

/** "About 38.1 s for 20 frames: a 0.7 s clip at 30 fps." (iOS `NikonIntervalFooter.estimate`). */
internal fun intervalEstimate(settings: NikonIntervalSequence.Settings, cameraExposure: Double?): String {
    val frames = settings.plannedFrames(cameraExposure) ?: return "Runs until you stop it."
    val seconds = settings.estimatedSeconds(cameraExposure) ?: return "Runs until you stop it."
    val clip = settings.clipSeconds(cameraExposure) ?: return "Runs until you stop it."
    return "About ${NikonClockText.duration(seconds)} for $frames frame${if (frames == 1) "" else "s"}: " +
        "a ${NikonClockText.duration(clip)} clip at 30 fps."
}

@Composable
private fun IntervalStepRow(
    title: String,
    field: NikonIntervalSequence.Field,
    settings: NikonIntervalSequence.Settings,
    enabled: Boolean,
    onStep: (NikonIntervalSequence.Field, Int) -> Unit,
) {
    val options = NikonIntervalSequence.options(field)
    val value = settings.value(field)
    FocusStackRow(title, enabled = enabled) {
        TimerShotsStepButton("\u2212", enabled = enabled && value > options.first() + 1e-9) { onStep(field, -1) }
        Text(
            settings.label(field),
            style = chromeStyle(15f, FontWeight.SemiBold, mono = true),
            color = LiveDesign.text,
            modifier = Modifier.width(84.dp).testTag("interval.${field.key}"),
            maxLines = 1,
        )
        TimerShotsStepButton("+", enabled = enabled && value < options.last() - 1e-9) { onStep(field, 1) }
    }
}

@Composable
private fun IntervalSwitchRow(title: String, on: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    FocusStackRow(title, enabled = true) {
        FocusStackChip(if (on) stringResource(R.string.ui_on) else stringResource(R.string.ui_off), selected = on, enabled = true, tag = tag) { onChange(!on) }
    }
}

@Composable
private fun FocusStackRow(
    title: String,
    enabled: Boolean,
    content: @Composable () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(LiveDesign.background.copy(alpha = 0.28f), ChromeShape)
            .border(1.dp, LiveDesign.hairline, ChromeShape)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .alpha(if (enabled) 1f else 0.35f),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = chromeStyle(12f, FontWeight.SemiBold).copy(letterSpacing = 1.sp),
            color = LiveDesign.muted,
            maxLines = 1,
        )
        Box(Modifier.weight(1f))
        content()
    }
}

@Composable
private fun FocusStackChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .testTag(tag)
            .background(
                if (selected) LiveDesign.accent.copy(alpha = 0.18f) else LiveDesign.background.copy(alpha = 0.4f),
                ChromeShape,
            )
            .border(1.dp, if (selected) LiveDesign.accent else LiveDesign.hairline, ChromeShape)
            .chromeClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .alpha(if (enabled) 1f else 0.4f),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = chromeStyle(12f, FontWeight.SemiBold).copy(letterSpacing = 0.5.sp),
            color = if (selected) LiveDesign.accent else LiveDesign.text,
            maxLines = 1,
        )
    }
}

/**
 * The Image-quality dual-drum panel (iOS `QualityPickerPanel`, on the shared value drum): a RAW
 * On/Off drum with the NEF compression chips beneath, beside a JPEG/HEIF tier wheel
 * with the ★ optimal-quality toggle. The pair composes one image-quality
 * write; NEF compression writes its own property. Turning the last active
 * half off bounces the other half back on.
 */
@Composable
internal fun QualityPickerPanelBody(
    picker: MonitorPickerPresentation,
    nefCompression: String?,
    onSelect: (CommandControlRequest, String) -> Unit,
    onDismiss: () -> Unit,
    /** The body's advertised NEF compressions; the ladder is only a fallback (#274). */
    nefOptions: List<String> = StillPickerLadders.NEF_OPTIONS,
    controlsEnabled: Boolean = true,
    chromeless: Boolean = false,
) {
    val qualityRequest = picker.modes.first().request
    // Seed once from the camera (never re-read per frame — the wheels would
    // jog mid-spin like every other drum).
    var config by remember(picker.kind) {
        mutableStateOf(
            StillQualityConfig.parse(qualityRequest.currentValue)
                ?: StillQualityConfig(rawEnabled = true, tier = "Fine", starred = false),
        )
    }
    var lastApplied by remember(picker.kind) {
        mutableStateOf(qualityRequest.currentValue)
    }

    fun applyIfChanged() {
        if (!controlsEnabled) return
        val label = config.compressionLabel() ?: return
        if (label == lastApplied) return
        lastApplied = label
        onSelect(qualityRequest, label)
    }

    Column(
        Modifier
            .then(if (chromeless) Modifier.fillMaxWidth() else Modifier.fillMaxSize()
                .monitorMaterial(MonitorMaterial.Expanded, ChromeShape)
                .border(1.dp, LiveDesign.hairlineStrong, ChromeShape)
                .padding(horizontal = 20.dp, vertical = 14.dp)),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!chromeless) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Text(
                        picker.title,
                        style = chromeStyle(18f, FontWeight.ExtraBold).copy(letterSpacing = 2.sp),
                        color = LiveDesign.text,
                        maxLines = 1,
                    )
                    Text(
                        picker.subtitle.uppercase(),
                        style =
                            chromeStyle(11f, FontWeight.SemiBold, mono = true)
                                .copy(letterSpacing = 1.5.sp),
                        color = LiveDesign.faint,
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
                PanelCloseButton(onDismiss)
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                // Short landscape panels scroll rather than clipping the chips.
                .then(if (chromeless) Modifier else Modifier.verticalScroll(rememberScrollState())),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // RAW half: On/Off drum + NEF compression, parked while RAW is off.
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                QualityColumnCaption(stringResource(R.string.ui_raw))
                CaptureDrumWheel(
                    options = listOf("On", "Off"),
                    selection = if (config.rawEnabled) stringResource(R.string.settings_auto_usb_connect_on) else stringResource(R.string.settings_auto_usb_connect_off),
                    interactive = controlsEnabled,
                    onSelect = { settled ->
                        if (!controlsEnabled) return@CaptureDrumWheel
                        val enabled = settled == "On"
                        if (enabled == config.rawEnabled) return@CaptureDrumWheel
                        config =
                            if (!enabled && config.tier == StillQualityConfig.TIER_OFF) {
                                // Dropping RAW with the tier off would select
                                // nothing — bounce the tier on.
                                config.copy(rawEnabled = false, tier = "Fine")
                            } else {
                                config.copy(rawEnabled = enabled)
                            }
                        applyIfChanged()
                    },
                )
                Column(
                    Modifier
                        .fillMaxWidth()
                        .alpha(if (config.rawEnabled) 1f else 0.35f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    nefOptions.forEach { option ->
                        QualityOptionChip(
                            label = option,
                            active = nefCompression == option,
                            enabled = controlsEnabled && config.rawEnabled,
                        ) {
                            onSelect(
                                CommandControlRequest(
                                    title = "NEF",
                                    control = CameraControl.STILL_RAW_COMPRESSION,
                                    currentValue = nefCompression ?: option,
                                    options = nefOptions,
                                ),
                                option,
                            )
                        }
                    }
                }
            }
            // JPEG/HEIF half: tier drum + the ★ optimal-quality toggle.
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                QualityColumnCaption(stringResource(R.string.ui_jpeg_heif))
                CaptureDrumWheel(
                    options = StillQualityConfig.TIER_OPTIONS,
                    selection = config.tier,
                    interactive = controlsEnabled,
                    onSelect = { settled ->
                        if (!controlsEnabled) return@CaptureDrumWheel
                        if (settled == config.tier) return@CaptureDrumWheel
                        config =
                            if (settled == StillQualityConfig.TIER_OFF) {
                                if (!config.rawEnabled) {
                                    // Tier off with RAW off — bounce RAW on.
                                    config.copy(
                                        rawEnabled = true,
                                        tier = settled,
                                        starred = false,
                                    )
                                } else {
                                    config.copy(tier = settled, starred = false)
                                }
                            } else {
                                config.copy(tier = settled)
                            }
                        applyIfChanged()
                    },
                )
                val starEnabled = controlsEnabled && config.tier != StillQualityConfig.TIER_OFF
                Box(Modifier.fillMaxWidth().alpha(if (starEnabled) 1f else 0.35f)) {
                    QualityOptionChip(
                        label = stringResource(R.string.ui_optimal_quality),
                        active = config.starred,
                        enabled = starEnabled,
                    ) {
                        config = config.copy(starred = !config.starred)
                        applyIfChanged()
                    }
                }
            }
        }
    }
}

@Composable
private fun QualityColumnCaption(caption: String) {
    Text(
        caption,
        style = chromeStyle(11f, FontWeight.SemiBold, mono = true).copy(letterSpacing = 1.5.sp),
        color = LiveDesign.faint,
        maxLines = 1,
    )
}

@Composable
private fun QualityOptionChip(
    label: String,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(
                if (active) LiveDesign.accentDim else LiveDesign.background.copy(alpha = 0.28f),
                ChromeShape,
            )
            .border(
                1.dp,
                if (active) LiveDesign.accent else LiveDesign.hairline,
                ChromeShape,
            )
            .chromeClickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = chromeStyle(12f, FontWeight.SemiBold),
            color = if (active) LiveDesign.accent else LiveDesign.muted,
            maxLines = 1,
        )
    }
}
