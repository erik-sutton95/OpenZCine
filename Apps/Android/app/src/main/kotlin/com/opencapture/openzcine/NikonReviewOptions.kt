package com.opencapture.openzcine

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.opencapture.monitorui.settings.MonitorSettingsChoices
import com.opencapture.monitorui.settings.MonitorSettingsInlineRow
import com.opencapture.monitorui.settings.MonitorSettingsSwitchInlineRow
import com.opencapture.opencine.appkit.MonitorReviewDuration

/** Nikon supplies review preferences to the shared inspector's typed extension slot. */
@Composable
internal fun NikonReviewOptions(assists: NikonAssists) {
    val options = assists.reviewOptions
    MonitorSettingsInlineRow(stringResource(R.string.ui_review_duration), showTopDivider = false, stacked = true,
        help = stringResource(R.string.ui_how_long_the_captured_frame_stays)) {
        MonitorSettingsChoices(MonitorReviewDuration.entries, options.duration, accentSelection = true,
            title = MonitorReviewDuration::label) {
            assists.updateReviewOptions(options.copy(duration = it))
        }
    }
    MonitorSettingsSwitchInlineRow(stringResource(R.string.ui_focus_point), options.showsFocusPoint,
        help = stringResource(R.string.ui_overlay_the_af_box_the_shot)) {
        assists.updateReviewOptions(options.copy(showsFocusPoint = !options.showsFocusPoint))
    }
    MonitorSettingsSwitchInlineRow(stringResource(R.string.ui_capture_info), options.showsCaptureInfo,
        help = stringResource(R.string.ui_show_the_shot_s_iso_shutter)) {
        assists.updateReviewOptions(options.copy(showsCaptureInfo = !options.showsCaptureInfo))
    }
}
