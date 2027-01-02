package com.opencapture.openzcine.pairing

import com.opencapture.opencine.core.ConnectionFailure
import com.opencapture.opencine.core.DiscoveryMode
import com.opencapture.opencine.core.RecoveryAction
import com.opencapture.opencine.core.RouteKind
import com.opencapture.opencine.nikon.CameraConnectionPhase
import com.opencapture.opencine.nikon.CameraConnectionProgress
import com.opencapture.opencine.nikon.CameraIdentity
import com.opencapture.opencine.nikon.CameraSession
import com.opencapture.opencine.nikon.FakeCameraSession
import com.opencapture.opencine.nikon.HostProbeVerdict
import com.opencapture.opencine.nikon.NikonDialPurpose
import com.opencapture.opencine.nikon.NikonDialer
import com.opencapture.opencine.nikon.NikonLocalInterface
import com.opencapture.opencine.nikon.NikonPresence
import com.opencapture.opencine.nikon.NikonConnectException
import com.opencapture.opencine.nikon.NikonConnectRequest
import com.opencapture.opencine.nikon.NikonConnectionPhase
import com.opencapture.opencine.nikon.NikonSighting
import com.opencapture.openzcine.transport.CameraListDiscovery
import com.opencapture.openzcine.R
import com.opencapture.openzcine.transport.DiscoveredCamera
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.emptyFlow
import com.opencapture.opencine.nikon.CameraConnectionFailure
import com.opencapture.opencine.nikon.UsbPtpOpenResult
import com.opencapture.openzcine.transport.UsbPtpCamera
import com.opencapture.openzcine.transport.UsbPtpCameraAccess
import com.opencapture.openzcine.transport.UsbPtpCameraSource
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.opencapture.opencine.nikon.SavedCameraRecord
import com.opencapture.opencine.nikon.SavedCameraTransport

/** The app's `NikonConnectPort`: held setups ask first, failures are typed, sightings name setups. */
class AppNikonConnectPortTest {
    private val studio = SavedCameraRecord("192.168.1.30", "ZR_3001234", SavedCameraTransport.INFRASTRUCTURE, 1_000, null)
    private val ap =
        SavedCameraRecord("192.168.1.1", "ZR_3001234", SavedCameraTransport.CAMERA_ACCESS_POINT, 2_000, "NIKON_ZR_3001234")

    private val connectCopy = PortCopy { id, args -> "$id ${args.joinToString()}".trim() }

    private fun environment(
        usbCameraSource: UsbPtpCameraSource? = null,
        afterJoin: List<DiscoveredCamera> = emptyList(),
        createSession: (String) -> CameraSession = { FakeCameraSession(CameraIdentity("ZR_3001234", "ZR", "3001234")) },
    ) =
        PairingEnvironment(
            joinCameraAp = { _, _ -> true },
            releaseCameraAp = {},
            hotspotCameras = kotlinx.coroutines.flow.flowOf(listOf(DiscoveredCamera(studio.cameraName, studio.host, 15740))),
            cameraApCameras = { kotlinx.coroutines.flow.flowOf(afterJoin) },
            createSession = createSession,
            usbCameraSource = usbCameraSource,
            createUsbSession = { error("no USB here") },
            credentials =
                object : PairingCredentials {
                    override var lastSsid: String? = null

                    override fun passphrase(ssid: String): String? = "key"

                    override fun save(ssid: String, passphrase: String) = Unit
                },
        )

    @Test
    fun addingAnAccessPointUsesOnlyTheMatchingCameraOnTheJoinedNetwork() = runTest {
        val fresh = listOf(
            DiscoveredCamera("ZR_9999999", "192.168.4.2", 15740),
            DiscoveredCamera(studio.cameraName, "192.168.4.1", 15740),
        )
        val dials = mutableListOf<String>()
        val env = environment(afterJoin = fresh) { host ->
            dials += host
            FakeCameraSession(CameraIdentity(studio.cameraName, "ZR", "3001234"))
        }
        val connector = SavedCameraConnector(env, { true }, { false }, backgroundScope, connectCopy)
        connector.discoveredCameras.value = listOf(DiscoveredCamera(studio.cameraName, studio.host, 15740))
        var saved: SavedCameraRecord? = null
        val port = AppNikonConnectPort(
            connectCopy, connector, { listOf(studio) }, { null }, onPaired = { saved = it.savedCamera },
            onForget = {}, onExplicitUsbReconnect = {}, scope = backgroundScope, offersDiagnostics = false,
        )
        port.pendingAccessPoint = "NIKON_ZR_3001234" to "key"
        port.connect(NikonConnectRequest.AddSetup(studio.host, RouteKind.INFRASTRUCTURE_NETWORK, RouteKind.CAMERA_ACCESS_POINT))
        assertEquals(listOf("192.168.4.1"), dials)
        assertEquals("192.168.4.1", saved?.host)
        assertTrue(saved?.profileID != studio.profileID)
    }

    @Test
    fun aSavedIpAndRouterSightingsCannotSubstituteForApDiscovery() = runTest {
        val dials = mutableListOf<String>()
        val env = environment { host ->
            dials += host
            FakeCameraSession(CameraIdentity(studio.cameraName, "ZR", "3001234"))
        }
        val connector = SavedCameraConnector(env, { true }, { false }, backgroundScope, connectCopy)
        connector.discoveredCameras.value = listOf(DiscoveredCamera(studio.cameraName, studio.host, 15740))
        assertFailsWith<SavedCameraConnectException> { connector.connect(ap) }
        assertTrue(dials.isEmpty())
    }

    @Test
    fun aDifferentHandshakeIdentityCannotReplaceTheSavedAccessPoint() = runTest {
        val env = environment(afterJoin = listOf(DiscoveredCamera(ap.cameraName, ap.host, 15740))) {
            FakeCameraSession(CameraIdentity("ZR_9999999", "ZR", "9999999"))
        }
        val connector = SavedCameraConnector(env, { true }, { false }, backgroundScope, connectCopy)
        assertFailsWith<SavedCameraConnectException> { connector.connect(ap) }
    }

    @Test
    fun aHeldSavedSetupAsksBeforeTakingOver() = runTest {
        val connector = SavedCameraConnector(environment(), { true }, { false }, backgroundScope, connectCopy)
        connector.discoveredCameras.value = listOf(DiscoveredCamera("ZR_3001234", "192.168.1.30", 15740, "Phone B"))
        var paired: PairedCamera? = null
        val port =
            AppNikonConnectPort(
                { id, args -> "$id ${args.joinToString()}".trim() }, connector, { listOf(studio) }, { null },
                onPaired = { paired = it }, onForget = {}, onExplicitUsbReconnect = {}, scope = backgroundScope,
                offersDiagnostics = false,
            )
        val request = NikonConnectRequest.Saved("192.168.1.30", RouteKind.INFRASTRUCTURE_NETWORK)

        val failure = assertFailsWith<NikonConnectException> { port.connect(request) }.failure
        assertEquals(ConnectionFailure.Reason.HeldElsewhere, failure.reason)
        assertEquals(listOf(RecoveryAction.Retry), failure.actions)
        assertNull(paired, "nothing dials a held camera before the operator agrees")

        val connection = port.connect(request, takingOverConfirmed = true)
        assertEquals("192.168.1.30", connection.host)
        assertEquals(RouteKind.INFRASTRUCTURE_NETWORK, connection.kind)
        assertEquals("ZR_3001234", paired?.savedCamera?.cameraName)
    }

    /** A saved profile the body refused and re-paired: the session waits on the body's Confirm. */
    private class AwaitingBodyConfirm(code: String) :
        CameraSession by FakeCameraSession(CameraIdentity("ZR_3001234", "ZR", "3001234")) {
        private val progress = MutableStateFlow(CameraConnectionProgress())
        private val confirm = CameraConnectionProgress(CameraConnectionPhase.CONFIRM_ON_CAMERA, code)
        override val connectionProgress: StateFlow<CameraConnectionProgress> = progress

        override suspend fun connect() {
            progress.value = confirm
            awaitCancellation()
        }
    }

    /**
     * Issue #444: the app accepts the pairing request itself, so the body's Confirm is the real
     * gate, and the confirm step names the code the camera shows so the operator can match it.
     */
    @Test
    fun theConfirmStepNamesTheCodeTheCameraShows() = runTest {
        for ((code, expected) in listOf(
            "4821" to "${R.string.conn_confirm_code_detail} ZR_3001234, 4821",
            "" to "${R.string.conn_confirm_detail} ZR_3001234",
        )) {
            val connector =
                SavedCameraConnector(environment { AwaitingBodyConfirm(code) }, { true }, { false }, backgroundScope, connectCopy)
            connector.aliveHosts.value = setOf("192.168.1.30")
            val port =
                AppNikonConnectPort(
                    connectCopy, connector, { listOf(studio) }, { null }, onPaired = {}, onForget = {},
                    onExplicitUsbReconnect = {}, scope = backgroundScope, offersDiagnostics = false,
                )
            val attempt =
                backgroundScope.launch {
                    runCatching { port.connect(NikonConnectRequest.Saved("192.168.1.30", RouteKind.INFRASTRUCTURE_NETWORK)) }
                }
            runCurrent()

            assertEquals(NikonConnectionPhase.CONFIRM_ON_CAMERA to expected, port.phase.value)
            attempt.cancel()
        }
    }

    @Test
    fun wifiOffAsksForSettings() = runTest {
        val connector = SavedCameraConnector(environment(), { false }, { false }, backgroundScope, connectCopy)
        val port =
            AppNikonConnectPort(
                { id, _ -> "$id" }, connector, { listOf(ap) }, { null }, onPaired = {}, onForget = {},
                onExplicitUsbReconnect = {}, scope = backgroundScope, offersDiagnostics = true,
            )
        val failure =
            assertFailsWith<NikonConnectException> {
                port.connect(NikonConnectRequest.Saved("192.168.1.1", RouteKind.CAMERA_ACCESS_POINT))
            }.failure
        assertEquals(ConnectionFailure.Reason.RadioOff(ConnectionFailure.Radio.WIFI), failure.reason)
        assertEquals(listOf(RecoveryAction.OpenSettings, RecoveryAction.Retry), failure.actions)
    }

    private val cable = SavedCameraRecord("usb:camera-a", "ZR_3001234", SavedCameraTransport.USB_C, 3_000, null)

    /** USB cameras the test attaches; remembers which ones were asked for access. */
    private class AttachedUsbCameras : UsbPtpCameraSource {
        val asked = mutableListOf<UsbPtpCamera>()
        override val cameras = MutableStateFlow(emptyList<UsbPtpCamera>())

        override fun refresh() = Unit

        override fun requestPermission(camera: UsbPtpCamera) {
            asked += camera
        }

        override fun open(camera: UsbPtpCamera): UsbPtpOpenResult = UsbPtpOpenResult.Rejected("Rejected", "usb.open.claim")

        override fun close() = Unit
    }

    private fun TestScope.cablePort(connector: SavedCameraConnector) =
        AppNikonConnectPort(
            connectCopy, connector, { listOf(cable) }, { null }, onPaired = {}, onForget = {},
            onExplicitUsbReconnect = {}, scope = backgroundScope, offersDiagnostics = false,
        )

    @Test
    fun noCameraOnTheCableSaysThePhoneCantSeeIt() = runTest {
        val usb = AttachedUsbCameras()
        val connector = SavedCameraConnector(environment(usb), { true }, { false }, backgroundScope, connectCopy)
        val failure =
            assertFailsWith<NikonConnectException> {
                cablePort(connector).connect(NikonConnectRequest.Saved("usb:camera-a", RouteKind.USB))
            }.failure
        assertEquals(ConnectionFailure.Reason.NotFound, failure.reason)
        assertEquals("The phone doesn't see the camera on USB", failure.title)
    }

    @Test
    fun usbAccessOffAsksAgainAndOffersRetry() = runTest {
        val usb = AttachedUsbCameras()
        val waiting = UsbPtpCamera("token-a", "Nikon ZR", UsbPtpCameraAccess.NEEDS_PERMISSION, null)
        val connector = SavedCameraConnector(environment(usb), { true }, { false }, backgroundScope, connectCopy)
        connector.usbCameras.value = listOf(waiting)
        val failure =
            assertFailsWith<NikonConnectException> {
                cablePort(connector).connect(NikonConnectRequest.Saved("usb:camera-a", RouteKind.USB))
            }.failure
        assertEquals(ConnectionFailure.Reason.Permission(ConnectionFailure.Permission.USB), failure.reason)
        assertEquals("USB camera access is off", failure.title)
        assertEquals(listOf(RecoveryAction.Retry), failure.actions, "Android's USB prompt is not in Settings; Retry asks again")
        assertEquals(listOf(waiting), usb.asked)
    }

    @Test
    fun aCableThatWontOpenAddsThePowerDeliveryTip() = runTest {
        val usb = AttachedUsbCameras()
        val connector = SavedCameraConnector(environment(usb), { true }, { false }, backgroundScope, connectCopy)
        connector.usbCameras.value = listOf(UsbPtpCamera("token-a", "Nikon ZR", UsbPtpCameraAccess.READY, "usb:camera-a"))
        val failure =
            assertFailsWith<NikonConnectException> {
                cablePort(connector).connect(NikonConnectRequest.Saved("usb:camera-a", RouteKind.USB))
            }.failure
        assertEquals("Couldn't open the camera over USB", failure.title)
        assertTrue(failure.message.endsWith("${R.string.conn_usb_power_delivery_tip}"), failure.message)
    }

    @Test
    fun aTypedSessionFailureNamesItsCause() {
        assertEquals(ConnectionFailure.Reason.NotApproved, CameraConnectionFailure.REJECTED_INITIATOR.reason())
        assertEquals(ConnectionFailure.Reason.TimedOut, CameraConnectionFailure.TIMEOUT.reason())
        assertEquals(ConnectionFailure.Reason.LinkLost, CameraConnectionFailure.CONNECTION_CLOSED.reason())
        assertEquals(ConnectionFailure.Reason.NotFound, CameraConnectionFailure.UNREACHABLE.reason())
        assertEquals(ConnectionFailure.Reason.HeldElsewhere, CameraConnectionFailure.BUSY.reason())
        assertEquals(ConnectionFailure.Reason.Other, null.reason())
    }

    @Test
    fun sightingsNameSavedSetupsAndPhasesCarryTheAppCopy() = runTest {
        val connector = SavedCameraConnector(environment(), { true }, { false }, backgroundScope, connectCopy)
        val port =
            AppNikonConnectPort(
                { id, _ -> "$id" }, connector, { listOf(studio, ap) }, { null }, onPaired = {}, onForget = {},
                onExplicitUsbReconnect = {}, scope = backgroundScope, offersDiagnostics = false,
            )
        connector.aliveHosts.value = setOf("192.168.1.30")
        connector.discoveredCameras.value =
            listOf(
                DiscoveredCamera("Z_8_7000001", "192.168.1.40", 15740),
                DiscoveredCamera("Camera", "192.168.1.41", 15740, "Phone B"),
            )
        assertEquals(
            listOf(
                NikonSighting("192.168.1.30", "ZR_3001234", NikonSighting.Source.LIVENESS),
                NikonSighting("192.168.1.40", "Z_8_7000001", NikonSighting.Source.NETWORK),
                NikonSighting("192.168.1.41", "Camera", NikonSighting.Source.HELD_BY_ANOTHER_DEVICE, "Phone B"),
            ),
            port.currentSightings(),
            "the access point lights only from its own network",
        )
        runCurrent()
        assertNull(port.phase.value)
    }

    /** The passive rule (SHELL-02 D8) on the path the cameras page actually runs: port, connector, list discovery. */
    @Test
    fun theCamerasPageNeverDialsACameraControlPort() = runTest {
        val dials = mutableListOf<NikonDialPurpose>()
        val dialer =
            object : NikonDialer {
                override suspend fun presence(host: String): NikonPresence? = null.also { dials += NikonDialPurpose.PRESENCE }

                override suspend fun isAlive(host: String): Boolean = (host == "192.168.1.30").also { dials += NikonDialPurpose.PRESENCE }

                override suspend fun scanControlPort(host: String, timeoutMillis: Int): HostProbeVerdict =
                    HostProbeVerdict.OPEN.also { dials += NikonDialPurpose.CAMERA_CONTROL }
            }
        val connector =
            SavedCameraConnector(
                environment(), { true }, { false }, backgroundScope, connectCopy,
                CameraListDiscovery(dialer, { listOf(NikonLocalInterface("wlan0", "192.168.1.42")) }),
            )
        val port =
            AppNikonConnectPort(
                { id, _ -> "$id" }, connector, { listOf(studio, ap) }, { null }, onPaired = {}, onForget = {},
                onExplicitUsbReconnect = {}, scope = backgroundScope, offersDiagnostics = false,
            )
        port.pageVisible = true
        port.startDiscovery(DiscoveryMode.PASSIVE)
        advanceTimeBy(25_000)
        runCurrent()

        assertTrue(dials.isNotEmpty(), "the page did look")
        assertTrue(NikonDialPurpose.CAMERA_CONTROL !in dials, "the cameras page never reaches a camera's control port")
        assertEquals(setOf("192.168.1.30"), connector.aliveHosts.value)
    }

    /** physical-C C9: the shared take-over prompt asks this before a saved setup dials. */
    @Test
    fun currentHolderIsAFreshPresenceSweepThatNeverReachesTheCamera() = runTest {
        val dials = mutableListOf<NikonDialPurpose>()
        val dialer =
            object : NikonDialer {
                override suspend fun presence(host: String): NikonPresence? =
                    (if (host == "192.168.1.7") NikonPresence("Phone B", "192.168.1.30") else null)
                        .also { dials += NikonDialPurpose.PRESENCE }

                override suspend fun isAlive(host: String): Boolean = false.also { dials += NikonDialPurpose.PRESENCE }

                override suspend fun scanControlPort(host: String, timeoutMillis: Int): HostProbeVerdict =
                    HostProbeVerdict.OPEN.also { dials += NikonDialPurpose.CAMERA_CONTROL }
            }
        val connector =
            SavedCameraConnector(
                environment(), { true }, { false }, backgroundScope, connectCopy,
                CameraListDiscovery(dialer, { listOf(NikonLocalInterface("wlan0", "192.168.1.42")) }),
            )
        val port =
            AppNikonConnectPort(
                { id, _ -> "$id" }, connector, { listOf(studio, ap) }, { null }, onPaired = {}, onForget = {},
                onExplicitUsbReconnect = {}, scope = backgroundScope, offersDiagnostics = false,
            )
        assertEquals("Phone B", port.currentHolder("192.168.1.30"))
        assertEquals(null, port.currentHolder("192.168.1.31"))
        assertTrue(NikonDialPurpose.CAMERA_CONTROL !in dials)
    }

    @Test
    fun aRemovedAccessPointSetupTakesItsKey() {
        val second = ap.copy(host = "ap:NIKON_Z8_5009999", wifiSsid = "NIKON_Z8_5009999", cameraName = "Z_8_5009999")
        assertEquals(listOf("NIKON_ZR_3001234"), removedAccessPointSsids(listOf(studio, ap, second), listOf(studio, second)))
        assertTrue(removedAccessPointSsids(listOf(ap), listOf(ap.copy(customName = "A"))).isEmpty())
    }
}
