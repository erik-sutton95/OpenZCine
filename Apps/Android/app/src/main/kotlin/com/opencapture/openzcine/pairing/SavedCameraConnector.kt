package com.opencapture.openzcine.pairing

import com.opencapture.opencine.core.ConnectionFailure
import com.opencapture.opencine.nikon.CameraConnectionFailure
import com.opencapture.opencine.nikon.NikonBodyWake
import com.opencapture.openzcine.R
import com.opencapture.opencine.nikon.CameraConnectionPhase
import com.opencapture.opencine.nikon.CameraConnectionProgress
import com.opencapture.opencine.nikon.CameraSession
import com.opencapture.opencine.nikon.CameraSessionState
import com.opencapture.opencine.nikon.UsbPtpOpenResult
import com.opencapture.openzcine.transport.CameraListDiscovery
import com.opencapture.openzcine.transport.DiscoveredCamera
import com.opencapture.openzcine.transport.UsbPtpCamera
import com.opencapture.openzcine.transport.UsbPtpCameraAccess
import com.opencapture.openzcine.transport.UsbPtpCameraSource
import com.opencapture.openzcine.transport.localIPv4Interfaces
import com.opencapture.openzcine.transport.openOffMain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.opencapture.opencine.nikon.SavedCameraRecord
import com.opencapture.opencine.nikon.SavedCameraRecords
import com.opencapture.opencine.nikon.SavedCameraTransport

/** Where a saved-setup reconnect is (the phases the connect card shows). */
internal sealed interface SavedCameraPhase {
    data object Idle : SavedCameraPhase

    /** An armed "+ Add setup" watch waiting for the camera on [transport]. */
    data class WatchingForSetup(val title: String, val transport: SavedCameraTransport) : SavedCameraPhase

    data class Joining(val title: String) : SavedCameraPhase

    /** A router or hotspot setup discovery does not see: asking the network first ([NikonBodyWake]). */
    data class Waking(val title: String) : SavedCameraPhase

    data class Connecting(val title: String) : SavedCameraPhase

    data class Pairing(val title: String) : SavedCameraPhase

    data class ConfirmOnCamera(val title: String, val pin: String?) : SavedCameraPhase

    data class Reconnecting(val title: String) : SavedCameraPhase
}

/**
 * A reconnect that ended without a camera, with the operator copy the card shows and its cause,
 * which heads the card (`NikonIntegration.headline`, OpenCine #477).
 */
internal class SavedCameraConnectException(
    message: String,
    val wifiOff: Boolean = false,
    val reason: ConnectionFailure.Reason =
        if (wifiOff) ConnectionFailure.Reason.RadioOff(ConnectionFailure.Radio.WIFI) else ConnectionFailure.Reason.Other,
) : Exception(message)

/** The cause a typed session failure names on the card (OpenCine #477). */
internal fun CameraConnectionFailure?.reason(): ConnectionFailure.Reason =
    when (this) {
        CameraConnectionFailure.REJECTED_INITIATOR,
        CameraConnectionFailure.PAIRING_CHALLENGE_UNAVAILABLE,
        CameraConnectionFailure.SAVED_PROFILE_REQUIRED,
        -> ConnectionFailure.Reason.NotApproved
        CameraConnectionFailure.TIMEOUT -> ConnectionFailure.Reason.TimedOut
        CameraConnectionFailure.CONNECTION_CLOSED -> ConnectionFailure.Reason.LinkLost
        CameraConnectionFailure.CAMERA_SILENT,
        CameraConnectionFailure.UNREACHABLE,
        CameraConnectionFailure.NON_NUMERIC_HOST,
        -> ConnectionFailure.Reason.NotFound
        CameraConnectionFailure.BUSY -> ConnectionFailure.Reason.HeldElsewhere
        CameraConnectionFailure.OTHER, CameraConnectionFailure.CAMERA_RECORDING, null -> ConnectionFailure.Reason.Other
    }

/**
 * Applies a deliberate monitor action to USB auto-reconnect suppression. A
 * disconnect holds an already-attached profile at saved-camera home; an
 * explicit reconnect clears only that profile's hold.
 */
internal fun usbAutoReconnectSuppressionAfterUserAction(
    suppressedHosts: Set<String>,
    record: SavedCameraRecord?,
    reconnect: Boolean,
): Set<String> =
    when {
        record?.transport != SavedCameraTransport.USB_C -> suppressedHosts
        reconnect -> suppressedHosts - record.host
        else -> suppressedHosts + record.host
    }

/** Suppressions only survive while the physical USB attachment is still present. */
internal fun attachedUsbAutoReconnectSuppressions(
    suppressedHosts: Set<String>,
    attachedHosts: Set<String>,
): Set<String> = suppressedHosts.intersect(attachedHosts)

/** Whether an attached saved USB profile may receive its one auto-reconnect attempt. */
internal fun mayAutoReconnectUsb(
    record: SavedCameraRecord,
    attachedHosts: Set<String>,
    attemptedHosts: Set<String>,
    suppressedHosts: Set<String>,
): Boolean =
    record.transport == SavedCameraTransport.USB_C &&
        record.host in attachedHosts &&
        record.host !in attemptedHosts &&
        record.host !in suppressedHosts

/**
 * The saved USB-C setup Auto USB Connect opens now, or null. Nothing unless the operator turned the
 * setting on ([com.opencapture.openzcine.settings.OperatorSettings.autoUsbConnectEnabled]);
 * [attachedCameraCount] counts every attached body, ready or still asking for permission, so a
 * second camera leaves the choice to the operator; a body with no saved USB-C setup is only listed.
 * [readyHosts] are the attached bodies the app may open, keyed like [SavedCameraRecord.host].
 */
internal fun usbAutoConnectCandidate(
    enabled: Boolean,
    saved: List<SavedCameraRecord>,
    attachedCameraCount: Int,
    readyHosts: Set<String>,
    attemptedHosts: Set<String>,
    suppressedHosts: Set<String>,
): SavedCameraRecord? {
    if (!enabled || attachedCameraCount != 1) return null
    return saved.firstOrNull { mayAutoReconnectUsb(it, readyHosts, attemptedHosts, suppressedHosts) }
}

/**
 * The saved-setup reconnect owner (moved out of the old saved-cameras screen so the shared
 * connection flow can drive it through `NikonConnectPort`): camera-AP records rejoin only their
 * stored SSID, hotspot and router records only use discovery and last-known PTP-IP hosts and never
 * ask Android to switch networks, USB-C records open the attached device. Discovery here is
 * passive (NSD, the USB attachment list, liveness dials); the cameras list never speaks PTP.
 */
internal class SavedCameraConnector(
    private val environment: PairingEnvironment,
    /** Whether the phone's Wi-Fi radio is on ([isWifiRadioEnabled]). */
    private val wifiEnabled: () -> Boolean,
    /** Whether the phone is on a camera's own access point ([isOnCameraAccessPointNetwork]). */
    private val onCameraAccessPoint: () -> Boolean,
    private val scope: CoroutineScope,
    /** The failure copy, from the app's string resources. */
    private val copy: PortCopy,
    private val listDiscovery: CameraListDiscovery = CameraListDiscovery(),
) {
    private val _phase = MutableStateFlow<SavedCameraPhase>(SavedCameraPhase.Idle)
    val phase: StateFlow<SavedCameraPhase> = _phase.asStateFlow()
    val discoveredCameras = MutableStateFlow(emptyList<DiscoveredCamera>())
    val usbCameras = MutableStateFlow(emptyList<UsbPtpCamera>())
    val aliveHosts = MutableStateFlow(emptySet<String>())

    /**
     * This phone's own hotspot subnet(s). Every per-kind rule leans on it: a hotspot discovery
     * lights the Hotspot setup, never the Wi-Fi one. Polled: turning a hotspot on is a
     * several-second human action, and enumerating interfaces is a syscall.
     */
    val hotspotSubnetBases = MutableStateFlow(emptySet<String>())
    private var discovery: Job? = null

    /** Listening runs while the cameras list shows; liveness dials only the given saved hosts. */
    fun startDiscovery(savedWirelessHosts: () -> Set<String>) {
        if (discovery != null) return
        discovery =
            scope.launch {
                launch { environment.hotspotCameras.collect { discoveredCameras.value = it } }
                environment.usbCameraSource?.let { source -> launch { source.cameras.collect { usbCameras.value = it } } }
                launch {
                    while (true) {
                        hotspotSubnetBases.value =
                            withContext(Dispatchers.IO) { SavedCameraRecords.phoneHotspotSubnetBases(localIPv4Interfaces()) }
                        delay(5_000)
                    }
                }
                while (true) {
                    refreshLiveness(savedWirelessHosts())
                    delay(10_000)
                }
            }
    }

    /** The device holding [host] now (a fresh presence sweep; the list's rows can be 30 s old). */
    suspend fun currentHolder(host: String): String? = listDiscovery.currentHolder(host)

    fun stopDiscovery() {
        discovery?.cancel()
        discovery = null
    }

    /** The saved wireless hosts' liveness, from the presence-port dial (never PTP). */
    suspend fun refreshLiveness(hosts: Set<String>) {
        aliveHosts.value = if (hosts.isEmpty()) emptySet() else listDiscovery.alive(hosts)
    }

    /** The live discovery this saved setup would be dialling, when there is one. */
    fun discoveryFor(record: SavedCameraRecord): DiscoveredCamera? = discoveredCameras.value.discoveryFor(record)

    /**
     * Whether this setup is reachable now (the setup chip's light): an access point only from its
     * own network, a cable when attached, a wireless setup when liveness or a discovery on the
     * matching network shape says so.
     */
    fun isDiscovered(record: SavedCameraRecord): Boolean =
        when {
            record.transport == SavedCameraTransport.CAMERA_ACCESS_POINT && !onCameraAccessPoint() ->
                false
            record.transport == SavedCameraTransport.USB_C ->
                usbCameras.value.any { it.access == UsbPtpCameraAccess.READY && it.hostKey == record.host }
            record.host in aliveHosts.value -> true
            else ->
                discoveredCameras.value.any { camera ->
                    if (camera.host == record.host) return@any true
                    if (!SavedCameraRecords.cameraNamesMatch(camera.name, record.cameraName)) return@any false
                    val viaHotspot = SavedCameraRecords.isPhoneHotspotHost(camera.host, hotspotSubnetBases.value)
                    when (record.transport) {
                        SavedCameraTransport.PHONE_HOTSPOT -> viaHotspot
                        SavedCameraTransport.INFRASTRUCTURE -> !viaHotspot
                        SavedCameraTransport.CAMERA_ACCESS_POINT -> false
                        SavedCameraTransport.USB_C -> true
                    }
                }
        }

    /** The address this setup may dial right now, or null when nothing is dialable yet (#327). */
    private fun resolvedHost(record: SavedCameraRecord): String? = discoveredCameras.value.dialableHostFor(record)

    /**
     * Connects [record] (camera AP: joins [cameraApSsid] with [cameraApKey], else the stored SSID
     * and key). Returns the live session; throws [SavedCameraConnectException] with the card's copy,
     * and rethrows cancellation after releasing everything it opened.
     */
    suspend fun connect(record: SavedCameraRecord, cameraApSsid: String? = null, cameraApKey: String? = null): PairedCamera {
        _phase.value = SavedCameraPhase.Connecting(record.displayTitle)
        var session: CameraSession? = null
        var handoffSucceeded = false
        // May still be the non-dialable pending key here: a camera-AP setup resolves it by
        // discovery on the live link AFTER the join below (#327).
        var host = if (record.transport == SavedCameraTransport.CAMERA_ACCESS_POINT) record.host
            else resolvedHost(record) ?: record.host
        var expectedName = record.cameraName
        try {
            if (record.transport == SavedCameraTransport.USB_C) {
                val source =
                    environment.usbCameraSource
                        ?: throw SavedCameraConnectException(
                            copy.text(R.string.pairing_error_usb_unsupported), reason = ConnectionFailure.Reason.Unsupported,
                        )
                val camera =
                    usbCameras.value.firstOrNull { it.access == UsbPtpCameraAccess.READY && it.hostKey == record.host }
                        ?: throw usbNotReady(source)
                when (val opened = source.openOffMain(camera)) {
                    is UsbPtpOpenResult.Opened -> {
                        host = opened.hostKey
                        session =
                            try {
                                environment.createUsbSession(opened)
                            } catch (error: Exception) {
                                // The source already claimed its physical interface: release it
                                // when the session wrapper cannot take ownership.
                                opened.transport.close()
                                throw error
                            }
                    }
                    is UsbPtpOpenResult.Rejected -> throw SavedCameraConnectException(opened.message)
                }
            } else if (record.transport == SavedCameraTransport.CAMERA_ACCESS_POINT) {
                if (!wifiEnabled()) throw wifiOff()
                val ssid =
                    cameraApSsid ?: record.wifiSsid
                        ?: throw SavedCameraConnectException(copy.text(R.string.conn_ap_ssid_missing))
                val key =
                    cameraApKey ?: environment.credentials.passphrase(ssid)
                        ?: throw SavedCameraConnectException(copy.text(R.string.conn_ap_key_missing, ssid))
                _phase.value = SavedCameraPhase.Joining(record.displayTitle)
                // Pre-scan + fail-fast retries live inside NikonCameraAp.join.
                environment.primeCameraApScan(ssid)
                if (!environment.joinCameraAp(ssid, key)) {
                    // Wi-Fi toggled off after the join was staged: the joiner bails in
                    // milliseconds, and the generic copy would be misleading.
                    if (!wifiEnabled()) throw wifiOff()
                    throw SavedCameraConnectException(copy.text(R.string.conn_ap_join_failed, ssid), reason = ConnectionFailure.Reason.JoinFailed)
                }
                // The encrypted store is the only place a confirmed key lives: a key that arrived
                // from the add-setup scan has never been written anywhere else.
                environment.credentials.save(ssid, key)
                // Wi-Fi association can complete before the camera answers PTP-IP Init; racing
                // that window surfaces rejectedInitiator.
                delay(CAMERA_AP_POST_JOIN_SETTLE_MILLIS)
                val camera = environment.discoverOnCameraAp(record.cameraName)
                    ?: throw SavedCameraConnectException(
                        copy.text(R.string.conn_ap_camera_not_found, ssid), reason = ConnectionFailure.Reason.NotFound,
                    )
                host = camera.host
                expectedName = camera.name
            } else if (discoveryFor(record) == null && record.host !in aliveHosts.value) {
                // A router or hotspot setup the list does not see is dialled at its stored address
                // blind. Ask the network first: a body that answers goes on, a silent one ends here
                // with copy naming the real cause, not a PTP timeout (Swift twin: the iOS connect).
                _phase.value = SavedCameraPhase.Waking(record.displayTitle)
                val wake = NikonBodyWake.awaitAnswer(host) { listDiscovery.alive(setOf(it)).isNotEmpty() }
                if (wake is NikonBodyWake.Outcome.Silent) {
                    throw SavedCameraConnectException(
                        NikonBodyWake.silentMessage(record.displayTitle), reason = ConnectionFailure.Reason.NotFound,
                    )
                }
                _phase.value = SavedCameraPhase.Connecting(record.displayTitle)
            }

            val isCameraAp = record.transport == SavedCameraTransport.CAMERA_ACCESS_POINT
            val maxAttempts = if (isCameraAp) CAMERA_AP_CONNECT_ATTEMPTS else 1
            var lastFailure: CameraConnectionProgress? = null
            var pairedCamera: PairedCamera? = null
            var attempt = 0
            while (pairedCamera == null && attempt < maxAttempts) {
                if (attempt > 0) delay(CAMERA_AP_CONNECT_RETRY_DELAY_MILLIS)
                attempt += 1
                _phase.value = SavedCameraPhase.Connecting(record.displayTitle)
                // Restore-then-pair; on the last camera-AP attempt after a handshake rejection,
                // force first-time pairing so a forgotten camera-side profile can be recreated.
                val useFirstTimePairing =
                    isCameraAp && attempt == maxAttempts && lastFailure?.failure?.savedProfileUnavailable == true
                val attemptSession =
                    session
                        ?: if (useFirstTimePairing) {
                            environment.createFirstTimePairingSession(host)
                        } else {
                            environment.createSession(host)
                        }
                session = attemptSession
                var pairingWasConfirmed = false
                var pairingPin: String? = null
                var failed: CameraConnectionProgress? = null
                val progressWatcher =
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        attemptSession.connectionProgress.collect { progress ->
                            when (progress.phase) {
                                // The dial's own body wake (OpenCine `NikonBodyWake`): the same
                                // waiting step as the pre-dial wake, then back to the handshake.
                                CameraConnectionPhase.DISCOVERING -> _phase.value = SavedCameraPhase.Waking(record.displayTitle)
                                CameraConnectionPhase.HANDSHAKING ->
                                    if (_phase.value is SavedCameraPhase.Waking) {
                                        _phase.value = SavedCameraPhase.Connecting(record.displayTitle)
                                    }
                                CameraConnectionPhase.PAIRING -> _phase.value = SavedCameraPhase.Pairing(record.displayTitle)
                                CameraConnectionPhase.CONFIRM_ON_CAMERA -> {
                                    pairingWasConfirmed = true
                                    pairingPin = progress.detail.ifBlank { null }
                                    _phase.value = SavedCameraPhase.ConfirmOnCamera(record.displayTitle, pairingPin)
                                }
                                CameraConnectionPhase.FAILED -> failed = progress
                                else -> Unit
                            }
                        }
                    }
                try {
                    attemptSession.connect()
                    val connected = attemptSession.state.value as? CameraSessionState.Connected
                    if (isCameraAp && connected != null && !matchesApIdentity(expectedName, connected.identity.name)) {
                        throw SavedCameraConnectException(
                            copy.text(R.string.conn_ap_camera_not_found, cameraApSsid ?: record.wifiSsid.orEmpty()),
                            reason = ConnectionFailure.Reason.NotFound,
                        )
                    }
                    pairedCamera =
                        if (pairingWasConfirmed) {
                            // A saved profile was rejected and Nikon accepted a fresh pairing:
                            // never hand this temporary session to the monitor; wait for the body
                            // confirmation and reconnect with the newly restored profile.
                            _phase.value = SavedCameraPhase.ConfirmOnCamera(record.displayTitle, pairingPin)
                            withContext(NonCancellable) { attemptSession.disconnect() }
                            session = null
                            reconnectAfterBodyConfirm(
                                environment,
                                record.copy(
                                    host = host,
                                    cameraName = connected?.identity?.name ?: expectedName,
                                    lastSeenAtEpochMillis = System.currentTimeMillis(),
                                ),
                                discovered = { discoveredCameras.value },
                                usbCameras = { usbCameras.value },
                            ) { _phase.value = SavedCameraPhase.Reconnecting(record.displayTitle) }
                        } else {
                            connected?.let {
                                PairedCamera(
                                    session = attemptSession,
                                    savedCamera =
                                        record.copy(
                                            host = host,
                                            cameraName = it.identity.name,
                                            lastSeenAtEpochMillis = System.currentTimeMillis(),
                                        ),
                                )
                            }
                        }
                    if (pairedCamera == null) {
                        lastFailure =
                            failed ?: attemptSession.connectionProgress.value.takeIf { it.detail.isNotBlank() }
                        withContext(NonCancellable) { attemptSession.disconnect() }
                        session = null
                    }
                } finally {
                    progressWatcher.cancel()
                }
            }
            if (pairedCamera == null) throw unreachable(record, lastFailure)
            handoffSucceeded = true
            return pairedCamera
        } catch (error: SavedCameraConnectException) {
            throw error
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            throw unreachable(record, last = null)
        } finally {
            _phase.value = SavedCameraPhase.Idle
            if (!handoffSucceeded) {
                session?.let { active -> withContext(NonCancellable) { active.disconnect() } }
                if (record.transport == SavedCameraTransport.CAMERA_ACCESS_POINT) environment.releaseCameraAp()
            }
        }
    }

    /**
     * An armed "+ Add setup" watch: suspends until the camera of [anchor] shows on [transport]
     * (a ready cable, or a discovery whose network shape fits), and returns the setup to connect.
     * Strict name matching, except that a single shape-fitting candidate is the camera the tap
     * consented to (a generic name never matches strictly).
     */
    suspend fun awaitSetup(anchor: SavedCameraRecord, transport: SavedCameraTransport): SavedCameraRecord {
        _phase.value = SavedCameraPhase.WatchingForSetup(anchor.displayTitle, transport)
        try {
            while (true) {
                val host =
                    when (transport) {
                        SavedCameraTransport.USB_C -> {
                            val ready = usbCameras.value.filter { it.access == UsbPtpCameraAccess.READY }
                            (ready.firstOrNull { SavedCameraRecords.cameraNamesMatch(it.displayName, anchor.cameraName) }
                                ?: ready.singleOrNull())?.hostKey
                        }
                        SavedCameraTransport.INFRASTRUCTURE, SavedCameraTransport.PHONE_HOTSPOT -> {
                            val fitting =
                                discoveredCameras.value.filter {
                                    SavedCameraRecords.isPhoneHotspotHost(it.host, hotspotSubnetBases.value) ==
                                        (transport == SavedCameraTransport.PHONE_HOTSPOT)
                                }
                            (fitting.firstOrNull { SavedCameraRecords.cameraNamesMatch(it.name, anchor.cameraName) }
                                ?: fitting.singleOrNull())?.host
                        }
                        SavedCameraTransport.CAMERA_ACCESS_POINT -> null
                    }
                if (host != null) {
                    // A fresh profile id keeps the new setup from merging into the sibling it was
                    // copied from; it saves itself on the connect.
                    return anchor.copy(transport = transport, host = host, profileID = host, wifiSsid = null, lastSeenAtEpochMillis = null)
                }
                delay(500)
            }
        } finally {
            _phase.value = SavedCameraPhase.Idle
        }
    }

    private fun wifiOff() = SavedCameraConnectException(copy.text(R.string.conn_wifi_off_detail), wifiOff = true)

    /**
     * The card's copy for a setup that did not connect. A router or hotspot camera that cannot be
     * found is overwhelmingly a phone on the wrong network, so those setups add that hint; access
     * point setups never do, their remedy is the join flow reconnect already runs.
     */
    /**
     * Why a saved USB-C setup has no ready body (OpenCine #477). A body still waiting on Android's
     * USB prompt, or one the operator refused, is an access problem: the prompt is asked again so
     * Retry connects once it is approved. No body on the cable is a camera the phone can't see.
     */
    private fun usbNotReady(source: UsbPtpCameraSource): SavedCameraConnectException {
        val waiting =
            usbCameras.value.firstOrNull {
                it.access == UsbPtpCameraAccess.NEEDS_PERMISSION || it.access == UsbPtpCameraAccess.DENIED
            }
        waiting?.let(source::requestPermission)
        return SavedCameraConnectException(
            copy.text(R.string.conn_usb_not_ready),
            reason =
                if (waiting != null) {
                    ConnectionFailure.Reason.Permission(ConnectionFailure.Permission.USB)
                } else {
                    ConnectionFailure.Reason.NotFound
                },
        )
    }

    private fun unreachable(record: SavedCameraRecord, last: CameraConnectionProgress?): SavedCameraConnectException {
        // A body the wake never heard gets the shared copy iOS shows, named like the card. It
        // already names the network cause, so no second hint.
        if (last?.failure == CameraConnectionFailure.CAMERA_SILENT) {
            return SavedCameraConnectException(NikonBodyWake.silentMessage(record.displayTitle), reason = ConnectionFailure.Reason.NotFound)
        }
        val message =
            friendlyCameraConnectionFailure(
                last?.failure,
                last?.detail?.ifBlank { null } ?: copy.text(R.string.conn_unreachable_detail, record.displayTitle),
            )
        val hint =
            when (record.transport) {
                SavedCameraTransport.INFRASTRUCTURE, SavedCameraTransport.PHONE_HOTSPOT -> " " + copy.text(R.string.conn_wrong_network_hint)
                SavedCameraTransport.CAMERA_ACCESS_POINT, SavedCameraTransport.USB_C -> ""
            }
        return SavedCameraConnectException(message + hint, reason = last?.failure.reason())
    }
}
