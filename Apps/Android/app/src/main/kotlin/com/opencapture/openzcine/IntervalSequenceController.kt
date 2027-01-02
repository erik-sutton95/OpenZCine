package com.opencapture.openzcine

import android.content.Context
import com.opencapture.opencine.nikon.CameraSession
import com.opencapture.opencine.nikon.NikonCaptureSkip
import com.opencapture.opencine.nikon.NikonIntervalSequence
import com.opencapture.opencine.nikon.NikonOpenCaptureCompletion
import com.opencapture.opencine.nikon.NikonOpenCaptureInfo
import com.opencapture.opencine.nikon.NikonOpenCaptureRefusal
import com.opencapture.opencine.nikon.NikonOpenCaptureSort
import com.opencapture.opencine.nikon.StillReleasePoll
import com.opencapture.openzcine.bridge.SwiftCore
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Where the Interval tab keeps its presets and display options across launches. */
internal interface IntervalStore {
    fun string(key: String): String?

    fun putString(key: String, value: String)

    fun bool(key: String, default: Boolean): Boolean

    fun putBool(key: String, value: Boolean)

    /** Nothing kept: tests and previews. */
    class Memory : IntervalStore {
        private val values = mutableMapOf<String, Any>()

        override fun string(key: String): String? = values[key] as? String

        override fun putString(key: String, value: String) {
            values[key] = value
        }

        override fun bool(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default

        override fun putBool(key: String, value: Boolean) {
            values[key] = value
        }
    }

    companion object {
        fun of(context: Context): IntervalStore {
            val prefs = context.getSharedPreferences("openzcine.interval", Context.MODE_PRIVATE)
            return object : IntervalStore {
                override fun string(key: String): String? = prefs.getString(key, null)

                override fun putString(key: String, value: String) {
                    prefs.edit().putString(key, value).apply()
                }

                override fun bool(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)

                override fun putBool(key: String, value: Boolean) {
                    prefs.edit().putBoolean(key, value).apply()
                }
            }
        }
    }
}

/**
 * The Drive picker's Interval tab (#459; iOS `startIntervalSequence`): drives Core's
 * [NikonIntervalSequence.Run] over the session's still release on the app's own clock (release,
 * hold Bulb or Time open, wait, repeat), keeps presets and the display options, and runs the
 * body's own interval timer on bodies that have one. [verify-on-HW]
 */
internal class IntervalSequenceController(
    private val session: CameraSession,
    private val store: IntervalStore = IntervalStore.Memory(),
    private val clock: () -> Double = { System.nanoTime() / 1e9 },
    private val pollDelayMillis: Long = 350L,
    private val releaseTimeoutMillis: Long = 45_000L,
    transitions: () -> ByteArray? = {
        if (SwiftCore.isAvailable) SwiftCore.intervalExposureTransitions() else null
    },
) {
    /** What the footer and the monitor badge redraw from; [version] moves on every change. */
    data class State(val running: Boolean, val paused: Boolean, val pauseRequested: Boolean, val version: Int)

    private val _settings = MutableStateFlow(NikonIntervalSequence.Settings())
    val settings: StateFlow<NikonIntervalSequence.Settings> = _settings

    private val _state = MutableStateFlow(State(running = false, paused = false, pauseRequested = false, version = 0))
    val state: StateFlow<State> = _state

    private val _presets = MutableStateFlow(NikonIntervalSequence.decodePresets(store.string(PRESETS_KEY).orEmpty()))
    val presets: StateFlow<List<NikonIntervalSequence.Preset>> = _presets

    private val _showsCountdown = MutableStateFlow(store.bool(COUNTDOWN_KEY, true))
    val showsCountdown: StateFlow<Boolean> = _showsCountdown

    private val _showsProgress = MutableStateFlow(store.bool(PROGRESS_KEY, true))
    val showsProgress: StateFlow<Boolean> = _showsProgress

    private val _redNightDisplay = MutableStateFlow(store.bool(RED_NIGHT_KEY, false))

    /** The monitor seen through a red filter, for eyes adapted to the dark. */
    val redNightDisplay: StateFlow<Boolean> = _redNightDisplay

    private val _cameraIntervalTimer = MutableStateFlow<NikonOpenCaptureInfo?>(null)

    /** The body's own interval timer state; null when the body has none. */
    val cameraIntervalTimer: StateFlow<NikonOpenCaptureInfo?> = _cameraIntervalTimer

    private val _cameraIntervalTimerRunning = MutableStateFlow(false)

    /** This app started the body's interval timer and has not seen it end. */
    val cameraIntervalTimerRunning: StateFlow<Boolean> = _cameraIntervalTimerRunning

    /** The notice for a finished sequence, a failed frame or the body's run. */
    var onNote: ((String) -> Unit)? = null

    /** A sequence frame's release ended, so the shell can attribute its late card objects. */
    var onShotEnded: (() -> Unit)? = null

    /** The sequence ended; the shell reviews its last frame. */
    var onFinished: (() -> Unit)? = null

    /** The body's ShutterSpeed label now. */
    var cameraShutterLabel: () -> String? = { null }

    /** Returns only after the native write has confirmed the exact shutter bytes. */
    var applyShutter: suspend (String) -> Unit = { error("No shutter writer") }

    private var run: NikonIntervalSequence.Run? = null
    private var scope: CoroutineScope? = null
    private var waitJob: Job? = null
    // Wire order from OpenZCineCore.IntervalExposure. The controller adapts the coroutine
    // and monotonic clock. The same reducer decides admission, cancellation and close on iOS.
    private enum class Phase { PREPARING, QUEUED, INITIATING, EXPOSING, CLOSING, CANCELLED, STOPPING, DUE }
    private enum class Signal { CONFIRMED, BEGIN, ACCEPTED, STOP, CLOSE }

    private val table by lazy(transitions)
    private var exposure: Phase? = null
    private var acceptedAt: Double? = null
    private var releaseJob: Job? = null

    private fun advanceExposure(signal: Signal): Boolean {
        val phase = exposure ?: return false
        val row = phase.ordinal * Signal.entries.size
        val next = Phase.entries[checkNotNull(table)[row + signal.ordinal].toInt()]
        exposure = next
        return phase != next
    }

    private fun readoutClock(): Double {
        val since = (run?.phase as? NikonIntervalSequence.Phase.Exposing)?.since ?: return clock()
        return since + (acceptedAt?.let { (clock() - it).coerceAtLeast(0.0) } ?: 0.0)
    }

    val isRunning: Boolean get() = run?.isRunning == true

    /** The sequence section's status line; null before the first Start. */
    fun statusLabel(): String? = run?.statusLabel(readoutClock())

    /** The monitor badge while a sequence runs. */
    fun overlayLabel(): String? = run?.overlayLabel(readoutClock(), _showsCountdown.value, _showsProgress.value)

    fun setGap(label: String) {
        if (isRunning) return
        val index = GAP_OPTIONS.indexOf(label).takeIf { it >= 0 } ?: return
        _settings.value = _settings.value.setting(NikonIntervalSequence.Field.GAP, NikonIntervalSequence.waitOptions[index])
    }

    fun step(field: NikonIntervalSequence.Field, delta: Int) {
        if (!isRunning) _settings.value = _settings.value.stepping(field, delta)
    }

    fun setShutter(shutter: NikonIntervalSequence.Shutter) {
        if (!isRunning) _settings.value = _settings.value.withShutter(shutter)
    }

    fun setFinish(finish: NikonIntervalSequence.Finish) {
        if (!isRunning) _settings.value = _settings.value.withFinish(finish)
    }

    fun setSpacing(spacing: NikonIntervalSequence.Spacing) {
        if (!isRunning) _settings.value = _settings.value.withSpacing(spacing)
    }

    /** Saves the current settings as a preset named after them. */
    fun savePreset() {
        val preset = NikonIntervalSequence.Preset.of(_settings.value.summary, _settings.value) ?: return
        storePresets(NikonIntervalSequence.savingPreset(preset, _presets.value))
        onNote?.invoke("Saved preset ${preset.name}.")
    }

    fun applyPreset(preset: NikonIntervalSequence.Preset) {
        if (!isRunning) _settings.value = preset.settings
    }

    fun deletePreset(name: String) {
        storePresets(NikonIntervalSequence.removingPreset(name, _presets.value))
    }

    private fun storePresets(presets: List<NikonIntervalSequence.Preset>) {
        _presets.value = presets
        store.putString(PRESETS_KEY, NikonIntervalSequence.encodePresets(presets))
    }

    fun setShowsCountdown(on: Boolean) {
        _showsCountdown.value = on
        store.putBool(COUNTDOWN_KEY, on)
    }

    fun setShowsProgress(on: Boolean) {
        _showsProgress.value = on
        store.putBool(PROGRESS_KEY, on)
    }

    fun setRedNightDisplay(on: Boolean) {
        _redNightDisplay.value = on
        store.putBool(RED_NIGHT_KEY, on)
    }

    /** Starts a sequence unless one runs or [blockedReason] says why not. */
    fun start(scope: CoroutineScope, blockedReason: String?) {
        if (isRunning) return
        if (blockedReason != null) {
            onNote?.invoke(blockedReason)
            return
        }
        if (table == null) {
            onNote?.invoke("Interval capture requires the camera core.")
            return
        }
        this.scope = scope
        val sequence = NikonIntervalSequence.Run(_settings.value)
        run = sequence
        perform(sequence.start(clock()))
    }

    /** Pauses after the exposure in flight, or at once while waiting. */
    fun pause() = advance { it.pause(clock()) }

    fun resume() = advance { it.resume(clock()) }

    /** Ends at once while waiting, by closing an open exposure, or after the release in flight. */
    fun stop() {
        val sequence = run ?: return
        advanceExposure(Signal.STOP)
        if (exposure == Phase.CANCELLED) {
            exposure = null
            run = null
            releaseJob?.cancel()
            releaseJob = null
            perform(NikonIntervalSequence.Action.Finished(NikonIntervalSequence.Outcome(
                NikonIntervalSequence.Outcome.Reason.STOPPED, sequence.framesTaken, sequence.failedReleases,
            )))
            return
        }
        advance { it.stop(clock()) }
    }

    private fun advance(step: (NikonIntervalSequence.Run) -> NikonIntervalSequence.Action?) {
        val sequence = run ?: return
        perform(step(sequence))
    }

    private fun perform(action: NikonIntervalSequence.Action?) {
        val scope = scope
        when (action) {
            null -> Unit
            is NikonIntervalSequence.Action.Expose -> {
                waitJob?.cancel()
                val sequence = run ?: return
                exposure = if (action.openSeconds == null) Phase.QUEUED else Phase.PREPARING
                acceptedAt = null
                releaseJob = scope?.launch {
                    val ok = exposeFrame(sequence, action.openSeconds)
                    if (run !== sequence) return@launch
                    exposure = null
                    acceptedAt = null
                    releaseJob = null
                    advance { it.exposureEnded(ok, clock()) }
                }
            }
            is NikonIntervalSequence.Action.Wait -> {
                waitJob?.cancel()
                waitJob =
                    scope?.launch {
                        // Rounded up, so the wait never ends a hair before the frame is due.
                        val millis = kotlin.math.ceil((action.until - clock()) * 1000).toLong()
                        if (millis > 0) delay(millis)
                        waitJob = null
                        advance { it.waitEnded(clock()) }
                    }
            }
            NikonIntervalSequence.Action.Close -> Unit // Stop already signalled the frame reducer.
            NikonIntervalSequence.Action.Paused -> {
                waitJob?.cancel()
                waitJob = null
            }
            is NikonIntervalSequence.Action.Finished -> {
                waitJob?.cancel()
                waitJob = null
                onNote?.invoke(action.outcome.message)
                runCatching { onFinished?.invoke() }
            }
        }
        publish()
    }

    private fun publish() {
        val sequence = run
        val current = _state.value
        _state.value =
            State(
                running = sequence?.isRunning == true,
                paused = sequence?.isPaused == true,
                pauseRequested = sequence?.isPauseRequested == true,
                version = current.version + 1,
            )
    }

    /**
     * One frame; true when the body confirms it. Bulb and Time first wait for the body to read the
     * shutter back, then close after the open time (or at once on Stop).
     */
    private suspend fun exposeFrame(sequence: NikonIntervalSequence.Run, openSeconds: Double?): Boolean {
        var initiated = false
        try {
            // A picker snapshot can be optimistic. Native confirmation checks the exact wire bytes.
            sequence.settings.shutter.shutterLabel?.let { label ->
                try {
                    applyShutter(label)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    onNote?.invoke("The camera did not switch to $label.")
                    return false
                }
                if (run !== sequence) return false
                advanceExposure(Signal.CONFIRMED)
            }
            if (run !== sequence || !advanceExposure(Signal.BEGIN)) return false
            session.initiateStillCapture(preserveFocus = false)
            initiated = true
            val start = clock()
            acceptedAt = start
            advanceExposure(Signal.ACCEPTED)
            return awaitRelease(start, openSeconds)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        } finally {
            // A cancelled collector or failed status poll must not leave a timed shutter open.
            if (initiated && openSeconds != null && advanceExposure(Signal.CLOSE)) {
                withContext(NonCancellable) { runCatching { session.terminateStillCapture() } }
            }
            if (initiated) runCatching { onShotEnded?.invoke() }
        }
    }

    private suspend fun awaitRelease(start: Double, openSeconds: Double?): Boolean {
        val length = openSeconds ?: cameraShutterLabel()?.let(NikonIntervalSequence::exposureSeconds) ?: 0.0
        val deadline = start + length
        var timeout = deadline + releaseTimeoutMillis / 1000.0
        while (true) {
            val remaining = deadline - clock()
            val holding = openSeconds != null && exposure != Phase.CLOSING
            val due = exposure == Phase.DUE || remaining <= 0
            if (!holding || !due) {
                val wait = if (holding) kotlin.math.ceil(remaining * 1000).toLong() else pollDelayMillis
                delay(minOf(pollDelayMillis, wait))
            }
            // Closing a due exposure takes priority over a readiness poll, which can suspend.
            if (holding && (exposure == Phase.DUE || clock() >= deadline) && advanceExposure(Signal.CLOSE)) {
                withContext(NonCancellable) { session.terminateStillCapture() }
                timeout = clock() + releaseTimeoutMillis / 1000.0
            }
            if (clock() > timeout) return false
            when (session.pollStillRelease()) {
                StillReleasePoll.COMPLETE -> {
                    exposure = null
                    return true
                }
                StillReleasePoll.FAILED -> return false
                StillReleasePoll.OPEN_SHUTTER -> if (openSeconds == null) {
                    session.terminateStillCapture()
                    return false
                }
                StillReleasePoll.IN_PROGRESS -> Unit
            }
        }
    }

    /** Reads the body's own interval timer state for the Interval tab. */
    suspend fun refreshCameraIntervalTimer() {
        val info = runCatching { session.openCaptureInfo(NikonOpenCaptureSort.INTERVAL_TIMER) }.getOrNull()
        _cameraIntervalTimer.value = info
        if (info != null && !info.isRunning(NikonOpenCaptureSort.INTERVAL_TIMER)) {
            _cameraIntervalTimerRunning.value = false
        }
    }

    /** Starts, or resumes, the body's own interval timer with its menu settings. */
    fun startCameraIntervalTimer(scope: CoroutineScope) {
        if (isRunning) return
        scope.launch {
            try {
                val start = session.startOpenCapture(NikonOpenCaptureSort.INTERVAL_TIMER)
                _cameraIntervalTimerRunning.value = true
                onNote?.invoke(start.message)
            } catch (refusal: NikonOpenCaptureRefusal) {
                onNote?.invoke(refusal.message(NikonOpenCaptureSort.INTERVAL_TIMER))
                refreshCameraIntervalTimer()
            }
        }
    }

    /** Asks the body to stop its interval timer, then reads its state back. */
    fun stopCameraIntervalTimer(scope: CoroutineScope) {
        scope.launch {
            try {
                session.stopOpenCapture()
                delay(1_500)
                refreshCameraIntervalTimer()
            } catch (refusal: NikonOpenCaptureRefusal) {
                val code = refusal.rawResponseCode?.let { " (0x${"%04X".format(it)})" }.orEmpty()
                onNote?.invoke("Stopping the camera interval timer failed$code.")
            }
        }
    }

    /** `OpenCaptureComplete`: announces the end of an interval timer this app started. */
    fun onOpenCaptureComplete(scope: CoroutineScope, completion: NikonOpenCaptureCompletion) {
        if (!_cameraIntervalTimerRunning.value) return
        _cameraIntervalTimerRunning.value = false
        onNote?.invoke(completion.message(NikonOpenCaptureSort.INTERVAL_TIMER))
        scope.launch { refreshCameraIntervalTimer() }
    }

    /** `CaptureSkip`: the body's interval timer this app started skipped frames. */
    fun onCaptureSkip(skip: NikonCaptureSkip) {
        if (_cameraIntervalTimerRunning.value) onNote?.invoke(skip.message)
    }

    companion object {
        /** The Interval tab's drum: the gap ladder. */
        val GAP_OPTIONS: List<String> = NikonIntervalSequence.waitOptions.map(com.opencapture.opencine.nikon.NikonClockText::duration)

        private const val PRESETS_KEY = "interval.presets"
        private const val COUNTDOWN_KEY = "interval.showsCountdown"
        private const val PROGRESS_KEY = "interval.showsProgress"
        private const val RED_NIGHT_KEY = "display.redNight"
    }
}
