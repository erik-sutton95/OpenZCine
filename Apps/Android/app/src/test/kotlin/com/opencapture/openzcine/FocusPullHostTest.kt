package com.opencapture.openzcine

import com.opencapture.opencine.appkit.MonitorDisplaySection
import com.opencapture.opencine.nikon.CameraFocusPoint
import com.opencapture.opencine.nikon.NikonFocusPullDriver
import com.opencapture.opencine.nikon.NikonFocusPullMode
import com.opencapture.opencine.nikon.NikonFocusPullRoute
import com.opencapture.opencine.nikon.NikonFocusPullRun
import com.opencapture.openzcine.core.MonitorDataAvailability
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FocusPullHostTest {
    @Test
    fun `the focus pull switch owns the Focus Panel section`() {
        val off = MonitorDataAvailability.OWNING.monitorSections(cameraReportsTimecode = true, isPhotographyMode = false)
        assertFalse(MonitorDisplaySection.FOCUS_ACCESSORY in off)
        val on = MonitorDataAvailability.OWNING.monitorSections(
            cameraReportsTimecode = true, isPhotographyMode = false, focusPull = true)
        assertTrue(MonitorDisplaySection.FOCUS_ACCESSORY in on)
    }

    @Test
    fun `marks keep the newest six with the new hold and run says why it is off`() {
        val host = FocusPullHost()
        host.actions {}.setNewHold("5 s")
        repeat(7) { host.add(it / 10.0, 0.5) }
        val state = host.panelState(focusPullUnavailable(relayed = false, connectedCamera = false,
            route = NikonFocusPullRoute.resolve("AF-C", photography = false)))
        assertEquals(6, state.marks.size)
        assertEquals(List(6) { "5 s" }, state.marks.map { it.hold })
        assertFalse(state.canRun)
        assertEquals("Focus pull needs a connected camera.", state.unavailable)
        assertEquals("Focus pull runs on the phone connected to the camera.",
            focusPullUnavailable(relayed = true, connectedCamera = true, route = NikonFocusPullRoute.DrivePerPoint))
        assertEquals("Focus pull needs an AF mode; the body is in MF.",
            focusPullUnavailable(false, true, NikonFocusPullRoute.resolve("MF", photography = false)))
        assertNull(focusPullUnavailable(false, true, NikonFocusPullRoute.resolve("AF-S", photography = false)))
    }

    @Test
    fun `Timed is explicit and leaves the six AF marks independent of the lens ledger`() {
        val host = FocusPullHost()
        host.addingPoints = true
        repeat(6) { host.add(it / 10.0, 0.5) }
        val original = host.points
        val setup = host.panelState(null)
        assertEquals(listOf("PULL", "SEQ", "TIMED"), setup.modes)
        assertEquals("SEQ", setup.modes[setup.mode])
        val requests = mutableListOf<Boolean>()
        val actions = host.actions(switchTimed = { requests.add(it) }) {}
        actions.selectMode(2)
        assertTrue(host.timed)
        assertFalse(host.addingPoints)
        assertFalse(host.panelState(null).canRun)
        actions.selectMode(0)
        assertFalse(host.timed)
        assertEquals(NikonFocusPullMode.PULL, host.mode)
        assertEquals(listOf(true, false), requests)
        assertEquals(original, host.points)
    }

    @Test
    fun `a mark draws where the AF box would and a drag maps back through mirroring`() {
        val frame = FocusPullFeedFrame(left = 10f, top = 0f, width = 400f, height = 225f)
        assertEquals(110f to 112.5f, frame.screen(0.25, 0.5))
        val mirrored = frame.copy(mirrored = true)
        val (x, y) = mirrored.screen(0.25, 0.5)
        assertEquals(310f, x)
        val back = mirrored.unit(x + 40f, y)!!
        assertEquals(0.15, back.first, 1e-6)
        assertEquals(0.5, back.second, 1e-6)
        assertNull(frame.copy(width = 0f).unit(1f, 1f))
    }

    @Test
    fun `the status line names the mark and what comes next`() {
        assertEquals("Add points, then tap the picture to place marks.",
            focusPullStatusLine(null, 0, NikonFocusPullMode.SEQUENCE))
        assertEquals("Holding mark 2 of 3. Next skips the hold.",
            focusPullStatusLine(NikonFocusPullRun.Status.Holding(1), 3, NikonFocusPullMode.SEQUENCE))
        assertEquals("On mark 1 of 2. Next pulls on.",
            focusPullStatusLine(NikonFocusPullRun.Status.WaitingForNext(0), 2, NikonFocusPullMode.PULL))
    }

    @Test
    fun `a pull steps through its marks and the plan stays fixed while it runs`() = runTest {
        val moves = mutableListOf<CameraFocusPoint>()
        val driver = NikonFocusPullDriver(
            moveArea = { point, _ -> moves += point; true },
            writeFocusMode = {},
            nowSeconds = { testScheduler.currentTime / 1000.0 },
        )
        val host = FocusPullHost()
        host.add(0.25, 0.5)
        host.add(0.75, 0.5)
        host.mode = NikonFocusPullMode.PULL
        host.addingPoints = true
        var failure: String? = null
        assertTrue(host.start(this, driver, NikonFocusPullRoute.DrivePerPoint, { "AF-S" }, { 1000 to 500 }) {
            failure = it
        })
        assertTrue(host.running)
        host.actions(switchTimed = { error("The active pull owns the lens") }) {}.selectMode(2)
        assertFalse(host.timed)
        assertFalse(host.addingPoints)
        host.add(0.1, 0.1)
        assertEquals(2, host.points.size)

        runCurrent()
        assertEquals(listOf(CameraFocusPoint(250, 250)), moves)
        assertEquals(NikonFocusPullRun.Status.WaitingForNext(0), host.status)
        assertEquals(0, host.activeIndex)

        host.actions {}.next()
        advanceUntilIdle()
        assertEquals(listOf(CameraFocusPoint(250, 250), CameraFocusPoint(750, 250)), moves)
        assertFalse(host.running)
        assertEquals(NikonFocusPullRun.Status.Finished(NikonFocusPullRun.Outcome.Completed), host.status)
        assertNull(failure)
    }

    @Test
    fun `a refused move ends the pull with the camera's reason`() = runTest {
        val driver = NikonFocusPullDriver(
            moveArea = { _, _ -> throw IllegalStateException("Busy") },
            writeFocusMode = {},
            nowSeconds = { testScheduler.currentTime / 1000.0 },
        )
        val host = FocusPullHost()
        host.add(0.5, 0.5)
        var failure: String? = null
        host.start(this, driver, NikonFocusPullRoute.DrivePerPoint, { "AF-S" }, { 1000 to 500 }) { failure = it }
        advanceUntilIdle()
        assertFalse(host.running)
        assertEquals("Busy", failure)
    }

    @Test
    fun `switching focus pull off closes setup and stops a pull`() = runTest {
        val driver = NikonFocusPullDriver(
            moveArea = { _, _ -> true },
            writeFocusMode = {},
            nowSeconds = { testScheduler.currentTime / 1000.0 },
        )
        val host = FocusPullHost()
        host.add(0.2, 0.5)
        host.add(0.8, 0.5)
        host.mode = NikonFocusPullMode.PULL
        host.start(this, driver, NikonFocusPullRoute.DrivePerPoint, { "AF-S" }, { 1000 to 500 }) {}
        runCurrent()
        host.expanded = true
        host.disable()
        advanceUntilIdle()
        assertFalse(host.expanded)
        assertFalse(host.running)
        assertEquals(NikonFocusPullRun.Status.Finished(NikonFocusPullRun.Outcome.Cancelled), host.status)
    }
}
