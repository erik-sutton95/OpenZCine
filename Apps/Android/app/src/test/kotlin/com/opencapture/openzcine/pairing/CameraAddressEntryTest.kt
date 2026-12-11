package com.opencapture.openzcine.pairing

import com.opencapture.opencine.nikon.InfrastructureMissReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Connect by IP (#445): venue Wi-Fi with client isolation or mDNS filtering hides the camera from
 * every search, so the discover step offers the address on the camera's network screen from the
 * first pass (iOS `showsManualCameraHostEntry`).
 */
class CameraAddressEntryTest {
    @Test
    fun theSetsWifiPathOffersTheAddressFromTheStartOfTheSearch() {
        assertTrue(offersCameraAddressEntry(PairingPath.WIFI_NETWORK, miss = null), "before any pass has missed")
        assertTrue(offersCameraAddressEntry(PairingPath.WIFI_NETWORK, InfrastructureMissReason.CameraNotFound))
        assertTrue(offersCameraAddressEntry(PairingPath.WIFI_NETWORK, InfrastructureMissReason.HostsVisibleNoPtp))
    }

    @Test
    fun theCameraAccessPointAndADeniedLocalNetworkHideIt() {
        assertFalse(offersCameraAddressEntry(PairingPath.WIFI_NETWORK, InfrastructureMissReason.OnCameraAccessPoint))
        assertFalse(offersCameraAddressEntry(PairingPath.WIFI_NETWORK, InfrastructureMissReason.LocalNetworkDenied))
        for (path in PairingPath.entries.filter { it != PairingPath.WIFI_NETWORK }) {
            assertFalse(offersCameraAddressEntry(path, miss = null), "$path has its own fixed address or no network")
        }
    }

    @Test
    fun onlyAnIpv4AddressFromTheCameraScreenIsDialled() {
        assertEquals("192.168.1.246", cameraAddressOrNull(" 192.168.1.246 "))
        assertEquals("10.0.0.7", cameraAddressOrNull("10.0.0.07"))
        for (typed in listOf("", "192.168.1", "192.168.1.256", "192.168.1.1.1", "camera.local", "192.168.1.-1", "1234.1.1.1")) {
            assertNull(cameraAddressOrNull(typed), typed)
        }
    }
}
