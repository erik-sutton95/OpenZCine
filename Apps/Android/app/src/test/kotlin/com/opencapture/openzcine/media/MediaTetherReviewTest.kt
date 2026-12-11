package com.opencapture.openzcine.media

import com.opencapture.opencine.appkit.MonitorMediaSort
import com.opencapture.opencine.cameracontrols.MonitorMediaGalleryFilterAction
import com.opencapture.opencine.nikon.NikonMediaClipRecord
import com.opencapture.opencine.nikon.NikonMediaContentKind
import com.opencapture.opencine.nikon.NikonStillPhotoClassification
import com.opencapture.opencine.nikon.NikonStillPreviewStrategy
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** SIMULATED #439 tether review over the actual gallery projection; no camera events. */
class MediaTetherReviewTest {
    private var now = LocalDateTime.of(2026, 12, 11, 14, 32, 10).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val review = MediaTetherReview { now }
    private fun clip(name: String, handle: Long, date: String) =
        NikonMediaClipRecord(handle, 11, 2, date, 6048, 4000, name, NikonMediaContentKind.STILL_PHOTO,
            NikonStillPhotoClassification(if (name.endsWith("JPG")) "JPEG" else "NEF", NikonStillPreviewStrategy.THUMBNAIL_ONLY))
    private fun project(clips: List<NikonMediaClipRecord>) =
        NikonAppGalleryProjection(clips, emptyMap(), MediaLibraryCategory.PHOTOS, emptySet(), "cam", MonitorMediaSort.NEWEST,
            MediaLibraryFilters(), LocalDate.of(2026, 12, 11), capturedSince = review.capturedSince("cam"))

    @Test fun theSessionScopeKeepsCapturesSinceTheFirstConnectAndResetRestoresAllMedia() {
        assertNull(review.filter("cam"))
        review.begin("cam")
        now += 3_600_000
        review.begin("cam") // A reconnect keeps the session.
        val rows = listOf(clip("MORNING.JPG", 1, "20261211T090000"), clip("TETHER.JPG", 2, "20261211T143300"))
        assertEquals(listOf("SESSION 11 DEC 14:32", "ALL MEDIA"), review.filter("cam")?.choices?.map { it.label })
        assertEquals(2, project(rows).gridClips.size)
        assertTrue(review.apply(MonitorMediaGalleryFilterAction.SessionScope("session"), "cam"))
        assertEquals(listOf("TETHER.JPG"), project(rows).gridClips.map { it.filename })
        // Clear all also returns the scope to all media, and the filters still reset.
        assertEquals(false, review.apply(MonitorMediaGalleryFilterAction.Reset, "cam"))
        assertEquals(2, project(rows).gridClips.size)
    }

    @Test fun followLatestOpensOnlyTheCaptureACompletedListingAdds() {
        review.begin("cam")
        val first = project(listOf(clip("A.JPG", 1, "20261211T120000")))
        assertNull(review.observe("cam", first.followListing, first.result))
        review.apply(MonitorMediaGalleryFilterAction.FollowLatest, "cam")
        val second = project(listOf(clip("A.JPG", 1, "20261211T120000"), clip("B.NEF", 3, "20261211T120500"),
            clip("B.JPG", 2, "20261211T120500")))
        // The RAW+JPEG pair shows its JPEG, so that is what opens.
        val opened = review.observe("cam", second.followListing, second.result)
        assertEquals(clip("B.JPG", 2, "20261211T120500").libraryKey("cam"), opened?.let(second::libraryKey))
        assertNull(review.observe("cam", second.followListing, second.result))
        // Another camera's listing is a new baseline, never a burst of arrivals.
        val other = project(listOf(clip("C.JPG", 9, "20261211T130000")))
        assertNull(review.observe("other", other.followListing, other.result))
    }
}
