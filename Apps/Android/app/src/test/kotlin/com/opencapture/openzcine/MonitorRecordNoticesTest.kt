package com.opencapture.openzcine

import com.opencapture.opencine.core.CommandRejection
import com.opencapture.opencine.core.CommandStage
import com.opencapture.opencine.nikon.CameraPropertySnapshot
import com.opencapture.opencine.vocabulary.RecordBlock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** OpenCine #431: the monitor says why the camera will not record (iOS `MonitorRecordNoticeTests`). */
class MonitorRecordNoticesTest {
    private val refused = CommandStage.Rejected(CommandRejection.CameraRefused)

    @Test
    fun theCamerasReasonDimsRecordWhileItIsNotRecording() {
        val full = CameraPropertySnapshot(recordBlocks = listOf(RecordBlock.STILL_WRITING, RecordBlock.CARD_FULL))
        assertEquals("Not recording: The card is full.", MonitorRecordNotices.blockedReason(full))
        assertNull(MonitorRecordNotices.blockedReason(CameraPropertySnapshot(recordBlocks = emptyList())))
        assertNull(MonitorRecordNotices.blockedReason(CameraPropertySnapshot()))
    }

    @Test
    fun onlyALastingReasonIsAnnouncedAndNeverDuringATake() {
        val full = CameraPropertySnapshot(recordBlocks = listOf(RecordBlock.CARD_FULL))
        val writing = CameraPropertySnapshot(recordBlocks = listOf(RecordBlock.STILL_WRITING))
        assertEquals(RecordBlock.CARD_FULL, MonitorRecordNotices.announced(full, recording = false))
        assertNull(MonitorRecordNotices.announced(full, recording = true))
        assertNull(MonitorRecordNotices.announced(writing, recording = false))
    }

    @Test
    fun aRefusedStartNamesTheCamerasReason() {
        val fallback: (CommandStage, String) -> String? = { _, label -> "fallback $label" }
        assertEquals(
            "Not recording: The card is write-protected.",
            MonitorRecordNotices.note(refused, "Record", listOf(RecordBlock.CARD_WRITE_PROTECTED), fallback),
        )
        assertEquals("fallback Record", MonitorRecordNotices.note(refused, "Record", emptyList(), fallback))
        assertEquals(
            "fallback Stop",
            MonitorRecordNotices.note(refused, "Stop", listOf(RecordBlock.CARD_FULL), fallback),
        )
        assertEquals(
            "fallback Record",
            MonitorRecordNotices.note(CommandStage.OutcomeUnknown, "Record", listOf(RecordBlock.CARD_FULL), fallback),
        )
    }
}
