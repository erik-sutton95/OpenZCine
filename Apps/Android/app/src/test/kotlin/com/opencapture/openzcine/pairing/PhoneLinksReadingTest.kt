package com.opencapture.openzcine.pairing

import com.opencapture.opencine.appkit.CableSight
import com.opencapture.opencine.appkit.PhoneLinks
import com.opencapture.opencine.core.RouteKind
import com.opencapture.openzcine.transport.UsbPtpCamera
import com.opencapture.openzcine.transport.UsbPtpCameraAccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * SIMULATED links (OpenCine #477): what the phone sees on the cameras page, and the guide opening
 * on USB-C when a camera is on the cable. Nothing here reads a radio or a cable.
 */
class PhoneLinksReadingTest {
    private val waiting = UsbPtpCamera("token-a", "Nikon ZR", UsbPtpCameraAccess.NEEDS_PERMISSION, null)
    private val fixture = UsbPtpCamera("debug", "Fixture", UsbPtpCameraAccess.READY, "usb:debug", isDebugFixture = true)

    @Test fun aCameraOnTheCableCountsBeforeItsAccessIsAsked() {
        val links = PhoneLinksReading.links(listOf(waiting, fixture), wifiJoined = true, wifiName = "Set-5G", hotspotSubnets = emptySet(), cellular = true)
        assertEquals(PhoneLinks(usbCameras = 1, wiFi = PhoneLinks.WiFi.Joined("Set-5G"), cellular = true), links)
        assertEquals("USB camera attached · Wi-Fi “Set-5G”", links.status.text)
    }

    @Test fun anUnreadableNameIsStillWiFi() {
        val links = PhoneLinksReading.links(emptyList(), wifiJoined = true, wifiName = null, hotspotSubnets = emptySet(), cellular = false)
        assertEquals("On Wi-Fi", links.status.text)
    }

    @Test fun theHotspotShowsByItsSubnet() {
        val links = PhoneLinksReading.links(emptyList(), wifiJoined = false, wifiName = null, hotspotSubnets = setOf("192.168.43"), cellular = true)
        assertEquals("Hotspot on", links.status.text)
    }

    @Test fun mobileDataAloneNeedsAttention() {
        val status = PhoneLinksReading.links(emptyList(), wifiJoined = false, wifiName = null, hotspotSubnets = emptySet(), cellular = true).status
        assertEquals("Cellular only", status.text)
        assertEquals(true, status.attention)
    }

    @Test fun theCableIsReadWithoutAPrompt() {
        assertEquals(CableSight.CAMERA, PhoneLinksReading.cable(hostSupported = true, listOf(waiting)))
        assertEquals(CableSight.NOTHING, PhoneLinksReading.cable(hostSupported = true, listOf(fixture)))
        assertEquals(CableSight.NOTHING, PhoneLinksReading.cable(hostSupported = true, emptyList()))
        assertEquals(CableSight.UNKNOWN, PhoneLinksReading.cable(hostSupported = false, emptyList()))
    }

    @Test fun aCameraOnTheCableOpensTheGuideOnUsbC() {
        assertEquals(PairingPath.USB_C, PairingPath.preselected(CableSight.CAMERA))
        assertNull(PairingPath.preselected(CableSight.NOTHING))
        assertNull(PairingPath.preselected(CableSight.UNKNOWN))
    }

    @Test fun theGuideBadgesItsPathsFromTheCable() {
        assertEquals("Best", PairingPath.USB_C.badge(CableSight.CAMERA))
        assertEquals("Suggested", PairingPath.PHONE_HOTSPOT.badge(CableSight.NOTHING))
        assertNull(PairingPath.PHONE_HOTSPOT.badge(CableSight.CAMERA))
        assertNull(PairingPath.CAMERA_ACCESS_POINT.badge(CableSight.NOTHING))
        assertEquals(
            listOf(RouteKind.CAMERA_ACCESS_POINT, RouteKind.PHONE_HOTSPOT, RouteKind.INFRASTRUCTURE_NETWORK, RouteKind.USB, RouteKind.CAPTURE_DEVICE),
            PairingPath.entries.map { it.routeKind },
        )
    }
}
