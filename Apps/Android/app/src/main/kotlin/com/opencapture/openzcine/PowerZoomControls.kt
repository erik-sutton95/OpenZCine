package com.opencapture.openzcine

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opencapture.monitorui.MonitorMaterial
import com.opencapture.monitorui.monitorMaterial
import com.opencapture.opencine.nikon.CameraPropertySnapshot
import com.opencapture.opencine.nikon.CameraSession
import com.opencapture.opencine.nikon.NikonHiResZoom
import com.opencapture.opencine.nikon.NikonPowerZoom
import com.opencapture.opencine.nikon.PowerZoomDirection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Whether the W / T rocker belongs on the monitor (iOS `showsPowerZoom`): a connected camera with
 * a power zoom lens, never the demo or a relay watcher, who see the picture but do not drive it.
 */
internal fun powerZoomVisible(
    snapshot: CameraPropertySnapshot,
    connected: Boolean,
    demo: Boolean,
    relay: Boolean,
): Boolean = connected && !demo && !relay && snapshot.powerZoomLens == true

/** Whether the HI-RES switch belongs on the monitor (iOS `showsHiResZoom`): the body reports it. */
internal fun hiResZoomVisible(
    snapshot: CameraPropertySnapshot,
    connected: Boolean,
    demo: Boolean,
    relay: Boolean,
): Boolean = connected && !demo && !relay && snapshot.hiResZoom != null

/** Shown when the body answers the drive start with anything but OK. */
internal const val POWER_ZOOM_REFUSED_NOTE = "The camera did not start the power zoom."

/**
 * Hold-to-drive power zoom (iOS `startPowerZoom` / `stopPowerZoom`). Every start and stop joins
 * the one before it, so a quick press and release reach the camera in order. A release stops the
 * lens and then refreshes the properties once: the body answers OK whenever a PZ lens is mounted,
 * so the focal length readout is the proof that the lens moved.
 */
internal class PowerZoomController(private val session: CameraSession) {
    private val _held = MutableStateFlow<PowerZoomDirection?>(null)

    /** The direction being driven, or null at rest. */
    val held: StateFlow<PowerZoomDirection?> = _held

    private val _speed = MutableStateFlow(NikonPowerZoom.DEFAULT_SPEED)

    /** Drive speed in the body menu's steps, -5 to +5. */
    val speed: StateFlow<Int> = _speed

    /** Fired once when the camera refuses a start. */
    var onRefused: ((String) -> Unit)? = null

    private var tail: Job? = null

    /** A released rocker still owns the lens until its queued stop completes. */
    val isBusy: Boolean get() = _held.value != null || tail?.isActive == true

    fun setSpeed(speed: Int) {
        _speed.value = NikonPowerZoom.clampedSpeed(speed)
    }

    fun start(scope: CoroutineScope, direction: PowerZoomDirection) {
        if (_held.value == direction) return
        _held.value = direction
        val speed = _speed.value
        chain(scope) {
            try {
                session.powerZoom(direction, speed)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (_held.value == direction) _held.value = null
                onRefused?.invoke(POWER_ZOOM_REFUSED_NOTE)
            }
        }
    }

    /** Stops the lens; a release with nothing held sends nothing. */
    fun stop(scope: CoroutineScope) {
        if (_held.value == null) return
        _held.value = null
        val speed = _speed.value
        chain(scope) {
            try {
                session.powerZoom(null, speed)
                session.refreshProperties()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // A stop the body refuses leaves nothing to undo: the poll shows where the lens is.
            }
        }
    }

    private fun chain(scope: CoroutineScope, block: suspend () -> Unit) {
        val previous = tail
        tail = scope.launch {
            previous?.join()
            block()
        }
    }
}

/**
 * Power zoom T / speed / W for a PZ lens and the HI-RES switch, sized for the 44 dp accessory
 * beside REC. Hold to drive, release to stop; leaving the screen also stops the lens.
 */
@Composable
internal fun PowerZoomRocker(
    showsZoom: Boolean,
    showsHiRes: Boolean,
    held: PowerZoomDirection?,
    speed: Int,
    hiResOn: Boolean,
    recording: Boolean,
    enabled: Boolean,
    onStart: (PowerZoomDirection) -> Unit,
    onStop: () -> Unit,
    onSpeed: (Int) -> Unit,
    onToggleHiRes: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val stop by rememberUpdatedState(onStop)
    DisposableEffect(Unit) { onDispose { stop() } }
    Column(
        modifier
            .alpha(if (enabled) 1f else 0.55f)
            .monitorMaterial(MonitorMaterial.Compact, RoundedCornerShape(22.dp))
            .padding(vertical = 8.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showsZoom) {
            PowerZoomHoldKey(PowerZoomDirection.TELE, held, enabled, onStart, onStop)
            PowerZoomSpeedKey(speed, enabled, onSpeed)
            PowerZoomHoldKey(PowerZoomDirection.WIDE, held, enabled, onStart, onStop)
        }
        if (showsHiRes) {
            Box(
                Modifier
                    .size(width = 40.dp, height = 26.dp)
                    .alpha(if (recording) 0.55f else 1f)
                    .pointerInput(enabled) {
                        if (enabled) detectTapGestures(onTap = { onToggleHiRes() })
                    }
                    .semantics {
                        role = Role.Switch
                        contentDescription = "Hi-Res Zoom"
                        stateDescription = if (hiResOn) "On" else "Off"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "HI-RES",
                    color = if (hiResOn) LiveDesign.accent else LiveDesign.muted,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

@Composable
private fun PowerZoomHoldKey(
    direction: PowerZoomDirection,
    held: PowerZoomDirection?,
    enabled: Boolean,
    onStart: (PowerZoomDirection) -> Unit,
    onStop: () -> Unit,
) {
    val active = held == direction
    val start by rememberUpdatedState(onStart)
    val stop by rememberUpdatedState(onStop)
    Box(
        Modifier
            .size(40.dp)
            .background(if (active) LiveDesign.accentDim else Color.White.copy(alpha = 0.08f), CircleShape)
            .pointerInput(enabled, direction) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onPress = {
                        start(direction)
                        // A cancelled press (a dialog, the slot closing) stops the lens as well.
                        tryAwaitRelease()
                        stop()
                    },
                )
            }
            .semantics {
                role = Role.Button
                contentDescription = if (direction == PowerZoomDirection.TELE) "Zoom in" else "Zoom out"
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (direction == PowerZoomDirection.TELE) "T" else "W",
            color = if (active) LiveDesign.accent else LiveDesign.text,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun PowerZoomSpeedKey(speed: Int, enabled: Boolean, onSpeed: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier
                .size(width = 36.dp, height = 30.dp)
                .pointerInput(enabled) {
                    if (enabled) detectTapGestures(onTap = { open = true })
                }
                .semantics {
                    role = Role.DropdownList
                    contentDescription = "Power zoom speed ${NikonPowerZoom.speedLabel(speed)}"
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(stringResource(R.string.ui_spd), color = LiveDesign.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
            Text(
                NikonPowerZoom.speedLabel(speed),
                color = LiveDesign.text,
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            NikonPowerZoom.SPEEDS.reversed().forEach { value ->
                DropdownMenuItem(
                    text = { Text(NikonPowerZoom.speedLabel(value)) },
                    onClick = {
                        onSpeed(value)
                        open = false
                    },
                )
            }
        }
    }
}
