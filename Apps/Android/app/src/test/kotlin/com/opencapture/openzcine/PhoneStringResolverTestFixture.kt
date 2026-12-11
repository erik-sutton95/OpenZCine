package com.opencapture.openzcine

import com.opencapture.opencine.nikon.CameraPropertyRefreshStatus
import com.opencapture.opencine.nikon.CameraPropertySnapshot
import com.opencapture.opencine.nikon.CameraSessionState

internal val testPhoneStrings =
    PhoneStringResolver { resource, args ->
        when (resource) {
            R.string.command_section_image -> "Image"
            R.string.command_section_exposure -> "Exposure"
            R.string.command_section_focus -> "Focus"
            R.string.command_section_audio -> "Audio"
            R.string.command_section_monitor -> "Monitor"
            R.string.command_section_timecode -> "Timecode"
            R.string.command_title_rec_tc -> "Rec TC"
            R.string.command_title_tc_run -> "Run"
            R.string.command_title_drop_frame -> "Drop Frame"
            R.string.command_title_tc_origin -> "Origin"
            R.string.command_title_tone -> "Tone"
            R.string.command_title_picture_profile -> "Picture Profile"
            R.string.command_title_grid -> "Grid"
            R.string.command_title_evr -> "e-VR"
            R.string.command_reason_picture_profile ->
                "Set the Picture Control in the camera's video menu."
            R.string.command_reason_picture_profile_sdr ->
                "Picture Controls apply only to SDR recording."
            R.string.temperature_ok -> "OK"
            R.string.command_failure_unsupported -> "Limited by camera"
            R.string.command_limited_readback ->
                "Camera property readback is limited: ${args[0]}."
            R.string.command_reason_aperture ->
                "This camera did not provide apertures for the mounted lens."
            R.string.command_reason_aperture_camera_owned -> "The camera sets the aperture in this mode."
            R.string.command_reason_evr ->
                "Electronic VR is unavailable for this camera or active codec."
            R.string.command_shutter_wait_lock -> "Waiting for the camera shutter lock state."
            R.string.command_shutter_locked -> "Shutter is locked on the camera."
            R.string.command_iso_recording_locked -> "ISO is locked while recording in R3D NE."
            R.string.command_iso_recording_wait ->
                "ISO is unavailable during recording until codec readback completes."
            R.string.command_reason_slot_active -> "The camera records video to this card."
            R.string.command_reason_slot_recording ->
                "Switch card slots while the camera is not recording."
            R.string.command_reason_slot_unknown ->
                "The camera has not said which card it records to."
            else -> "resource-$resource"
        }
    }

/** Test-only overload that keeps pure dashboard fixtures independent of Android resources. */
internal fun commandDashboardPresentation(
    snapshot: CameraPropertySnapshot,
    refreshStatus: CameraPropertyRefreshStatus,
    sessionState: CameraSessionState,
    tileOrder: List<CommandTileKind>,
    recording: Boolean = false,
    remoteModeHeld: Boolean = false,
): CommandDashboardPresentation =
    commandDashboardPresentation(
        snapshot = snapshot,
        refreshStatus = refreshStatus,
        sessionState = sessionState,
        tileOrder = tileOrder,
        strings = testPhoneStrings,
        recording = recording,
        remoteModeHeld = remoteModeHeld,
    )
