package com.opencapture.openzcine

import com.opencapture.opencine.nikon.CameraSessionState
import com.opencapture.opencine.nikon.LiveFrame
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class UvcCaptureTest {
    @Test
    fun `permission binding and a first image are required for every lifecycle owner`() {
        val session = CaptureOnlyCameraSession("HDMI")
        assertIs<CameraSessionState.Disconnected>(session.state.value)
        assertNull(session.beginBinding(permitted = false))
        assertIs<CameraSessionState.Disconnected>(session.state.value)
        val first = assertNotNull(session.beginBinding(permitted = true))
        assertFalse(session.firstFrame(first))
        session.bound(first)
        assertIs<CameraSessionState.Connecting>(session.state.value)
        assertTrue(session.firstFrame(first))
        assertIs<CameraSessionState.Connected>(session.state.value)
        val replacement = assertNotNull(session.beginBinding(permitted = true))
        session.bound(replacement)
        assertFalse(session.firstFrame(first))
        session.fail(first)
        assertIs<CameraSessionState.Connecting>(session.state.value)
        session.fail(replacement)
        assertIs<CameraSessionState.Disconnected>(session.state.value)
        assertFalse(session.firstFrame(replacement))
    }

    @Test
    fun `padded planes with aliased chroma convert directly into the leased pixels`() {
        val y = ByteBuffer.wrap(byteArrayOf(99, 16, -21, 63, 63, 0, 0, 16, -21, 63, 63)).apply { position(1) }
        val uv = ByteBuffer.wrap(byteArrayOf(-128, -128, 102, -16))
        // (63, 102, 240) rounds to (255, 1, 0) in eight-bit video-range BT.709.
        val red = 0xff_ff_01_00.toInt()
        val out = IntArray(8)
        // BT.709 video range inverse matrix, Q14.
        val converter = Yuv420Converter(intArrayOf(16, 19077, 29372, -3494, -8731, 34610))
        converter.convert(
            4, 2, YuvPlane(y, 6, 1), YuvPlane(uv, 4, 2),
            YuvPlane(uv.duplicate().apply { position(1) }, 4, 2), out,
        )
        assertContentEquals(
            intArrayOf(0xff000000.toInt(), -1, red, red, 0xff000000.toInt(), -1, red, red), out,
        )
        assertEquals(1, y.position())
    }

    @Test
    fun `a reader keeps its pixels until it returns and expired frames cannot leak successors`() {
        val pool = CapturePixelPool(capacity = 1)
        val first = assertNotNull(pool.write(2, 1) { it.fill(-1) })
        first.read { pixels ->
            assertNull(pool.write(2, 1) { it.fill(0) })
            assertEquals(-1, pixels[0])
        }
        val next = assertNotNull(pool.write(2, 1) { it.fill(0xff010203.toInt()) })
        assertNull(first.read { it[0] })
        val sample = assertNotNull(next.reduceForScopes(ByteArray(8)))
        assertContentEquals(byteArrayOf(1, 2, 3, -1, 1, 2, 3, -1), sample.rgba)
        pool.retire()
        assertNull(next.read { it[0] })
    }

    @Test
    fun `relay preserves encoded bytes and encodes a current decoded frame only on demand`() {
        val jpeg = byteArrayOf(-1, -40, -1, -39)
        val encoded = LiveFrame(1, jpeg)
        assertSame(jpeg, encoded.relayJpeg(true) { error("already encoded") })
        assertNull(LiveFrame(1, byteArrayOf()).relayJpeg(true) { error("metadata only") })
        val pool = CapturePixelPool()
        val pixels = assertNotNull(pool.write(2, 2) { it.fill(-1) })
        val decoded = CaptureFrame(2, pixels, null)
        assertNull(decoded.relayJpeg(false) { error("no watcher") })
        assertSame(jpeg, decoded.relayJpeg(true) { it.read { jpeg } })
        assertNull(decoded.relayJpeg(true) { byteArrayOf() })
    }
}
