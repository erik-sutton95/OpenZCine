package com.opencapture.openzcine

import com.opencapture.opencine.nikon.CameraPropertySnapshot
import com.opencapture.opencine.nikon.CameraRecordingState
import com.opencapture.opencine.nikon.CameraSession
import com.opencapture.opencine.nikon.CameraSessionState
import com.opencapture.opencine.nikon.PowerZoomDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

/** JVM coverage for hold-to-drive power zoom and when the rocker shows. */
class PowerZoomControllerTest {
    private class FakeSession : CameraSession {
        override val state: StateFlow<CameraSessionState> =
            MutableStateFlow(CameraSessionState.Disconnected)
        override val recordingState: StateFlow<CameraRecordingState> =
            MutableStateFlow(CameraRecordingState.STANDBY)

        /** What reached the camera, in order: a direction and speed, or "stop" and "refresh". */
        val calls = mutableListOf<String>()
        var refuseStart = false

        /** When set, the next drive suspends until completed (a slow body). */
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun connect() = Unit

        override suspend fun setRecording(recording: Boolean) = Unit

        override suspend fun disconnect() = Unit

        override suspend fun powerZoom(direction: PowerZoomDirection?, speed: Int) {
            gate?.let {
                gate = null
                it.await()
            }
            calls += direction?.let { "$it $speed" } ?: "stop"
            if (direction != null && refuseStart) throw IllegalStateException("Access_Denied")
        }

        override suspend fun refreshProperties() {
            calls += "refresh"
        }
    }

    @Test
    fun `a quick press and release reach the camera in order and the release reads the lens back`() = runTest {
        val session = FakeSession()
        val controller = PowerZoomController(session)
        controller.setSpeed(3)
        val gate = CompletableDeferred<Unit>()
        session.gate = gate

        controller.start(this, PowerZoomDirection.TELE)
        testScheduler.runCurrent()
        assertEquals(PowerZoomDirection.TELE, controller.held.value)
        // Released while the start is still on the wire: the stop waits behind it.
        controller.stop(this)
        assertNull(controller.held.value)
        assertTrue(controller.isBusy)
        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(controller.isBusy)
        assertEquals(listOf("TELE 3", "stop", "refresh"), session.calls)
    }

    @Test
    fun `a release with nothing held sends nothing and a repeated press does not re-drive`() = runTest {
        val session = FakeSession()
        val controller = PowerZoomController(session)

        controller.stop(this)
        controller.start(this, PowerZoomDirection.WIDE)
        controller.start(this, PowerZoomDirection.WIDE)
        advanceUntilIdle()

        assertEquals(listOf("WIDE 0"), session.calls)
    }

    @Test
    fun `a refused start lets go of the key and explains once`() = runTest {
        val session = FakeSession().apply { refuseStart = true }
        val controller = PowerZoomController(session)
        val notes = mutableListOf<String>()
        controller.onRefused = { notes += it }

        controller.start(this, PowerZoomDirection.TELE)
        advanceUntilIdle()

        assertNull(controller.held.value)
        assertEquals(listOf(POWER_ZOOM_REFUSED_NOTE), notes)
        // Nothing is held, so the release that follows sends no stop.
        controller.stop(this)
        advanceUntilIdle()
        assertEquals(listOf("TELE 0"), session.calls)
    }

    @Test
    fun `speeds stay inside the body menu range`() {
        val controller = PowerZoomController(FakeSession())
        controller.setSpeed(9)
        assertEquals(5, controller.speed.value)
        controller.setSpeed(-9)
        assertEquals(-5, controller.speed.value)
    }

    @Test
    fun `the rocker shows only for a power zoom lens on a camera this phone drives`() {
        val pz = CameraPropertySnapshot(powerZoomLens = true)
        val plain = CameraPropertySnapshot(powerZoomLens = false)
        assertTrue(powerZoomVisible(pz, connected = true, demo = false, relay = false))
        assertFalse(powerZoomVisible(plain, connected = true, demo = false, relay = false))
        assertFalse(powerZoomVisible(CameraPropertySnapshot(), connected = true, demo = false, relay = false))
        assertFalse(powerZoomVisible(pz, connected = false, demo = false, relay = false))
        assertFalse(powerZoomVisible(pz, connected = true, demo = true, relay = false))
        assertFalse(powerZoomVisible(pz, connected = true, demo = false, relay = true))

        val hiRes = CameraPropertySnapshot(hiResZoom = "Off")
        assertTrue(hiResZoomVisible(hiRes, connected = true, demo = false, relay = false))
        assertFalse(hiResZoomVisible(CameraPropertySnapshot(), connected = true, demo = false, relay = false))
        assertFalse(hiResZoomVisible(hiRes, connected = true, demo = false, relay = true))
    }

    @Test
    fun `a Hi-Res Zoom write is confirmed by the body's switch`() {
        val on = CameraPropertySnapshot(hiResZoom = "On")
        assertTrue(cameraPropertyConfirmsSelection(on, com.opencapture.opencine.nikon.CameraControl.HI_RES_ZOOM, "On"))
        assertFalse(cameraPropertyConfirmsSelection(on, com.opencapture.opencine.nikon.CameraControl.HI_RES_ZOOM, "Off"))
    }
}
