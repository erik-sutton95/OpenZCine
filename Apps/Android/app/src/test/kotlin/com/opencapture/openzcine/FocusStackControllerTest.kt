package com.opencapture.openzcine

import com.opencapture.opencine.nikon.CameraIdentity
import com.opencapture.opencine.nikon.CameraRecordingState
import com.opencapture.opencine.nikon.CameraSession
import com.opencapture.opencine.nikon.CameraSessionEvent
import com.opencapture.opencine.nikon.CameraSessionState
import com.opencapture.opencine.nikon.MFDriveOutcome
import com.opencapture.opencine.nikon.NikonFocusStack
import com.opencapture.opencine.nikon.NikonOpenCaptureCompletion
import com.opencapture.opencine.nikon.NikonOpenCaptureInfo
import com.opencapture.opencine.nikon.NikonOpenCaptureRefusal
import com.opencapture.opencine.nikon.NikonOpenCaptureSort
import com.opencapture.opencine.nikon.NikonOpenCaptureStart
import com.opencapture.opencine.nikon.NikonSpecialShootingMode
import com.opencapture.opencine.nikon.StillReleasePoll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/** JVM coverage for the Stack tab's run over the session (iOS `startFocusStack`). */
class FocusStackControllerTest {
    private class FakeSession : CameraSession {
        override val state: StateFlow<CameraSessionState> =
            MutableStateFlow(
                CameraSessionState.Connected(CameraIdentity(name = "ZR", model = "ZR", serialNumber = "1")),
            )
        override val recordingState: StateFlow<CameraRecordingState> =
            MutableStateFlow(CameraRecordingState.STANDBY)

        val calls = mutableListOf<String>()
        var drives: ArrayDeque<MFDriveOutcome> = ArrayDeque()
        var polls: ArrayDeque<StillReleasePoll> = ArrayDeque()
        var startAnswer: Result<NikonOpenCaptureStart> =
            Result.success(NikonOpenCaptureStart(NikonOpenCaptureSort.FOCUS_SHIFT, 20, 0))
        var info: NikonOpenCaptureInfo? = NikonOpenCaptureInfo(NikonSpecialShootingMode.Off, 20, 0)

        override suspend fun connect() = Unit
        override suspend fun setRecording(recording: Boolean) = Unit
        override suspend fun disconnect() = Unit

        override suspend fun initiateStillCapture(preserveFocus: Boolean) {
            calls += "shoot:$preserveFocus"
        }

        override suspend fun pollStillRelease(): StillReleasePoll =
            polls.removeFirstOrNull() ?: StillReleasePoll.COMPLETE

        override suspend fun mfDrive(towardNear: Boolean, pulses: Int): MFDriveOutcome {
            calls += "drive:${if (towardNear) "near" else "infinity"}:$pulses"
            return drives.removeFirstOrNull() ?: MFDriveOutcome.Complete
        }

        override suspend fun openCaptureInfo(sort: NikonOpenCaptureSort): NikonOpenCaptureInfo? = info

        override suspend fun startOpenCapture(sort: NikonOpenCaptureSort): NikonOpenCaptureStart {
            calls += "startOpenCapture:${sort.rawValue}"
            return startAnswer.getOrThrow()
        }

        override suspend fun stopOpenCapture() {
            calls += "stopOpenCapture"
        }
    }

    @Test
    fun `a stack shoots without AF, steps the lens and ends at its frame count`() = runTest {
        val session = FakeSession()
        val controller = FocusStackController(session, pollDelayMillis = 1)
        val notes = mutableListOf<String>()
        var shotsEnded = 0
        var finished = 0
        controller.onNote = { notes += it }
        controller.onShotEnded = { shotsEnded++ }
        controller.onFinished = { finished++ }
        controller.setFrames(3)
        controller.adjustStep(1)
        controller.setDirection(NikonFocusStack.Direction.NEAR)

        controller.start(this, blockedReason = null)
        runCurrent()
        assertTrue(controller.isRunning)
        assertEquals("0/3", controller.progress.value?.label)
        advanceUntilIdle()

        assertEquals(
            listOf("shoot:true", "drive:near:80", "shoot:true", "drive:near:80", "shoot:true"),
            session.calls,
        )
        assertEquals(listOf("Focus stack done: 3 frames."), notes)
        assertEquals(3, shotsEnded)
        assertEquals(1, finished)
        assertFalse(controller.isRunning)
        assertNull(controller.progress.value)
    }

    @Test
    fun `the focus limit takes one last frame and stops`() = runTest {
        val session = FakeSession()
        session.drives = ArrayDeque(listOf(MFDriveOutcome.Complete, MFDriveOutcome.EndOfTravel))
        val controller = FocusStackController(session, pollDelayMillis = 1)
        val notes = mutableListOf<String>()
        controller.onNote = { notes += it }
        controller.setFrames(10)
        controller.start(this, blockedReason = null)
        advanceUntilIdle()
        assertEquals(3, session.calls.count { it.startsWith("shoot") })
        assertEquals(listOf("Focus stack reached the focus limit after 3 frames."), notes)
    }

    @Test
    fun `cancel ends after the step in flight and a blocked stack never starts`() = runTest {
        val session = FakeSession()
        val controller = FocusStackController(session, pollDelayMillis = 1)
        val notes = mutableListOf<String>()
        controller.onNote = { notes += it }
        controller.start(this, blockedReason = "Set focus to AF-S or AF-C: AF-F refocuses between frames.")
        assertFalse(controller.isRunning)
        assertTrue(session.calls.isEmpty())

        controller.setFrames(10)
        controller.start(this, blockedReason = null)
        runCurrent()
        controller.cancel()
        assertEquals(true, controller.progress.value?.cancelling)
        advanceUntilIdle()
        assertEquals(listOf("shoot:true"), session.calls)
        assertEquals(
            listOf(
                "Set focus to AF-S or AF-C: AF-F refocuses between frames.",
                "Focus stack cancelled after 1 frame.",
            ),
            notes,
        )
    }

    @Test
    fun `a failed release and a refusing lens end the stack with their reason`() = runTest {
        val session = FakeSession()
        session.polls = ArrayDeque(listOf(StillReleasePoll.COMPLETE, StillReleasePoll.FAILED))
        val controller = FocusStackController(session, pollDelayMillis = 1, retryPauseMillis = 1)
        val notes = mutableListOf<String>()
        controller.onNote = { notes += it }
        controller.start(this, blockedReason = null)
        advanceUntilIdle()
        assertEquals("Focus stack stopped after 1 frame: the camera refused the release.", notes.last())

        session.calls.clear()
        session.drives = ArrayDeque(List(3) { MFDriveOutcome.Refused(0x2019) })
        controller.start(this, blockedReason = null)
        advanceUntilIdle()
        assertEquals(3, session.calls.count { it.startsWith("drive") })
        assertEquals(
            "Focus stack stopped after 1 frame: the lens did not move. Check the focus mode is AF-S or AF-C.",
            notes.last(),
        )
    }

    @Test
    fun `settings hold still while a stack runs`() = runTest {
        val session = FakeSession()
        val controller = FocusStackController(session, pollDelayMillis = 1)
        controller.start(this, blockedReason = null)
        runCurrent()
        controller.setFrames(50)
        controller.adjustStep(1)
        assertEquals(NikonFocusStack.Settings(), controller.settings.value)
        advanceUntilIdle()
    }

    @Test
    fun `the camera's own focus shift starts, reports and ends on its completion event`() = runTest {
        val session = FakeSession()
        val controller = FocusStackController(session)
        val notes = mutableListOf<String>()
        controller.onNote = { notes += it }
        controller.refreshCameraFocusShift()
        assertEquals(20L, controller.cameraFocusShift.value?.shots)

        controller.startCameraFocusShift(this)
        advanceUntilIdle()
        assertTrue(controller.cameraFocusShiftRunning.value)
        assertEquals("Camera focus shift started: 20 shots.", notes.last())

        val event = CameraSessionEvent.Unknown(NikonOpenCaptureCompletion.EVENT_CODE, 0L, listOf(9L, 1L))
        controller.onOpenCaptureComplete(this, NikonOpenCaptureCompletion.from(event)!!)
        advanceUntilIdle()
        assertFalse(controller.cameraFocusShiftRunning.value)
        assertEquals("Camera focus shift stopped: the card is full.", notes.last())

        session.startAnswer = Result.failure(NikonOpenCaptureRefusal(0x200F))
        controller.startCameraFocusShift(this)
        advanceUntilIdle()
        assertFalse(controller.cameraFocusShiftRunning.value)
        assertTrue(notes.last().startsWith("Camera focus shift refused. Check the camera is in photo mode"))
    }
}
