package com.opencapture.openzcine.diagnostics

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Share Diagnostics reads the monitor camera's capability scan first, when there is one (#480). */
@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticsShareTest {
    private val scope = TestScope(StandardTestDispatcher())

    @Test
    fun `with no camera the report is sent at once and its result returned`() {
        var unavailable = 0
        val share = DiagnosticsShare(scope, { null }) { unavailable += 1 }
        val sent = mutableListOf<String?>()

        assertTrue(share.share { sent += it; true })
        assertFalse(share.share { sent += it; false })

        assertEquals(listOf<String?>(null, null), sent)
        assertEquals(0, unavailable)
    }

    @Test
    fun `with a camera the scan is read before the report is sent`() {
        val scan = CompletableDeferred<String?>()
        var reads = 0
        var unavailable = 0
        val share = DiagnosticsShare(scope, { suspend { reads += 1; scan.await() } }) { unavailable += 1 }
        val sent = mutableListOf<String?>()

        assertTrue(share.share { sent += it; true })
        scope.advanceUntilIdle()
        assertTrue(sent.isEmpty())
        // A second tap while the scan reads starts no second scan.
        assertTrue(share.share { sent += "second"; true })

        scan.complete("OpenCine Nikon capability scan v1")
        scope.advanceUntilIdle()
        assertEquals(listOf<String?>("OpenCine Nikon capability scan v1"), sent)
        assertEquals(1, reads)
        assertEquals(0, unavailable)
    }

    @Test
    fun `a report that cannot be sent after the scan says so`() {
        var unavailable = 0
        val share = DiagnosticsShare(scope, { suspend { "scan" } }) { unavailable += 1 }

        assertTrue(share.share { false })
        scope.advanceUntilIdle()
        assertEquals(1, unavailable)

        // The next request reads again.
        var sent: String? = null
        share.share { sent = it; true }
        scope.advanceUntilIdle()
        assertEquals("scan", sent)
    }
}
