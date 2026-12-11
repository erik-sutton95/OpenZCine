package com.opencapture.openzcine

import com.opencapture.opencine.core.CommandRejection
import com.opencapture.opencine.core.CommandStage
import com.opencapture.opencine.nikon.CameraPropertySnapshot
import com.opencapture.opencine.vocabulary.RecordBlock

/**
 * Why the camera will not record, on the monitor (OpenCine #431). The reasons are decoded in the
 * shared core; this picks which one the record control, the refusal and the announcement name.
 * iOS twin: `MonitorRecordNotice` in `NativeAppRoot.swift`.
 */
internal object MonitorRecordNotices {
    /** The reason the record control dims with: the camera's most actionable one, or null. */
    fun blockedReason(snapshot: CameraPropertySnapshot): String? =
        snapshot.recordBlocks?.let(RecordBlock::primary)?.notice

    /**
     * The reason the monitor announces when it appears: a lasting one (a full card, not the last
     * take still writing), never while a take runs.
     */
    fun announced(snapshot: CameraPropertySnapshot, recording: Boolean): RecordBlock? =
        if (recording) null else snapshot.recordBlocks?.let(RecordBlock::primary)?.takeIf { it.isAnnounced }

    /** The note for a finished record command: a refused start names the camera's reason. */
    fun note(
        stage: CommandStage,
        label: String,
        refusal: List<RecordBlock>,
        fallback: (CommandStage, String) -> String?,
    ): String? {
        if (label == "Record" && stage == CommandStage.Rejected(CommandRejection.CameraRefused)) {
            RecordBlock.primary(refusal)?.let { return it.notice }
        }
        return fallback(stage, label)
    }
}
