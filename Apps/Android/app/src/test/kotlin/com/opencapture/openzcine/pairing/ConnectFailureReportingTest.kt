package com.opencapture.openzcine.pairing

import com.opencapture.opencine.media.FeedIncidentConnectFailure
import com.opencapture.opencine.nikon.CameraConnectionFailure
import kotlin.test.Test
import kotlin.test.assertEquals

/** Every pairing session hands its failed connects' closed class to the reliability runtime (#480). */
class ConnectFailureReportingTest {
    @Test
    fun `a failed connect reports its closed class and still reaches the phase logger`() {
        val logged = mutableListOf<Pair<String, String>>()
        val reported = mutableListOf<FeedIncidentConnectFailure>()
        var failure: CameraConnectionFailure? = CameraConnectionFailure.TIMEOUT
        val logger = connectFailureReporting({ phase, detail -> logged += phase to detail }, { reported += it }) {
            failure
        }

        logger("handshaking", "")
        logger("failed.ptp", "The camera did not answer.")
        failure = CameraConnectionFailure.BUSY
        logger("failed.usb", "")
        failure = null
        logger("failed.ptp", "Camera connection failed.")

        assertEquals(
            listOf(
                FeedIncidentConnectFailure.TIMEOUT,
                FeedIncidentConnectFailure.BUSY,
                FeedIncidentConnectFailure.OTHER,
            ),
            reported,
        )
        assertEquals(listOf("handshaking", "failed.ptp", "failed.usb", "failed.ptp"), logged.map { it.first })
    }

    @Test
    fun `other phases report nothing`() {
        val reported = mutableListOf<FeedIncidentConnectFailure>()
        val logger = connectFailureReporting({ _, _ -> }, { reported += it }) { CameraConnectionFailure.TIMEOUT }

        listOf("failed", "failed.pairing", "failed.reconnect", "eventChannelEnded", "connected", "propertyWriteSlow")
            .forEach { logger(it, "") }

        assertEquals(emptyList(), reported)
    }
}
