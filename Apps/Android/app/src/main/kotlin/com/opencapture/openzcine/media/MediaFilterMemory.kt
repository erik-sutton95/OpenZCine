package com.opencapture.openzcine.media

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf

/**
 * Each camera's Media filters for one app run (#461), as iOS keeps them: leaving and reopening
 * Media keeps the selection. Nothing is stored, so a new launch never starts with a stale filter
 * hiding new takes.
 */
internal class MediaFilterMemory {
    private val states = HashMap<String, MutableState<MediaLibraryFilters>>()

    /** The filter state of camera [cameraID], created empty on first use. */
    fun state(cameraID: String): MutableState<MediaLibraryFilters> =
        states.getOrPut(cameraID) { mutableStateOf(MediaLibraryFilters()) }
}
