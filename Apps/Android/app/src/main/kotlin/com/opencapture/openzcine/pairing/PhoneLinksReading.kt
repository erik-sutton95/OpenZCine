package com.opencapture.openzcine.pairing

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.opencapture.opencine.appkit.CableSight
import com.opencapture.opencine.appkit.PhoneLinks
import com.opencapture.openzcine.transport.UsbPtpCamera

/**
 * What this phone sees of its links to cameras, read without a prompt (OpenCine #477): the one
 * line on the cameras page and the cable the setup guide opens on.
 *
 * Android lists an attached USB device without asking (access is asked when the app opens it), so
 * a camera on the cable is known before any prompt. The Wi-Fi name needs the location permission
 * the app asks for only when naming a router setup; without it the line says "On Wi-Fi". Android
 * has no Local Network permission, so that part never shows here.
 */
internal object PhoneLinksReading {
    /** The links from what the platform showed. Pure, so the wording is testable off-device. */
    fun links(
        usbCameras: List<UsbPtpCamera>,
        wifiJoined: Boolean,
        wifiName: String?,
        hotspotSubnets: Collection<String>,
        cellular: Boolean,
    ): PhoneLinks =
        PhoneLinks(
            usbCameras = usbCameras.count { !it.isDebugFixture },
            wiFi = if (wifiJoined) PhoneLinks.WiFi.Joined(wifiName) else PhoneLinks.WiFi.Off,
            hotspotOn = hotspotSubnets.isNotEmpty(),
            cellular = cellular,
        )

    /** The cable as a setup guide reads it; [hostSupported] is false where the phone has no USB host. */
    fun cable(hostSupported: Boolean, usbCameras: List<UsbPtpCamera>): CableSight =
        when {
            !hostSupported -> CableSight.UNKNOWN
            usbCameras.any { !it.isDebugFixture } -> CableSight.CAMERA
            else -> CableSight.NOTHING
        }

    /**
     * Reads the platform's links. Call off the main thread: the first network name read waits
     * briefly for the platform's answer ([ConnectedNetworkName]).
     */
    fun read(context: Context, usbCameras: List<UsbPtpCamera>, hotspotSubnets: Collection<String>): PhoneLinks {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        // Every network, not only the default one: a camera network bound for the app is Wi-Fi
        // even while mobile data carries the default route.
        @Suppress("DEPRECATION")
        val capabilities = connectivity?.allNetworks.orEmpty().mapNotNull { connectivity?.getNetworkCapabilities(it) }
        val wifi = capabilities.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
        val cellular = capabilities.any { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) }
        val name = if (wifi) ConnectedNetworkName.currentName(context) else null
        return links(usbCameras, wifi, name, hotspotSubnets, cellular)
    }
}
