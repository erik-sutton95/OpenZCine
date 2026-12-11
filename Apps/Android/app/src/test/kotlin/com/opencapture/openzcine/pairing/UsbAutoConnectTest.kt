package com.opencapture.openzcine.pairing

import com.opencapture.opencine.nikon.SavedCameraRecord
import com.opencapture.opencine.nikon.SavedCameraTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Auto USB Connect (#478): opt-in, one camera, idle app, once per attachment. */
class UsbAutoConnectTest {
    private fun saved(host: String, transport: SavedCameraTransport = SavedCameraTransport.USB_C) =
        SavedCameraRecord(
            host = host,
            cameraName = "Nikon ZR",
            transport = transport,
            lastSeenAtEpochMillis = null,
            wifiSsid = null,
        )

    private val cameraA = saved("usb:camera-a")
    private val cameraB = saved("usb:camera-b")

    private fun candidate(
        enabled: Boolean = true,
        saved: List<SavedCameraRecord> = listOf(cameraA),
        attachedCameraCount: Int = 1,
        readyHosts: Set<String> = setOf(cameraA.host),
        attemptedHosts: Set<String> = emptySet(),
        suppressedHosts: Set<String> = emptySet(),
    ) = usbAutoConnectCandidate(enabled, saved, attachedCameraCount, readyHosts, attemptedHosts, suppressedHosts)

    @Test
    fun `plugging in a saved USB camera only lists it until the operator turns the setting on`() {
        assertNull(candidate(enabled = false))
        assertEquals(cameraA, candidate(enabled = true))
    }

    @Test
    fun `a second USB camera leaves the choice to the operator`() {
        assertNull(
            candidate(
                saved = listOf(cameraA, cameraB),
                attachedCameraCount = 2,
                readyHosts = setOf(cameraA.host, cameraB.host),
            ),
        )
        // A second body still waiting for USB permission makes the choice just as ambiguous.
        assertNull(candidate(attachedCameraCount = 2, readyHosts = setOf(cameraA.host)))
    }

    @Test
    fun `a camera with no saved USB setup is listed, not connected`() {
        assertNull(candidate(saved = emptyList()))
        assertNull(candidate(saved = listOf(saved(cameraA.host, SavedCameraTransport.INFRASTRUCTURE))))
    }

    @Test
    fun `one attempt per attachment and a deliberate disconnect holds the camera`() {
        assertNull(candidate(attemptedHosts = setOf(cameraA.host)))
        assertNull(candidate(suppressedHosts = setOf(cameraA.host)))
        assertNull(candidate(readyHosts = emptySet()))
    }
}
