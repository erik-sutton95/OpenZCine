package com.opencapture.openzcine.media

import androidx.media3.common.PlaybackException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** #440: a clip this phone cannot decode (ProRes) says so instead of showing a failed player. */
class PlaybackFailureMessageTest {
    @Test
    fun `an undecodable video track or decoder error names the codec problem`() {
        assertEquals(UNDECODABLE_VIDEO_NOTICE, playbackFailureMessage(null, cacheFailed = false, videoUndecodable = true))
        for (code in listOf(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)) {
            assertEquals(UNDECODABLE_VIDEO_NOTICE, playbackFailureMessage(code, cacheFailed = false))
        }
        assertTrue("ProRes" in UNDECODABLE_VIDEO_NOTICE)
    }

    @Test
    fun `a failed transfer outranks the codec notice and healthy playback says nothing`() {
        assertTrue(playbackFailureMessage(null, cacheFailed = true, videoUndecodable = true)!!.startsWith("Camera media transfer failed"))
        assertTrue(playbackFailureMessage(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, cacheFailed = false)!!.startsWith("Couldn't play"))
        assertNull(playbackFailureMessage(null, cacheFailed = false))
    }
}
