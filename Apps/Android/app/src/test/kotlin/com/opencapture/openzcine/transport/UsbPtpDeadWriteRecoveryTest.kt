package com.opencapture.openzcine.transport

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Z 6III OnePlus 15 reconnect (Discussion #12): bulk-out returns -1 for the
 * 12-byte GetDeviceInfo container even when GET_DEVICE_STATUS reads OK. Reset
 * without retrying this write made every reconnect fail in the UI.
 */
class UsbPtpDeadWriteRecoveryTest {
    private val probe = byteArrayOf(12, 0, 0, 0, 1, 0, 1, 16, 0, 0, 0, 0)

    @Test
    fun `a healthy write is returned and never resets`() {
        var writes = 0
        var resets = 0
        val outcome =
            UsbBulkOutWriter { 0L }.transfer(probe, 1000,
                isClosed = { false },
                write = {
                    writes += 1
                    12
                },
                reset = { resets += 1; true },
            )

        assertEquals(12, outcome.byteCount)
        assertFalse(outcome.recoveryAttempted)
        assertFalse(outcome.retried)
        assertEquals(1, writes)
        assertEquals(0, resets)
    }

    @Test
    fun `a dead write resets once and retries the same transfer`() {
        val writes = mutableListOf<Int>()
        var resets = 0
        val outcome =
            UsbBulkOutWriter { 0L }.transfer(probe, 1000,
                isClosed = { false },
                write = {
                    val result = if (writes.isEmpty()) -1 else 12
                    writes += result
                    result
                },
                reset = { resets += 1; true },
            )

        assertEquals(12, outcome.byteCount)
        assertTrue(outcome.recoveryAttempted)
        assertTrue(outcome.retried)
        assertEquals(listOf(-1, 12), writes)
        assertEquals(1, resets)
    }

    @Test
    fun `a successful or partial write permanently spends the establishment probe`() {
        for (first in listOf(1, 12)) {
            val writer = UsbBulkOutWriter { 0L }
            assertEquals(first, writer.transfer(probe, 1000, { false }, { first }, { error("reset") }).byteCount)
            val lost = writer.transfer(probe, 1000, { false }, { -1 }, { error("mid-session reset") })
            assertEquals(-1, lost.byteCount)
            assertFalse(lost.retried)
        }
    }

    @Test
    fun `only the initial command phase GetDeviceInfo with transaction zero is safe`() {
        for (bytes in listOf(
            probe.copyOf().apply { this[6] = 2 },
            probe.copyOf().apply { this[8] = 1 },
            probe.copyOf().apply { this[4] = 2 },
            probe.copyOf(8),
        )) {
            val result = UsbBulkOutWriter { 0L }.transfer(bytes, 1000, { false }, { -1 }, { error("unsafe replay") })
            assertEquals(-1, result.byteCount)
            assertFalse(result.retried)
        }
    }

    @Test
    fun `retry requires settlement within the original timeout`() {
        for ((settled, cost, budgets) in listOf(
            Triple(false, 50L, listOf(500)), Triple(true, 450L, listOf(500)), Triple(true, 200L, listOf(500, 250)),
        )) {
            var now = 0L
            val writes = mutableListOf<Int>()
            val result = UsbBulkOutWriter { now }.transfer(
                probe, 500, { false },
                write = { budget ->
                    writes += budget
                    now += 50
                    if (writes.size == 1) -1 else 12
                },
                reset = { deadline ->
                    assertEquals(450, deadline.remaining())
                    now += cost
                    settled
                },
            )
            assertEquals(budgets, writes)
            assertEquals(if (budgets.size == 1) -1 else 12, result.byteCount)
        }
    }

    @Test
    fun `a closed connection never writes or resets`() {
        var writes = 0
        var resets = 0
        val outcome =
            UsbBulkOutWriter { 0L }.transfer(probe, 1000,
                isClosed = { true },
                write = {
                    writes += 1
                    12
                },
                reset = { resets += 1; true },
            )

        assertEquals(-1, outcome.byteCount)
        assertFalse(outcome.recoveryAttempted)
        assertFalse(outcome.retried)
        assertEquals(0, writes)
        assertEquals(0, resets)
    }

    @Test
    fun `closing during reset still reports failure after the one-shot recovery`() {
        var closed = false
        var writes = 0
        val outcome =
            UsbBulkOutWriter { 0L }.transfer(probe, 1000,
                isClosed = { closed },
                write = {
                    writes += 1
                    -1
                },
                reset = { closed = true; true },
            )

        assertEquals(-1, outcome.byteCount)
        assertTrue(outcome.recoveryAttempted)
        assertFalse(outcome.retried)
        assertEquals(1, writes)
    }
}
