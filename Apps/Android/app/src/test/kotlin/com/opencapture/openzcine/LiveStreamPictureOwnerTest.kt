package com.opencapture.openzcine

import com.opencapture.opencine.nikon.LiveFrame
import com.opencapture.opencine.nikon.LiveFrameSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.emptyFlow

class LiveStreamPictureOwnerTest {
    private class Feed : LiveFrameSource {
        override val frames = emptyFlow<LiveFrame>()
    }

    @Test
    fun switchingToAWatcherStopsThePublisherAndRejectsLateFrames() {
        val camera = Feed()
        val watched = Feed()
        var stops = 0
        val owner = LiveStreamPictureOwner { stops++ }
        owner.select(camera, running = false)
        owner.select(camera, running = true)
        assertTrue(owner.accepts(camera))
        assertFalse(owner.accepts(watched))
        assertEquals(0, stops)

        owner.select(null, running = true)
        assertEquals(1, stops)
        assertFalse(owner.accepts(camera))
        assertFalse(owner.accepts(watched))
    }

    @Test
    fun replacementCannotSubmitWhileTheOldPublisherIsStopping() {
        val first = Feed()
        val next = Feed()
        val owner = LiveStreamPictureOwner {}
        owner.select(first, running = false)
        owner.select(next, running = true)
        assertFalse(owner.accepts(next))
        assertFalse(owner.accepts(first))
        owner.publisherEnded()
        assertTrue(owner.accepts(next))
        assertFalse(owner.accepts(first))
    }
}
