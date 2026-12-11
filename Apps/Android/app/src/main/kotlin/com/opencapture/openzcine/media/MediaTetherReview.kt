package com.opencapture.openzcine.media

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opencapture.opencine.cameracontrols.MonitorMediaGalleryFilterAction
import com.opencapture.opencine.cameracontrols.MonitorMediaGallerySessionFilter
import com.opencapture.opencine.media.MediaAssetID
import com.opencapture.opencine.media.MonitorMediaFollowLatest
import com.opencapture.opencine.media.MonitorMediaProjectionResult
import com.opencapture.opencine.media.MonitorMediaTetherSession
import com.opencapture.monitorui.MonitorMediaFilterChoice

/**
 * Tethered review state the media browser keeps for one app run (#439, iOS `MediaTetherReview`):
 * one session per camera bucket, begun when the app first connects to it and kept across
 * reconnects, the operator's scope and Follow Latest. Nothing is stored; membership is each
 * capture's card date.
 */
internal class MediaTetherReview(private val clock: () -> Long = System::currentTimeMillis) {
    private val sessions = mutableStateMapOf<String, MonitorMediaTetherSession>()
    /** Whether the gallery shows only the current session's captures. */
    var scopesToSession by mutableStateOf(false)
    /** Whether each completed listing opens the capture it added. */
    var followsLatest by mutableStateOf(false)
    private var follow = MonitorMediaFollowLatest()
    private var followBucket: String? = null

    /** The session of camera bucket [bucket], if the app connected to it in this run. */
    fun session(bucket: String): MonitorMediaTetherSession? = sessions[bucket]

    /** Begins [bucket]'s session now unless this run already has one (a reconnect keeps it). */
    fun begin(bucket: String) {
        if (bucket !in sessions) sessions[bucket] = MonitorMediaTetherSession(clock())
    }

    /** The session scope's lower bound while the operator scopes [bucket]'s gallery to it. */
    fun capturedSince(bucket: String): String? = if (scopesToSession) sessions[bucket]?.capturedSince else null

    /** The shared form's SESSION row for [bucket]; null without a session. */
    fun filter(bucket: String): MonitorMediaGallerySessionFilter? = sessions[bucket]?.let { session ->
        MonitorMediaGallerySessionFilter(
            choices = session.scopeChoices.map { MonitorMediaFilterChoice(it.first, it.second) },
            scope = if (scopesToSession) MonitorMediaTetherSession.SESSION_SCOPE_ID else MonitorMediaTetherSession.ALL_SCOPE_ID,
            followsLatest = followsLatest,
        )
    }

    /** Applies a SESSION row action for [bucket]; false for every other action. */
    fun apply(action: MonitorMediaGalleryFilterAction, bucket: String): Boolean {
        when (action) {
            is MonitorMediaGalleryFilterAction.SessionScope ->
                scopesToSession = action.id == MonitorMediaTetherSession.SESSION_SCOPE_ID
            MonitorMediaGalleryFilterAction.FollowLatest -> followsLatest = !followsLatest
            MonitorMediaGalleryFilterAction.NewSession -> {
                sessions[bucket] = MonitorMediaTetherSession(clock())
                scopesToSession = true
            }
            MonitorMediaGalleryFilterAction.Reset -> {
                scopesToSession = false
                return false
            }
            else -> return false
        }
        return true
    }

    /**
     * Learns a completed listing of [bucket] and returns the arrival to open, if any. Another
     * camera's listing starts over, so switching cameras never opens its whole card.
     */
    fun observe(bucket: String, listing: List<MonitorMediaFollowLatest.Entry>, result: MonitorMediaProjectionResult): MediaAssetID? {
        if (followBucket != bucket) {
            followBucket = bucket
            follow = MonitorMediaFollowLatest()
        }
        follow.isOn = followsLatest
        return follow.observe(listing, result)
    }
}
