package com.opencapture.openzcine.diagnostics

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Multiview stage log and the camera capability scan in the shared report (#480). */
class MultiviewDiagnosticsTest {
    private val metadata =
        DiagnosticReportMetadata(
            generatedAtMillis = 1_000,
            appVersion = "0.2.5",
            buildNumber = 1,
            androidApi = 34,
            deviceClass = DiagnosticDeviceClass.PHONE,
        )

    @Test
    fun `multiview lines are kept as one redacted bounded line each and reach the report`() {
        val store = DiagnosticEventStore(temporaryEventFile(), nowMillis = { 1_000 })
        store.recordMultiview("multiview: add failed stage=open error=SocketTimeoutException")
        store.recordMultiview("multiview: two\nlines")
        store.recordMultiview("multiview: owner alex@example.com")
        store.recordMultiview("multiview: " + "x".repeat(400))
        store.recordMultiview("   ")

        val lines = store.recentMultiviewLines()
        assertEquals(4, lines.size)
        assertEquals("1000 multiview: add failed stage=open error=SocketTimeoutException", lines[0])
        assertEquals("1000 multiview: two lines", lines[1])
        assertEquals("1000 multiview: owner <email>", lines[2])
        assertEquals("1000 ".length + DiagnosticEventStore.MULTIVIEW_MAXIMUM_LINE_LENGTH, lines[3].length)

        val report = render(multiview = lines)
        assertTrue(report.contains("Multiview log"))
        assertTrue(report.contains("multiview: add failed stage=open"))
        assertFalse(report.contains("alex"))
        // The activity log an anonymous report may carry stays closed codes only.
        assertTrue(store.privacyFilteredActivityLog().isEmpty())
    }

    @Test
    fun `multiview lines persist and come back after a restart`() {
        val file = temporaryEventFile()
        val first = DiagnosticEventStore(file, nowMillis = { 2_000 })
        first.recordMultiview("multiview: scene active")
        first.flush()

        val second = DiagnosticEventStore(file, nowMillis = { 3_000 })
        assertEquals(listOf("2000 multiview: scene active"), second.recentMultiviewLines())
    }

    @Test
    fun `the multiview log is bounded`() {
        val store = DiagnosticEventStore(temporaryEventFile(), nowMillis = { 1_000 })
        repeat(DiagnosticEventStore.MULTIVIEW_MAXIMUM_LINES + 50) { store.recordMultiview("multiview: line $it") }
        val lines = store.recentMultiviewLines()
        assertEquals(DiagnosticEventStore.MULTIVIEW_MAXIMUM_LINES, lines.size)
        assertTrue(lines.last().endsWith("line ${DiagnosticEventStore.MULTIVIEW_MAXIMUM_LINES + 49}"))
    }

    @Test
    fun `the capability scan is its own report section`() {
        val scanned = render(capabilityScan = "OpenCine Nikon capability scan v1\nmodel: Z 6_3\n")
        assertTrue(scanned.contains("Camera capability scan\n----------------------\nOpenCine Nikon capability scan v1\nmodel: Z 6_3\n"))
        assertTrue(scanned.contains("never its serial number"))

        val none = render()
        assertTrue(none.contains("Camera capability scan"))
        assertTrue(none.contains("No camera was connected when this report was made."))
        assertTrue(none.contains("No retained Multiview lines."))
    }

    private fun render(multiview: List<String> = emptyList(), capabilityScan: String? = null): String =
        DiagnosticReportRenderer.render(
            metadata = metadata,
            events = emptyList(),
            historicalExits = emptyList(),
            multiview = multiview,
            capabilityScan = capabilityScan,
        )

    private fun temporaryEventFile(): File =
        Files.createTempDirectory("openzcine-multiview-diagnostics").resolve("events.log").toFile()
}
