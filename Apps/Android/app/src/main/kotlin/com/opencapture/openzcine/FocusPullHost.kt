package com.opencapture.openzcine

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import com.opencapture.monitorui.MonitorScopeStoredCenter
import com.opencapture.opencine.cameracontrols.MonitorFocusPullMarks
import com.opencapture.opencine.cameracontrols.MonitorFocusPullPanelActions
import com.opencapture.opencine.cameracontrols.MonitorFocusPullPanelState
import com.opencapture.opencine.cameracontrols.MonitorFocusPullPlacedMark
import com.opencapture.opencine.cameracontrols.MonitorFocusPullSetup
import com.opencapture.opencine.cameracontrols.MonitorFocusPullTransport
import com.opencapture.opencine.cameracontrols.MonitorOperatorFocusAccessoryViews
import com.opencapture.opencine.nikon.LiveFocusInfo
import com.opencapture.opencine.nikon.NikonFocusPullDriver
import com.opencapture.opencine.nikon.NikonFocusPullMode
import com.opencapture.opencine.nikon.NikonFocusPullPlan
import com.opencapture.opencine.nikon.NikonFocusPullPoint
import com.opencapture.opencine.nikon.NikonFocusPullRoute
import com.opencapture.opencine.nikon.NikonFocusPullRun
import com.opencapture.opencine.runtime.nativeFeedContentRect
import com.opencapture.openzcine.settings.LocalFramingAssistConfiguration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Focus pull between AF points (#437) on the monitor: the Focus Panel's marks and transport, and
 * the pull a [NikonFocusPullDriver] runs. One per camera session; marks and the panel's place last
 * for the session. Twin of the iOS `NativeAppModel` focus pull extension.
 */
@Stable
internal class FocusPullHost {
    private val plan = NikonFocusPullPlan()
    private var planVersion by mutableIntStateOf(0)
    private var driver: NikonFocusPullDriver? by mutableStateOf(null)

    var mode: NikonFocusPullMode by mutableStateOf(NikonFocusPullMode.SEQUENCE)
    var expanded: Boolean by mutableStateOf(false)

    /** Taps on the picture add marks instead of moving the AF point. */
    var addingPoints: Boolean by mutableStateOf(false)
    var status: NikonFocusPullRun.Status? by mutableStateOf(null)
        private set
    var missed: List<Int> by mutableStateOf(emptyList())
        private set
    var panelCenter: MonitorScopeStoredCenter? by mutableStateOf(null)
    var panelPortraitCenter: MonitorScopeStoredCenter? by mutableStateOf(null)

    /** The marks, read so a change recomposes whoever drew them. */
    val points: List<NikonFocusPullPoint>
        get() {
            planVersion
            return plan.points
        }

    val running: Boolean get() = driver != null

    /** The mark the pull is on or heading to. */
    val activeIndex: Int?
        get() =
            when (val s = status) {
                is NikonFocusPullRun.Status.Moving -> s.index
                is NikonFocusPullRun.Status.Landing -> s.index
                is NikonFocusPullRun.Status.Holding -> s.index
                is NikonFocusPullRun.Status.WaitingForNext -> s.index
                else -> null
            }

    /** A tap with Add points on, in camera coordinate fractions. */
    fun add(x: Double, y: Double) = edit { add(x, y) }

    fun move(id: Int, x: Double, y: Double) = edit { move(id, x, y) }

    /** The switch went off: setup closes and a running pull stops. */
    fun disable() {
        addingPoints = false
        expanded = false
        stop()
    }

    fun panelState(unavailable: String?): MonitorFocusPullPanelState {
        val active = activeIndex
        val marks =
            points.mapIndexed { index, point ->
                MonitorFocusPullPanelState.Mark(
                    id = point.id,
                    hold = NikonFocusPullPlan.holdLabel(point.hold),
                    active = index == active,
                    missed = index in missed,
                )
            }
        return MonitorFocusPullPanelState(
            modes = NikonFocusPullMode.entries.map { it.label },
            mode = mode.ordinal,
            marks = marks,
            holds = NikonFocusPullPlan.HOLD_OPTIONS.map(NikonFocusPullPlan::holdLabel),
            newHold = NikonFocusPullPlan.holdLabel(plan.newHold),
            addingPoints = addingPoints,
            running = running,
            status = focusPullStatusLine(status, marks.size, mode),
            unavailable = if (running) null else unavailable,
            capacity = NikonFocusPullPlan.MAX_POINTS,
        )
    }

    fun actions(run: () -> Unit): MonitorFocusPullPanelActions =
        MonitorFocusPullPanelActions(
            selectMode = { index -> NikonFocusPullMode.entries.getOrNull(index)?.let { mode = it } },
            setAddingPoints = { addingPoints = it },
            setHold = { id, label -> NikonFocusPullPlan.hold(label)?.let { hold -> edit { setHold(hold, id) } } },
            setNewHold = { label -> NikonFocusPullPlan.hold(label)?.let { hold -> edit { setNewHold(hold) } } },
            remove = { id -> edit { remove(id) } },
            clear = { edit { removeAll() } },
            run = run,
            next = { driver?.nextMark() },
            stop = ::stop,
            expand = { expanded = it },
        )

    /**
     * Starts a pull on [scope] through [driver]. False when one runs, there is no mark or the route
     * cannot run. [onFailed] gets the reason when the pull ends on a refusal.
     */
    fun start(
        scope: CoroutineScope,
        driver: NikonFocusPullDriver,
        route: NikonFocusPullRoute,
        focusMode: () -> String?,
        coordinateSpace: () -> Pair<Int, Int>?,
        onFailed: (String) -> Unit,
    ): Boolean {
        if (running) return false
        val run = NikonFocusPullRun.start(plan, route, mode) ?: return false
        addingPoints = false
        expanded = false
        missed = emptyList()
        status = run.status
        this.driver = driver
        scope.launch {
            val outcome =
                try {
                    driver.drive(run, focusMode, coordinateSpace) { publish(run) }
                } finally {
                    this@FocusPullHost.driver = null
                    publish(run)
                }
            if (outcome is NikonFocusPullRun.Outcome.Failed) onFailed(outcome.reason)
        }
        return true
    }

    fun stop() {
        driver?.cancel()
    }

    /** Every presented live view frame, so a mark lands when AF stops driving. */
    fun onFrame(focus: LiveFocusInfo?) {
        driver?.onFrame(focus)
    }

    /** The Focus Panel on the shared live surface. */
    fun accessory(unavailable: String?, run: () -> Unit): MonitorOperatorFocusAccessoryViews {
        val state = panelState(unavailable)
        val actions = actions(run)
        return MonitorOperatorFocusAccessoryViews(
            isExpanded = expanded,
            active = running,
            expanded = { MonitorFocusPullSetup(state, actions) },
            compact = { MonitorFocusPullTransport(state, actions) },
            storePosition = { center, portrait ->
                if (portrait) panelPortraitCenter = center else panelCenter = center
            },
            position = panelCenter,
            positionPortrait = panelPortraitCenter,
        )
    }

    private fun edit(change: NikonFocusPullPlan.() -> Unit) {
        if (running) return
        plan.change()
        planVersion += 1
    }

    private fun publish(run: NikonFocusPullRun) {
        val next = run.status
        if (status != next) status = next
        if (missed != run.missed) missed = run.missed
    }
}

/** Why Run is off, or null when a pull can start. Twin of iOS `focusPullUnavailable`. */
internal fun focusPullUnavailable(
    relayed: Boolean,
    connectedCamera: Boolean,
    route: NikonFocusPullRoute,
): String? =
    when {
        relayed -> "Focus pull runs on the phone connected to the camera."
        !connectedCamera -> "Focus pull needs a connected camera."
        route is NikonFocusPullRoute.Unavailable -> route.reason
        else -> null
    }

/** The transport's one line. Twin of iOS `NativeAppModel.focusPullStatusLine`. */
internal fun focusPullStatusLine(status: NikonFocusPullRun.Status?, marks: Int, mode: NikonFocusPullMode): String =
    when (status) {
        null, is NikonFocusPullRun.Status.Finished ->
            when {
                marks == 0 -> "Add points, then tap the picture to place marks."
                mode == NikonFocusPullMode.PULL -> "$marks marks. Run pulls to mark 1; Next pulls to each after."
                else -> "$marks marks. Run pulls through them with each hold."
            }
        NikonFocusPullRun.Status.Preparing -> "Switching to AF-F for the pull."
        is NikonFocusPullRun.Status.Moving -> "Pulling to mark ${status.index + 1} of $marks."
        is NikonFocusPullRun.Status.Landing -> "Landing mark ${status.index + 1} of $marks."
        is NikonFocusPullRun.Status.Holding -> "Holding mark ${status.index + 1} of $marks. Next skips the hold."
        is NikonFocusPullRun.Status.WaitingForNext -> "On mark ${status.index + 1} of $marks. Next pulls on."
        NikonFocusPullRun.Status.Restoring -> "Putting AF-S back."
    }

/**
 * The presented picture in an overlay's own coordinates (dp), with its mirroring: where a mark's
 * camera fractions draw, and where a dropped mark lands back in the camera's frame. The AF box
 * overlay maps camera coordinates the same way.
 */
internal data class FocusPullFeedFrame(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val mirrored: Boolean = false,
    val mirroredVertical: Boolean = false,
) {
    fun screen(x: Double, y: Double): Pair<Float, Float> {
        val fx = if (mirrored) 1 - x else x
        val fy = if (mirroredVertical) 1 - y else y
        return (left + fx * width).toFloat() to (top + fy * height).toFloat()
    }

    fun unit(x: Float, y: Float): Pair<Double, Double>? {
        if (width <= 0f || height <= 0f) return null
        val fx = ((x - left) / width).toDouble()
        val fy = ((y - top) / height).toDouble()
        return (if (mirrored) 1 - fx else fx) to (if (mirroredVertical) 1 - fy else fy)
    }
}

/** The pull's marks over the presented picture, in the camera's frame like the AF box. */
@Composable
internal fun FocusPullMarksOverlay(
    host: FocusPullHost,
    presentationState: LiveFeedPresentationState,
    configuration: LocalFramingAssistConfiguration,
    aspectFill: Boolean,
) {
    val points = host.points
    if (points.isEmpty()) return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val content =
            with(density) {
                nativeFeedContentRect(
                    containerWidth = maxWidth.toPx(),
                    containerHeight = maxHeight.toPx(),
                    sourceWidth = presentationState.sourceWidth,
                    sourceHeight = presentationState.sourceHeight,
                    aspectFill = aspectFill,
                )
            } ?: return@BoxWithConstraints
        val feed =
            liveOverlayFeedRect(
                content = content,
                horizontalPresentationScale = configuration.horizontalPresentationScale,
                verticalPresentationScale = configuration.verticalPresentationScale,
            ) ?: return@BoxWithConstraints
        val scale = density.density
        val frame =
            FocusPullFeedFrame(
                left = feed.left / scale,
                top = feed.top / scale,
                width = feed.width / scale,
                height = feed.height / scale,
                mirrored = configuration.mirrorsHorizontally,
                mirroredVertical = configuration.flipsVertically,
            )
        val active = host.activeIndex
        val missed = host.missed
        MonitorFocusPullMarks(
            marks =
                points.mapIndexed { index, point ->
                    val (x, y) = frame.screen(point.x, point.y)
                    MonitorFocusPullPlacedMark(point.id, index + 1, x, y, index == active, index in missed)
                },
            draggable = !host.running,
            onMove = { id, x, y -> frame.unit(x, y)?.let { (ux, uy) -> host.move(id, ux, uy) } },
        )
    }
}
