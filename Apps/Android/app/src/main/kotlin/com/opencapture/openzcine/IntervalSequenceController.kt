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
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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

    /** Writes a ShutterSpeed label (Bulb or Time before a sequence that needs it). */
    var applyShutter: suspend (String) -> Unit = {}

    private var run: NikonIntervalSequence.Run? = null
    private var scope: CoroutineScope? = null
    private var waitJob: Job? = null
    private var closeNow = false

    val isRunning: Boolean get() = run?.isRunning == true

    /** The sequence section's status line; null before the first Start. */
    fun statusLabel(): String? = run?.statusLabel(clock())

    /** The monitor badge while a sequence runs. */
    fun overlayLabel(): String? = run?.overlayLabel(clock(), _showsCountdown.value, _showsProgress.value)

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
        this.scope = scope
        val sequence = NikonIntervalSequence.Run(_settings.value)
        run = sequence
        perform(sequence.start(clock()))
    }

    /** Pauses after the exposure in flight, or at once while waiting. */
    fun pause() = advance { it.pause(clock()) }

    fun resume() = advance { it.resume(clock()) }

    /** Ends at once while waiting, by closing an open exposure, or after the release in flight. */
    fun stop() = advance { it.stop(clock()) }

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
                closeNow = false
                scope?.launch {
                    val ok = exposeFrame(action.openSeconds)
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
            NikonIntervalSequence.Action.Close -> closeNow = true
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
    private suspend fun exposeFrame(openSeconds: Double?): Boolean {
        try {
            val needed = run?.settings?.shutter?.shutterLabel
            if (needed != null && cameraShutterLabel() != needed) {
                runCatching { applyShutter(needed) }
                repeat(SHUTTER_READBACK_TRIES) { if (cameraShutterLabel() != needed) delay(250) }
                if (cameraShutterLabel() != needed) {
                    onNote?.invoke("The camera did not switch to $needed.")
                    return false
                }
            }
            session.initiateStillCapture(preserveFocus = false)
            val startedAt = clock()
            val exposure = openSeconds ?: cameraShutterLabel()?.let(NikonIntervalSequence::exposureSeconds) ?: 0.0
            val limit = exposure + releaseTimeoutMillis / 1000.0
            var closed = false
            while (true) {
                delay(pollDelayMillis)
                val poll = session.pollStillRelease()
                if (poll == StillReleasePoll.COMPLETE) return true
                if (poll == StillReleasePoll.FAILED) return false
                val elapsed = clock() - startedAt
                if (openSeconds != null) {
                    if (!closed && (closeNow || elapsed >= openSeconds)) {
                        runCatching { session.terminateStillCapture() }
                        closed = true
                    }
                } else if (poll == StillReleasePoll.OPEN_SHUTTER) {
                    // The body is on Bulb or Time but the sequence times nothing: close it.
                    runCatching { session.terminateStillCapture() }
                    return false
                }
                if (elapsed > limit) return false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        } finally {
            runCatching { onShotEnded?.invoke() }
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

        private const val SHUTTER_READBACK_TRIES = 20
        private const val PRESETS_KEY = "interval.presets"
        private const val COUNTDOWN_KEY = "interval.showsCountdown"
        private const val PROGRESS_KEY = "interval.showsProgress"
        private const val RED_NIGHT_KEY = "display.redNight"
    }
}
