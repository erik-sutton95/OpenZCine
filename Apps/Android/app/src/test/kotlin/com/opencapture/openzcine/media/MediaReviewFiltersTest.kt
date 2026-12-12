package com.opencapture.openzcine.media

import com.opencapture.opencine.appkit.MonitorMediaSort
import com.opencapture.opencine.cameracontrols.MonitorMediaGalleryFilterAction
import com.opencapture.opencine.media.MonitorMediaShape
import com.opencapture.opencine.nikon.NikonMediaClipRecord
import com.opencapture.opencine.nikon.NikonMediaContentKind
import com.opencapture.opencine.nikon.NikonStillPhotoClassification
import com.opencapture.opencine.nikon.NikonStillPreviewStrategy
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** SIMULATED #461 Media filters over the actual gallery projection; no camera session. */
class MediaReviewFiltersTest {
    private fun clip(name: String, handle: Long, date: String, width: Int = 6048, height: Int = 4000) =
        NikonMediaClipRecord(handle, 11, 2, date, width, height, name, NikonMediaContentKind.STILL_PHOTO,
            NikonStillPhotoClassification("JPEG", NikonStillPreviewStrategy.THUMBNAIL_ONLY))
    private val wide = clip("WIDE.JPG", 1, "20261211T090000")
    private val portrait = clip("PORTRAIT.JPG", 2, "20261211T090001")
    private val old = clip("OLD.JPG", 3, "20261209T090000")
    private fun project(filters: MediaLibraryFilters, ratings: Map<String, Int>) =
        NikonAppGalleryProjection(listOf(wide, portrait, old), emptyMap(), MediaLibraryCategory.PHOTOS, emptySet(),
            "cam", MonitorMediaSort.NEWEST, filters, LocalDate.of(2026, 12, 11), ratings = ratings,
            orientation = { key -> if (key == portrait.libraryKey("cam")) 6 else null })

    @Test fun ratingsMirroredIntoTheIndexDriveTheRatingFilter() {
        val index = MediaLibraryIndex(MemoryPreferences())
        index.setRating("cam", wide, 2)
        index.setRating("cam", portrait, 4)
        index.setRating("cam", old, 5)
        index.setRating("cam", old, 5)
        assertEquals(mapOf(wide.libraryKey("cam") to 2, portrait.libraryKey("cam") to 4, old.libraryKey("cam") to 5),
            index.ratings("cam"))
        assertTrue(index.ratings("other").isEmpty())

        var filters = MediaLibraryFilters()
        val options = project(filters, index.ratings("cam")).filterOptions
        assertEquals(listOf(3, 4, 5), options.ratings)
        assertEquals(listOf(MonitorMediaShape.WIDE, MonitorMediaShape.TALL), options.shapes)
        assertEquals(listOf("20261211", "20261209"), options.captureDays)

        filters = filters.applying(MonitorMediaGalleryFilterAction.Rating("3"), options)
        assertEquals(listOf("PORTRAIT.JPG", "OLD.JPG"),
            project(filters, index.ratings("cam")).gridClips.map { it.filename })
        filters = filters.applying(MonitorMediaGalleryFilterAction.Shape("WIDE"), options)
        assertEquals(listOf("OLD.JPG"), project(filters, index.ratings("cam")).gridClips.map { it.filename })
        filters = filters.applying(MonitorMediaGalleryFilterAction.DateWindow("20261211"), options)
        assertTrue(project(filters, index.ratings("cam")).gridClips.isEmpty())
        assertEquals(3, filters.activeCount)
        // Unoffered choices change nothing; a second tap clears a single choice.
        assertEquals(filters, filters.applying(MonitorMediaGalleryFilterAction.Rating("1"), options))
        assertEquals(filters, filters.applying(MonitorMediaGalleryFilterAction.DateWindow("20260101"), options))
        filters = filters.applying(MonitorMediaGalleryFilterAction.DateWindow("20261211"), options)
        assertNull(filters.captureDay)
        assertEquals(MediaLibraryFilters(), filters.applying(MonitorMediaGalleryFilterAction.Reset, options))
    }

    @Test fun theFilterMemoryKeepsEachCamerasFiltersForTheRun() {
        val memory = MediaFilterMemory()
        memory.state("cam").value = MediaLibraryFilters(minimumRating = 3)
        assertSame(memory.state("cam"), memory.state("cam"))
        assertEquals(3, memory.state("cam").value.minimumRating)
        assertEquals(MediaLibraryFilters(), memory.state("other").value)
    }

    @Test fun theDateChoicesReadAsShortDays() {
        val options = project(MediaLibraryFilters(), emptyMap()).filterOptions
        val form = nikonGalleryFilters(MediaLibraryFilters(), options, emptyList(), currentYear = 2026)
        assertEquals(listOf("11 DEC", "9 DEC"), form.dateWindows.map { it.label })
        assertEquals(listOf("WIDE", "TALL"), form.shapes.map { it.label })
    }

    private class MemoryPreferences : MediaLibraryPreferences {
        private val values = mutableMapOf<String, String>()
        override fun getString(key: String): String? = values[key]
        override fun putString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }
}
