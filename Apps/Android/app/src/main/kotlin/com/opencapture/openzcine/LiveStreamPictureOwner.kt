package com.opencapture.openzcine

import com.opencapture.opencine.nikon.LiveFrameSource

/** Main-thread ownership of the public stream. A watcher has no local picture source. */
internal class LiveStreamPictureOwner(private val stop: () -> Unit) {
    private var selected: LiveFrameSource? = null
    private var stopping = false

    /** Revoke before requesting an asynchronous stop, even if the new route is identical. */
    fun select(next: LiveFrameSource?, running: Boolean) {
        if (next === selected) return
        selected = next
        if (running && !stopping) {
            stopping = true
            stop()
        }
    }

    /** The previous publisher has released its encoder surface. */
    fun publisherEnded() {
        stopping = false
    }

    fun accepts(source: LiveFrameSource): Boolean = !stopping && source === selected
}
