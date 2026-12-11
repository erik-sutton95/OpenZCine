package com.opencapture.openzcine

import com.opencapture.opencine.media.MonitorLUTCube
import com.opencapture.opencine.media.MonitorTransfer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** S02-015 (#448): Match Exposure before the cube, the twin of Swift `CubeLUT.compensatingExposure`. */
class LutInputExposureTest {
    /** A pass-through cube, so a sample reads back the remapped input code. */
    private val identity = MonitorLUTCube.fromRGB(
        17,
        FloatArray(17 * 17 * 17 * 3) { index ->
            val cell = index / 3
            val coordinate = when (index % 3) {
                0 -> cell % 17
                1 -> cell / 17 % 17
                else -> cell / (17 * 17)
            }
            coordinate / 16f
        },
    )

    private fun MonitorLUTCube.grey(code: Float) = map(code, code, code).first

    @Test
    fun `zero stops is the plain cube`() {
        assertSame(identity, identity.compensatingExposure(0.0, MonitorTransfer.NLOG))
        assertSame(identity, identity.compensatingExposure(0.2, MonitorTransfer.NLOG), "0.2 snaps to 0")
    }

    @Test
    fun `a pull reads a darker code and a push a brighter one, in the recording curve`() {
        val mid = 0.5f
        val plain = identity.grey(mid)
        val pulled = identity.compensatingExposure(-1.0, MonitorTransfer.NLOG).grey(mid)
        val pushed = identity.compensatingExposure(1.0, MonitorTransfer.NLOG).grey(mid)
        assertTrue(pulled < plain - 0.03f, "pulled $pulled vs $plain")
        assertTrue(pushed > plain + 0.03f, "pushed $pushed vs $plain")
        // One stop in a log curve moves the code by the curve's own step, not by a linear factor.
        val logStep = plain - pulled
        val linear = identity.compensatingExposure(-1.0, MonitorTransfer.REC709).grey(mid)
        assertTrue(logStep < plain - linear, "N-Log $logStep vs Rec.709 ${plain - linear}")
    }

    @Test
    fun `the remap keeps the cube's size and opaque alpha`() {
        val pulled = identity.compensatingExposure(-2.0, MonitorTransfer.LOG3G10)
        assertEquals(identity.size, pulled.size)
        assertTrue((3 until pulled.rgba.size step 4).all { pulled.rgba[it] == 255.toByte() })
    }
}
