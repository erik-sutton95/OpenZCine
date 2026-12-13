package com.opencapture.openzcine

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.opencapture.monitorui.MonitorDurationDial
import com.opencapture.monitorui.MonitorIcon
import com.opencapture.monitorui.MonitorPalette
import com.opencapture.monitorui.MonitorType
import com.opencapture.monitorui.monitorMaterial
import com.opencapture.opencine.cameracontrols.ModeBar
import com.opencapture.opencine.cameracontrols.chromeClickable

/** Display-only projection of the shared Swift controller. No position or timing policy lives here. */
internal data class FocusRackViewState(
    val canChangeFocusMode: Boolean = false, val reconnectRequired: Boolean = false,
    val modeSwitchPending: Boolean = false, val afSettingsPending: Boolean = false, val afSettingsRestoring: Boolean = false,
    val canYieldToPhotoFocus: Boolean = false,
    val afSettingsFailure: String? = null,
    val phase: String = "idle", val phaseTitle: String = "", val playbackDetail: String? = null,
    val message: String = "Connect a camera to set focus marks.",
    val recovery: String? = null, val error: String? = null, val admissionMessage: String? = null,
    val position: Int? = null, val marks: List<FocusRackMarkViewState> = emptyList(),
    val fromMark: String = "A", val toMark: String = "B", val duration: Double = 3.0,
    val delay: Double = 0.0, val easing: String = "linear", val durationMode: String = "timed",
    val estimatedDuration: Double? = null, val timingWarning: String? = null,
    val timingWarningIsEstimate: Boolean = false,
    val primaryTitle: String = "Set A and B", val primaryEnabled: Boolean = false,
    val primaryDetail: String? = null,
    val pullAToB: FocusRackActionViewState? = null, val pullBToA: FocusRackActionViewState? = null,
    val calibration: FocusRackActionViewState? = null,
    val preparationRecommended: Boolean = false, val preparingLens: Boolean = false,
    val playbackInstruction: String? = null,
    val canResume: Boolean = false, val referenceValid: Boolean = false,
    val canGoToA: Boolean = false, val canGoToB: Boolean = false,
    val canCaptureA: Boolean = false, val canCaptureB: Boolean = false, val canNudge: Boolean = false, val canEdit: Boolean = false,
    val canReset: Boolean = false, val canAutofocus: Boolean = false, val canPause: Boolean = false, val canStop: Boolean = false, val active: Boolean = false,
    val completed: Int = 0, val total: Int = 0,
    val remainingDelay: Double = 0.0, val recording: Boolean? = null,
    val nudgeProgress: FocusRackNudgeProgressViewState? = null,
) {
    fun blocksOtherFocus(confirmedPhoto: Boolean = false): Boolean =
        active || modeSwitchPending || reconnectRequired ||
            (afSettingsPending && !(confirmedPhoto && canYieldToPhotoFocus))
}

/** Acknowledged setup progress supplied by Swift, never estimated by the shell. */
internal data class FocusRackNudgeProgressViewState(val towardNear: Boolean, val steps: Int, val percent: Int)
internal data class FocusRackActionViewState(val title: String, val detail: String?, val enabled: Boolean,
    val disabledReason: String? = null)
internal data class FocusRackMarkViewState(val id: String, val position: Int, val revision: Long,
    val frameSequence: Long)
internal data class FocusRackTimingViewState(val name: String, val json: String)

/** Only edited fields cross the queued boundary; Swift merges and validates them. */
internal data class FocusRackTimingEdit(val duration: String? = null, val delay: String? = null,
    val easing: String? = null, val durationMode: String? = null, val reverse: Boolean? = null)

/** TIMED shares the Focus Panel's bounds, drag gesture and placement. */
@Composable
internal fun FocusRackPanel(
    state: FocusRackViewState, thumbnails: Map<String, Bitmap>, templates: List<FocusRackTimingViewState>,
    compact: Boolean, modes: List<String>, onMode: (Int) -> Unit,
    onExpanded: (Boolean) -> Unit, onCapture: (String) -> Unit, onNudge: (Boolean, Int) -> Unit,
    onTiming: (FocusRackTimingEdit) -> Unit, onPause: () -> Unit, onResume: () -> Unit,
    onStop: () -> Unit, onReset: () -> Unit, onSave: (String) -> Unit,
    onLoad: (FocusRackTimingViewState) -> Unit, onDelete: (FocusRackTimingViewState) -> Unit,
    setupEnabled: Boolean, onGoTo: (String) -> Unit, onRun: (String) -> Unit,
    onCalibrate: () -> Unit, onRetry: () -> Unit,
) {
    val editable = setupEnabled && !state.blocksOtherFocus() && state.afSettingsFailure == null
    val canSwitch = setupEnabled && state.canChangeFocusMode
    val status = rackStatus(state)
    val heading = MonitorType.text(11f, FontWeight.SemiBold)
    val caption = MonitorType.text(11f)
    val gap = Arrangement.spacedBy(8.dp)
    Column(
        Modifier.fillMaxSize().monitorMaterial(shape = ChromeShape).padding(if (compact) 7.dp else 10.dp)
            .testTag(if (compact) "focusRack.compact" else "focusRack.expanded"),
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.focus_rack_title), style = heading)
            Text(state.phaseTitle, style = heading, color = MonitorPalette.accent, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).testTag("focusRack.phase"))
            if (setupEnabled && (!compact || !state.active)) {
                Text(stringResource(if (compact) R.string.focus_rack_edit else R.string.action_done),
                    style = heading, color = MonitorPalette.accent, modifier = Modifier.testTag("focusRack.expand")
                        .chromeClickable { onExpanded(compact) }.padding(horizontal = 4.dp))
            }
        }
        if (!compact) {
            ModeBar(modes, modes.lastIndex, canSwitch, onSelect = onMode)
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).testTag("focusRack.setup"),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = gap,
            ) {
                if (state.afSettingsFailure != null) {
                    Text(state.afSettingsFailure, style = caption)
                    RackKey(stringResource(R.string.action_try_again), "retry", canSwitch, onClick = onRetry)
                }
                var towardNear by remember { mutableStateOf(true) }
                var options by remember { mutableStateOf(false) }
                var ramp by remember(editable) { mutableStateOf(false) }
                val timingEnabled = editable && state.canEdit
                Row(horizontalArrangement = gap) {
                    for (id in listOf("A", "B")) {
                        val saved = state.referenceValid && state.marks.any { it.id == id }
                        val canGo = editable && if (id == "A") state.canGoToA else state.canGoToB
                        val canSave = editable && if (id == "A") state.canCaptureA else state.canCaptureB
                        val saveLabel = stringResource(R.string.focus_rack_save_mark)
                        val description = stringResource(if (saved) R.string.focus_rack_saved else R.string.focus_rack_empty)
                        Box(
                            Modifier.size(44.dp).clip(ChromeShape).background(MonitorPalette.tile)
                                .testTag("focusRack.mark." + id)
                                .semantics {
                                    stateDescription = description
                                    if (canSave) customActions = listOf(CustomAccessibilityAction(saveLabel) {
                                        onCapture(id)
                                        true
                                    })
                                }
                                .chromeClickable(canGo || canSave, onLongClick = { if (canSave) onCapture(id) }) {
                                    if (!saved && canSave) onCapture(id) else if (saved && canGo) onGoTo(id)
                                }, contentAlignment = Alignment.Center,
                        ) {
                            thumbnails[id]?.takeIf { saved }?.let {
                                Image(it.asImageBitmap(), null, Modifier.matchParentSize().alpha(0.4f),
                                    contentScale = ContentScale.Crop)
                            }
                            Text(id, style = MonitorType.text(15f, FontWeight.Bold),
                                color = if (saved) MonitorPalette.accent else MonitorPalette.secondary)
                        }
                    }
                    Column(Modifier.weight(1f).height(44.dp).background(MonitorPalette.tile, ChromeShape)
                        .testTag("focusRack.ramp").chromeClickable(timingEnabled) { ramp = true },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text(stringResource(R.string.focus_rack_ramp), style = heading)
                        Text(seconds(state.duration), style = MonitorType.mono(12f))
                    }
                }
                if (ramp && timingEnabled) {
                    RackDialog({ ramp = false }) {
                        Text(stringResource(R.string.focus_rack_duration), style = heading)
                        MonitorDurationDial(state.duration, {
                            onTiming(FocusRackTimingEdit(duration = it.toString(), durationMode = "timed"))
                        }, Modifier.testTag("focusRack.duration"), 0.1..120.0, 0.1, ::seconds)
                        Text(stringResource(R.string.focus_rack_delay), style = heading)
                        MonitorDurationDial(state.delay, { onTiming(FocusRackTimingEdit(delay = it.toString())) },
                            Modifier.testTag("focusRack.delay"), 0.0..120.0, 0.1, ::seconds)
                        RackKey(stringResource(R.string.action_done), "done", true) { ramp = false }
                    }
                }
                Text(stringResource(R.string.focus_rack_tap_hold), style = caption, color = MonitorPalette.secondary)
                if (state.delay > 0) Text(stringResource(R.string.focus_rack_delay_value, seconds(state.delay)), style = caption)
                if (state.estimatedDuration != null && !state.active && !state.timingWarningIsEstimate &&
                    state.playbackDetail != null && state.playbackDetail != status) {
                    Text(state.playbackDetail, style = caption, modifier = Modifier.testTag("focusRack.estimate"))
                }
                ModeBar(listOf(stringResource(R.string.focus_rack_near), stringResource(R.string.focus_rack_far)),
                    if (towardNear) 0 else 1, editable) { towardNear = it == 0 }
                Row(horizontalArrangement = gap) {
                    for (steps in listOf(1, 10, 100)) {
                        RackKey(steps.toString(), "nudge." + steps, editable && state.canNudge, Modifier.weight(1f)) {
                            onNudge(towardNear, steps)
                        }
                    }
                }
                state.calibration?.let {
                    RackKey(stringResource(R.string.focus_rack_prepare), "calibrate", editable && it.enabled,
                        onClick = onCalibrate)
                    (it.disabledReason ?: it.detail)?.let { detail -> Text(detail, style = caption, color = MonitorPalette.secondary) }
                }
                Row(horizontalArrangement = gap) {
                    RackKey(stringResource(R.string.action_reset), "reset", editable && state.canReset,
                        Modifier.weight(1f), onClick = onReset)
                    RackKey(stringResource(R.string.focus_rack_options), "options", setupEnabled, Modifier.weight(1f)) {
                        options = !options
                    }
                }
                if (options) {
                    Text(stringResource(R.string.focus_rack_position, state.position?.toString() ?: "--"), style = caption)
                    if (state.message.isNotBlank()) Text(state.message, style = caption)
                    TimingTemplates(templates, timingEnabled, onSave, onLoad, onDelete)
                }
            }
        }
        Text(status, style = caption, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().testTag("focusRack.status"))
        Row(horizontalArrangement = gap) {
            if (state.active) {
                val stopping = state.phase == "stopping"
                if (state.phase == "paused") {
                    RackKey(stringResource(R.string.focus_rack_resume), "resume", setupEnabled && state.canResume,
                        Modifier.weight(1f), onClick = onResume)
                } else {
                    RackKey(stringResource(R.string.focus_rack_pause), "pause", !stopping && state.canPause,
                        Modifier.weight(1f), onClick = onPause)
                }
                RackKey(stringResource(R.string.focus_rack_stop), "stop", !stopping && state.canStop,
                    Modifier.weight(1f), onClick = onStop)
            } else {
                for ((direction, action) in listOf("aToB" to state.pullAToB, "bToA" to state.pullBToA)) {
                    val label = stringResource(if (direction == "aToB") R.string.focus_rack_forward else R.string.focus_rack_reverse)
                    RackKey(if (compact) label else action?.title ?: label, "pull." + direction,
                        editable && action?.enabled == true, Modifier.weight(1f), accent = true) { onRun(direction) }
                }
            }
        }
    }
}

@Composable
private fun rackStatus(state: FocusRackViewState): String {
    if (state.phase == "stopping") return state.phaseTitle
    state.recovery?.let { return it }
    state.afSettingsFailure?.let { return it }
    if (state.afSettingsRestoring) return stringResource(R.string.focus_rack_restoring)
    if (state.afSettingsPending) return stringResource(R.string.focus_rack_setting)
    state.error?.let { return it }
    if (state.phase == "countdown") return stringResource(R.string.focus_rack_starts, seconds(state.remainingDelay))
    state.timingWarning?.let { return it }
    state.nudgeProgress?.let {
        val direction = stringResource(if (it.towardNear) R.string.focus_rack_near else R.string.focus_rack_far)
        return stringResource(R.string.focus_rack_progress, direction, it.steps, it.percent)
    }
    if (state.preparingLens) return stringResource(R.string.focus_rack_preparing)
    if (state.marks.size < 2 && state.message.isNotBlank()) return state.message
    return state.playbackInstruction ?: state.playbackDetail ?: state.message
}

private fun seconds(value: Double): String = java.text.DecimalFormat("0.# s").format(value)

@Composable
private fun RackKey(
    title: String, id: String, enabled: Boolean, modifier: Modifier = Modifier,
    accent: Boolean = false, onClick: () -> Unit,
) {
    val highlighted = enabled && accent
    val fill = if (highlighted) MonitorPalette.accent else MonitorPalette.tile
    val luminance = 0.2126f * fill.red + 0.7152f * fill.green + 0.0722f * fill.blue
    Box(modifier.fillMaxWidth().heightIn(min = 44.dp).alpha(if (enabled) 1f else 0.4f)
        .background(fill, ChromeShape)
        .testTag("focusRack." + id).chromeClickable(enabled, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Text(title, style = MonitorType.text(12f, FontWeight.SemiBold), maxLines = 1,
            overflow = TextOverflow.Ellipsis, color = if (luminance > 0.6f) MonitorPalette.background else MonitorPalette.text)
    }
}

@Composable
private fun RackDialog(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.width(288.dp).monitorMaterial(shape = ChromeShape).verticalScroll(rememberScrollState()).padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content)
    }
}

@Composable
private fun TimingTemplates(
    templates: List<FocusRackTimingViewState>, enabled: Boolean, onSave: (String) -> Unit,
    onLoad: (FocusRackTimingViewState) -> Unit, onDelete: (FocusRackTimingViewState) -> Unit,
) {
    var saving by remember(enabled) { mutableStateOf(false) }
    var selected by remember(enabled) { mutableStateOf<FocusRackTimingViewState?>(null) }
    val saveTitle = stringResource(R.string.focus_rack_save_template)
    RackKey(saveTitle, "saveTemplate", enabled) { saving = true }
    templates.forEachIndexed { index, template ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RackKey(template.name, "template." + index, enabled, Modifier.weight(1f)) { selected = template }
            Box(Modifier.size(44.dp).testTag("focusRack.delete." + index).chromeClickable(enabled) { onDelete(template) },
                contentAlignment = Alignment.Center) {
                MonitorIcon(MonitorIcon.TRASH, stringResource(R.string.focus_rack_delete), Modifier.size(16.dp), MonitorPalette.text)
            }
        }
    }
    if (saving || selected != null) {
        fun dismiss() {
            saving = false
            selected = null
        }
        RackDialog(::dismiss) {
            val name = rememberTextFieldState()
            val label = stringResource(R.string.focus_rack_name)
            Text(if (saving) saveTitle else stringResource(R.string.focus_rack_confirm_load), style = MonitorType.text(12f))
            if (saving) {
                BasicTextField(name, lineLimits = TextFieldLineLimits.SingleLine, textStyle = MonitorType.text(13f),
                    cursorBrush = SolidColor(MonitorPalette.accent),
                    modifier = Modifier.fillMaxWidth().background(MonitorPalette.tile, ChromeShape).padding(12.dp)
                        .testTag("focusRack.name").semantics { contentDescription = label })
            } else {
                Text(stringResource(R.string.focus_rack_load_warning), style = MonitorType.text(11f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RackKey(stringResource(R.string.action_cancel), "cancel", true, Modifier.weight(1f), onClick = ::dismiss)
                RackKey(stringResource(if (saving) R.string.focus_rack_save else R.string.focus_rack_load),
                    "confirm", !saving || name.text.isNotBlank(), Modifier.weight(1f), accent = true) {
                    if (saving) onSave(name.text.toString()) else selected?.let(onLoad)
                    dismiss()
                }
            }
        }
    }
}
