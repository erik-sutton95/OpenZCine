package com.opencapture.openzcine

import com.opencapture.openzcine.lut.StoredLutSelection
import com.opencapture.openzcine.lut.fromPersisted
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** #426 shared vectors. iOS mirrors: `LUTLibraryTests` `recordingLUTFollowsTheToneThenTheCodec`, `defaultRedLUTPrefersREDsDefaultMediumRollOff`. */
class RecordingLutTest {
    @Test
    fun `the default look follows the tone then the codec`() {
        assertEquals(FeedLut.LOG3G10_709, RecordingLut.builtIn("Log3G10", "H.265"))
        assertEquals(FeedLut.NLOG_709, RecordingLut.builtIn("N-Log", "R3D NE"))
        assertNull(RecordingLut.builtIn("SDR", "H.265"))
        assertNull(RecordingLut.builtIn("HLG", "ProRes 422 HQ"))
        assertEquals(FeedLut.LOG3G10_709, RecordingLut.builtIn(null, "R3D NE"))
        assertEquals(FeedLut.NLOG_709, RecordingLut.builtIn(null, "N-RAW"))
        assertEquals(FeedLut.NLOG_709, RecordingLut.builtIn(null, null))
        val red = requireNotNull(StoredLutSelection.fromPersisted("RED", "red-000000000002.cube"))
        assertEquals(FeedLutSelection.Stored(red), RecordingLut.selection("Log3G10", null, red))
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.LOG3G10_709), RecordingLut.selection("Log3G10", null, null))
        // RED's presets read Log3G10 only: an N-Log recording keeps the N-Log conversion.
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.NLOG_709), RecordingLut.selection("N-Log", null, red))
        assertNull(RecordingLut.selection("SDR", null, red))
    }

    @Test
    fun `RED's default is medium contrast with medium roll-off then soft`() {
        val hard = "RWG_Log3G10 to REC709_BT1886 with MEDIUM_CONTRAST and R_1_Hard size_33 v1.13.cube"
        val medium = "RWG_Log3G10 to REC709_BT1886 with MEDIUM_CONTRAST and R_2_Medium size_33 v1.13.cube"
        val soft = "RWG_Log3G10 to REC709_BT1886 with MEDIUM_CONTRAST and R_3_Soft size_33 v1.13.cube"
        val verySoft = "RWG_Log3G10 to REC709_BT1886 with MEDIUM_CONTRAST and R_4_VerySoft size_33 v1.13.cube"
        val highMedium = "RWG_Log3G10 to REC709_BT1886 with HIGH_CONTRAST and R_2_Medium size_33 v1.13.cube"
        val rec2020Medium = "RWG_Log3G10 to REC2020_BT1886 with MEDIUM_CONTRAST and R_2_Medium size_33 v1.13.cube"
        assertEquals(medium, RecordingLut.defaultRedFileName(listOf(rec2020Medium, highMedium, verySoft, soft, hard, medium)))
        assertEquals(soft, RecordingLut.defaultRedFileName(listOf(rec2020Medium, highMedium, verySoft, hard, soft)))
        assertEquals(verySoft, RecordingLut.defaultRedFileName(listOf(rec2020Medium, highMedium, verySoft, hard)))
        assertEquals(highMedium, RecordingLut.defaultRedFileName(listOf(rec2020Medium, highMedium)))
        assertEquals(rec2020Medium, RecordingLut.defaultRedFileName(listOf(rec2020Medium)))
        assertNull(RecordingLut.defaultRedFileName(emptyList()))
    }
}
