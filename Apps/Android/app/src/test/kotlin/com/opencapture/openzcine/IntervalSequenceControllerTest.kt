package com.opencapture.openzcine

import com.opencapture.opencine.nikon.CameraIdentity
import com.opencapture.opencine.nikon.CameraRecordingState
import com.opencapture.opencine.nikon.CameraSession
import com.opencapture.opencine.nikon.CameraSessionEvent
import com.opencapture.opencine.nikon.CameraSessionState
import com.opencapture.opencine.nikon.NikonCaptureSkip
import com.opencapture.opencine.nikon.NikonIntervalSequence
import com.opencapture.opencine.nikon.NikonOpenCaptureCompletion
import com.opencapture.opencine.nikon.NikonOpenCaptureInfo
import com.opencapture.opencine.nikon.NikonOpenCaptureSort
import com.opencapture.opencine.nikon.NikonOpenCaptureStart
import com.opencapture.opencine.nikon.NikonSpecialShootingMode
import com.opencapture.opencine.nikon.StillReleasePoll
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/** JVM coverage for the Interval tab's sequence over the session (iOS `startIntervalSequence`). */
class IntervalSequenceControllerTest {
    private class FakeSession : CameraSession {
        override val state: StateFlow<CameraSessionState> =
            MutableStateFlow(
                CameraSessionState.Connected(CameraIdentity(name = "ZR", model = "ZR", serialNumber = "1")),
            )
        override val recordingState: StateFlow<CameraRecordingState> =
            MutableStateFlow(CameraRecordingState.STANDBY)

        val calls = mutableListOf<String>()
        var polls: ArrayDeque<StillReleasePoll> = ArrayDeque()

        /** While true the release reads as an open Bulb exposure until terminated. */
        var holdsOpen = false
        var initiation: CompletableDeferred<Unit>? = null
        private var open = false

        override suspend fun connect() = Unit
        override suspend fun setRecording(recording: Boolean) = Unit
        override suspend fun disconnect() = Unit

        override suspend fun initiateStillCapture(preserveFocus: Boolean) {
            calls += "shoot"
            initiation?.await()
            open = holdsOpen
        }

        override suspend fun terminateStillCapture() {
            calls += "close"
            open = false
        }

        override suspend fun pollStillRelease(): StillReleasePoll =
            polls.removeFirstOrNull() ?: if (open) StillReleasePoll.OPEN_SHUTTER else StillReleasePoll.COMPLETE

        override suspend fun openCaptureInfo(sort: NikonOpenCaptureSort): NikonOpenCaptureInfo? =
            NikonOpenCaptureInfo(NikonSpecialShootingMode.Off, 9, 90)

        override suspend fun startOpenCapture(sort: NikonOpenCaptureSort): NikonOpenCaptureStart {
            calls += "startOpenCapture:${sort.rawValue}"
            return NikonOpenCaptureStart(sort, 9, 90)
        }

        override suspend fun stopOpenCapture() {
            calls += "stopOpenCapture"
        }
    }

    // The host JVM has no Android JNI library. Swift tests verify this same camera-state
    // contract against the bytes supplied by the production library.
    private fun exposureTransitions(): ByteArray {
        val rows = File(System.getProperty("openzcine.repositoryRoot"), "Tests/OpenZCineCoreTests/Fixtures/IntervalExposure.csv")
            .readLines().drop(1).map { it.split(',') }
        val phases = rows.map { it.first() }
        return rows.flatMap { row -> row.drop(1).map { phases.indexOf(it).toByte() } }.toByteArray()
    }

    private fun TestScope.controller(session: FakeSession, store: IntervalStore = IntervalStore.Memory()) =
        IntervalSequenceController(
            session,
            store,
            clock = { testScheduler.currentTime / 1000.0 },
            pollDelayMillis = 100,
            transitions = ::exposureTransitions,
        )

    @Test
    fun `a sequence releases on its gap and ends at its shot count`() = runTest {
        val session = FakeSession()
        val controller = controller(session)
        val notes = mutableListOf<String>()
        var shotsEnded = 0
        var finished = 0
        controller.onNote = { notes += it }
        controller.onShotEnded = { shotsEnded++ }
        controller.onFinished = { finished++ }
        controller.setGap("5 s")
        repeat(4) { controller.step(NikonIntervalSequence.Field.SHOTS, -1) }
        assertEquals(3, controller.settings.value.shots)

        controller.start(this, blockedReason = null)
        runCurrent()
        assertTrue(controller.isRunning)
        assertTrue(controller.state.value.running)
        // Settings hold while it runs.
        controller.setGap("1 s")
        assertEquals(5.0, controller.settings.value.gapSeconds)
        advanceTimeBy(1_000)
        assertEquals(listOf("shoot"), session.calls)
        assertEquals("Next frame in 0:05", controller.statusLabel())
        assertEquals("1/3 · Next in 0:05", controller.overlayLabel())
        advanceUntilIdle()

        assertEquals(listOf("shoot", "shoot", "shoot"), session.calls)
        assertEquals(listOf("Interval sequence done: 3 frames."), notes)
        assertEquals(3, shotsEnded)
        assertEquals(1, finished)
        assertFalse(controller.isRunning)
        // Three releases of 0.1 s each, two gaps of 5 s.
        assertEquals(10_300, testScheduler.currentTime)
    }

    @Test
    fun `bulb holds each frame open for its time and Stop closes it early`() = runTest {
        val session = FakeSession()
        session.holdsOpen = true
        val controller = controller(session)
        var shutter = "1/250"
        controller.cameraShutterLabel = { shutter }
        controller.applyShutter = { shutter = it }
        val notes = mutableListOf<String>()
        controller.onNote = { notes += it }
        controller.setShutter(NikonIntervalSequence.Shutter.BULB)
        controller.setFinish(NikonIntervalSequence.Finish.STOPPED)

        controller.start(this, blockedReason = null)
        advanceTimeBy(60_000)
        assertEquals("Bulb", shutter, "the body is put on Bulb first")
        assertEquals(listOf("shoot"), session.calls, "still open after a minute")
        advanceTimeBy(121_000)
        assertEquals(listOf("shoot", "close"), session.calls, "closed at 3 min")
        advanceTimeBy(5_000)
        assertEquals(listOf("shoot", "close", "shoot"), session.calls)

        controller.stop()
        advanceUntilIdle()
        assertEquals(listOf("shoot", "close", "shoot", "close"), session.calls)
        assertEquals(listOf("Interval sequence stopped after 2 frames."), notes)
    }

    @Test
    fun `a delayed Time initiation gets the full hold and Stop crossing initiation closes once`() = runTest {
        val accepted = CompletableDeferred<Unit>()
        val camera = FakeSession().apply { holdsOpen = true; initiation = accepted }
        val sequence = controller(camera)
        sequence.setShutter(NikonIntervalSequence.Shutter.TIME)
        sequence.setFinish(NikonIntervalSequence.Finish.STOPPED)
        sequence.applyShutter = {}
        sequence.start(this, null)
        advanceTimeBy(200_000)
        assertEquals(listOf("shoot"), camera.calls)
        accepted.complete(Unit)
        advanceTimeBy(180_000)
        assertEquals(listOf("shoot"), camera.calls)
        runCurrent()
        assertEquals(listOf("shoot", "close"), camera.calls)
        val next = CompletableDeferred<Unit>()
        camera.initiation = next
        advanceTimeBy(6_000)
        sequence.stop()
        assertEquals(listOf("shoot", "close", "shoot"), camera.calls)
        next.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("shoot", "close", "shoot", "close"), camera.calls)
        assertFalse(sequence.isRunning)
    }

    @Test
    fun `an optimistic Time label cannot authorize a refused shutter write`() = runTest {
        val session = FakeSession()
        val controller = controller(session)
        controller.setShutter(NikonIntervalSequence.Shutter.TIME)
        controller.cameraShutterLabel = { "Time" }
        controller.applyShutter = { error("Readback mismatch") }
        controller.start(this, null)
        advanceUntilIdle()
        assertTrue(session.calls.isEmpty())
        assertFalse(controller.isRunning)
    }

    @Test
    fun `Stop during Bulb confirmation cannot fire or close an unsent release`() = runTest {
        val session = FakeSession()
        val controller = controller(session)
        val confirmation = CompletableDeferred<Unit>()
        var shutter = "1/250"
        controller.cameraShutterLabel = { shutter }
        controller.applyShutter = { confirmation.await(); shutter = it }
        controller.setShutter(NikonIntervalSequence.Shutter.BULB)
        controller.start(this, null)
        runCurrent()
        controller.stop()
        confirmation.complete(Unit)
        advanceUntilIdle()
        assertTrue(session.calls.isEmpty())
        assertFalse(controller.isRunning)
    }

    @Test
    fun `stopping before dispatch cancels even a normal release`() = runTest {
        val session = FakeSession()
        val controller = controller(session)
        controller.start(this, null)
        controller.stop()
        advanceUntilIdle()
        assertTrue(session.calls.isEmpty())
        assertFalse(controller.isRunning)
    }

    @Test
    fun `pause waits for the frame in flight and resume shoots at once`() = runTest {
        val session = FakeSession()
        val controller = controller(session)
        controller.setFinish(NikonIntervalSequence.Finish.STOPPED)
        controller.start(this, blockedReason = null)
        controller.pause()
        assertTrue(controller.state.value.pauseRequested)
        advanceTimeBy(30_000)
        assertTrue(controller.state.value.paused)
        assertEquals(listOf("shoot"), session.calls)
        controller.resume()
        advanceTimeBy(150)
        assertEquals(listOf("shoot", "shoot"), session.calls)
        controller.stop()
        advanceUntilIdle()
        assertFalse(controller.isRunning)
    }

    @Test
    fun `failed releases are retried and three in a row end the sequence`() = runTest {
        val session = FakeSession()
        session.polls = ArrayDeque(List(3) { StillReleasePoll.FAILED })
        val controller = controller(session)
        val notes = mutableListOf<String>()
        controller.onNote = { notes += it }
        controller.start(this, blockedReason = null)
        advanceUntilIdle()
        assertEquals(3, session.calls.size)
        assertEquals(
            listOf("Interval sequence ended: 3 releases in a row failed (0 frames taken)."),
            notes,
        )
    }

    @Test
    fun `a blocked sequence never starts and presets and display options persist`() = runTest {
        val session = FakeSession()
        val store = IntervalStore.Memory()
        val controller = controller(session, store)
        val notes = mutableListOf<String>()
        controller.onNote = { notes += it }
        controller.start(this, blockedReason = "Bulb and Time exposures need the camera in M.")
        assertFalse(controller.isRunning)
        assertEquals(listOf("Bulb and Time exposures need the camera in M."), notes)

        controller.setShutter(NikonIntervalSequence.Shutter.BULB)
        controller.savePreset()
        controller.setShowsCountdown(false)
        controller.setRedNightDisplay(true)
        val reopened = controller(session, store)
        assertEquals(listOf("Bulb 3 min, 20 frames, 2 s gap"), reopened.presets.value.map { it.name })
        assertFalse(reopened.showsCountdown.value)
        assertTrue(reopened.redNightDisplay.value)
        reopened.applyPreset(reopened.presets.value.single())
        assertEquals(NikonIntervalSequence.Shutter.BULB, reopened.settings.value.shutter)
        reopened.deletePreset("Bulb 3 min, 20 frames, 2 s gap")
        assertTrue(controller(session, store).presets.value.isEmpty())
    }

    @Test
    fun `the camera's own interval timer starts, reports skips and its end`() = runTest {
        val session = FakeSession()
        val controller = controller(session)
        val notes = mutableListOf<String>()
        controller.onNote = { notes += it }
        controller.refreshCameraIntervalTimer()
        assertEquals(9L, controller.cameraIntervalTimer.value?.shots)

        controller.startCameraIntervalTimer(this)
        runCurrent()
        assertTrue(controller.cameraIntervalTimerRunning.value)
        controller.onCaptureSkip(
            NikonCaptureSkip.from(CameraSessionEvent.Unknown(0xC103, 0L, listOf(2L)))!!,
        )
        controller.onOpenCaptureComplete(
            this,
            NikonOpenCaptureCompletion.from(CameraSessionEvent.Unknown(0xC10F, 0L, listOf(5L, 0L)))!!,
        )
        advanceUntilIdle()
        assertFalse(controller.cameraIntervalTimerRunning.value)
        assertEquals(listOf("startOpenCapture:1"), session.calls)
        assertEquals(
            listOf(
                "Camera interval timer started: 9 shots over 1 min 30 s.",
                "Camera interval timer skipped 2 frames.",
                "Camera interval timer done.",
            ),
            notes,
        )
    }
}
