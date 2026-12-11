package com.opencapture.openzcine

import com.opencapture.opencine.nikon.CameraSession
import com.opencapture.opencine.nikon.NikonFocusStack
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

/**
 * Focus stacking for the Drive picker's Stack tab (#458; iOS `startFocusStack`): drives Core's
 * [NikonFocusStack.Run] (a frame, a lens step, repeat) over the session's still release and
 * MfDrive, and runs the body's own focus shift on bodies that have one. Every frame releases
 * without the AF step, so it keeps the focus the drive set. [verify-on-HW]
 */
internal class FocusStackController(
    private val session: CameraSession,
    private val pollDelayMillis: Long = 350L,
    private val releaseTimeoutMillis: Long = 45_000L,
    private val retryPauseMillis: Long = NikonFocusStack.RETRY_PAUSE_MILLIS,
) {
    /** What the Stack footer shows. */
    data class Progress(val label: String, val cancelling: Boolean)

    private val _settings = MutableStateFlow(NikonFocusStack.Settings())
    val settings: StateFlow<NikonFocusStack.Settings> = _settings

    private val _progress = MutableStateFlow<Progress?>(null)

    /** Non-null while a stack runs: "3/5" and whether Cancel was asked for. */
    val progress: StateFlow<Progress?> = _progress

    private val _cameraFocusShift = MutableStateFlow<NikonOpenCaptureInfo?>(null)

    /** The body's own focus shift state; null when the body has none. */
    val cameraFocusShift: StateFlow<NikonOpenCaptureInfo?> = _cameraFocusShift

    private val _cameraFocusShiftRunning = MutableStateFlow(false)

    /** This app started the body's focus shift and has not seen it end. */
    val cameraFocusShiftRunning: StateFlow<Boolean> = _cameraFocusShiftRunning

    /** The notice for a finished stack, a refusal or a focus shift that ended. */
    var onNote: ((String) -> Unit)? = null

    /** A stack frame's release ended, so the shell can attribute its late card objects. */
    var onShotEnded: (() -> Unit)? = null

    /** The stack ended; the shell reviews its last frame. */
    var onFinished: (() -> Unit)? = null

    private var run: NikonFocusStack.Run? = null
    private var job: Job? = null

    val isRunning: Boolean get() = run?.isRunning == true

    fun setFrames(frames: Int) {
        if (isRunning) return
        _settings.value = NikonFocusStack.Settings(frames, _settings.value.step, _settings.value.direction)
    }

    fun adjustStep(delta: Int) {
        if (isRunning) return
        val current = _settings.value
        _settings.value =
            NikonFocusStack.Settings(
                current.frames, NikonFocusStack.stepAfter(current.step, delta), current.direction,
            )
    }

    fun setDirection(direction: NikonFocusStack.Direction) {
        if (isRunning) return
        val current = _settings.value
        _settings.value = NikonFocusStack.Settings(current.frames, current.step, direction)
    }

    /** Starts a stack unless one runs or [blockedReason] says why not. */
    fun start(scope: CoroutineScope, blockedReason: String?) {
        if (isRunning) return
        if (blockedReason != null) {
            onNote?.invoke(blockedReason)
            return
        }
        val stack = NikonFocusStack.Run(_settings.value)
        // Started here, not in the job, so the run counts as running from this call on.
        val first = stack.start()
        run = stack
        publish(stack)
        job = scope.launch { drive(stack, first) }
    }

    /** Ends the stack after the frame or lens step in flight; frames taken are kept. */
    fun cancel() {
        val stack = run ?: return
        stack.cancel()
        publish(stack)
    }

    private suspend fun drive(stack: NikonFocusStack.Run, first: NikonFocusStack.Action?) {
        try {
            var action = first
            while (action != null) {
                action =
                    when (action) {
                        is NikonFocusStack.Action.Shoot -> stack.shotEnded(shoot())
                        is NikonFocusStack.Action.Drive ->
                            stack.driveEnded(
                                NikonFocusStack.Drive.of(
                                    session.mfDrive(action.towardNear, action.pulses),
                                ),
                            )
                        NikonFocusStack.Action.Pause -> {
                            delay(retryPauseMillis)
                            stack.pauseEnded()
                        }
                        is NikonFocusStack.Action.Finished -> {
                            onNote?.invoke(action.outcome.message)
                            null
                        }
                    }
                publish(stack)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } finally {
            if (run === stack) run = null
            _progress.value = null
            runCatching { onFinished?.invoke() }
        }
    }

    /** One frame without the AF step; true when the body confirms it. */
    private suspend fun shoot(): Boolean {
        try {
            session.initiateStillCapture(preserveFocus = true)
            val startedAt = System.nanoTime()
            while (true) {
                delay(pollDelayMillis)
                when (session.pollStillRelease()) {
                    StillReleasePoll.COMPLETE -> return true
                    StillReleasePoll.IN_PROGRESS ->
                        if ((System.nanoTime() - startedAt) / 1_000_000 > releaseTimeoutMillis) return false
                    // Bulb or Time holds the shutter open: a stack cannot time it, so end it.
                    StillReleasePoll.OPEN_SHUTTER -> {
                        runCatching { session.terminateStillCapture() }
                        return false
                    }
                    StillReleasePoll.FAILED -> return false
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        } finally {
            runCatching { onShotEnded?.invoke() }
        }
    }

    private fun publish(stack: NikonFocusStack.Run) {
        _progress.value = if (stack.isRunning) Progress(stack.progressLabel, stack.isCancelRequested) else null
    }

    /** Reads the body's own focus shift state for the Stack tab. */
    suspend fun refreshCameraFocusShift() {
        val info = runCatching { session.openCaptureInfo(NikonOpenCaptureSort.FOCUS_SHIFT) }.getOrNull()
        _cameraFocusShift.value = info
        if (info != null && !info.isRunning(NikonOpenCaptureSort.FOCUS_SHIFT)) {
            _cameraFocusShiftRunning.value = false
        }
    }

    /** Starts the body's own focus shift with its menu settings. */
    fun startCameraFocusShift(scope: CoroutineScope) {
        if (isRunning) return
        scope.launch {
            try {
                val start = session.startOpenCapture(NikonOpenCaptureSort.FOCUS_SHIFT)
                _cameraFocusShiftRunning.value = true
                onNote?.invoke(start.message)
            } catch (refusal: NikonOpenCaptureRefusal) {
                onNote?.invoke(refusal.message(NikonOpenCaptureSort.FOCUS_SHIFT))
                // A refusal may mean the body is already running one; read what it reports. A
                // start is not re-read: the body may not report the run the moment it accepts it.
                refreshCameraFocusShift()
            }
        }
    }

    /** Asks the body to stop its focus shift; frames taken are kept. */
    fun stopCameraFocusShift(scope: CoroutineScope) {
        scope.launch {
            try {
                session.stopOpenCapture()
            } catch (refusal: NikonOpenCaptureRefusal) {
                val code = refusal.rawResponseCode?.let { " (0x${"%04X".format(it)})" }.orEmpty()
                onNote?.invoke("Stopping the camera focus shift failed$code.")
            }
        }
    }

    /** `OpenCaptureComplete`: announces the end of a focus shift this app started. */
    fun onOpenCaptureComplete(scope: CoroutineScope, completion: NikonOpenCaptureCompletion) {
        if (!_cameraFocusShiftRunning.value) return
        _cameraFocusShiftRunning.value = false
        onNote?.invoke(completion.message(NikonOpenCaptureSort.FOCUS_SHIFT))
        scope.launch { refreshCameraFocusShift() }
    }
}
