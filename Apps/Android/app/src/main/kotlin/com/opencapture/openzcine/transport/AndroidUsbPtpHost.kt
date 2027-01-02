package com.opencapture.openzcine.transport

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import android.os.Build
import androidx.core.content.ContextCompat
import java.io.Closeable
import java.nio.BufferOverflowException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import com.opencapture.opencine.nikon.UsbPtpOpenResult
import com.opencapture.opencine.nikon.UsbPtpTransport

/** Current access state for a compatible USB PTP camera. */
public enum class UsbPtpCameraAccess {
    /** Android has not granted this app access to the attached camera yet. */
    NEEDS_PERMISSION,

    /** The camera is attached, permissioned, and has a stable saved-record key. */
    READY,

    /** The operator denied Android's per-device USB permission prompt. */
    DENIED,

    /** Android did not expose a serial, so a durable reconnect key is unavailable. */
    IDENTITY_UNAVAILABLE,
}

/**
 * A compatible, locally attached USB PTP camera.
 *
 * [token] is an in-memory Android device handle, never a saved identity.
 * [hostKey] is available only when [access] is [UsbPtpCameraAccess.READY],
 * and contains a local digest rather than the raw USB serial. UI must not
 * render or log it. [isDebugFixture] is true only for source-set-isolated
 * screenshot fixtures and must never describe physical Android USB hardware.
 */
public data class UsbPtpCamera(
    public val token: String,
    public val displayName: String,
    public val access: UsbPtpCameraAccess,
    public val hostKey: String?,
    public val isDebugFixture: Boolean = false,
)

/**
 * Re-opens the currently attached, permissioned camera that matches [hostKey].
 *
 * Used by USB monitor recovery after the previous transport closed. Never
 * invents a device identity: if the body is gone or still needs permission,
 * the operator sees a reconnect failure instead of a 1 ms handshake collapse.
 */
internal fun reopenReadyUsbTransport(
    source: UsbPtpCameraSource,
    hostKey: String,
    onDiagnosticPhase: (String) -> Unit = {},
): UsbPtpOpenResult {
    val camera =
        source.cameras.value.firstOrNull { candidate ->
            candidate.access == UsbPtpCameraAccess.READY && candidate.hostKey == hostKey
        }
            ?: return UsbPtpOpenResult.Rejected(
                message = "Connect your USB-C camera and approve access, then try again.",
                diagnosticPhase = "usb.reconnect.notReady",
            ).also {
                // The source records its own open failures; this one never reaches it, and the
                // session logs only `failed.usb` for a rejected reopen.
                onDiagnosticPhase(it.diagnosticPhase)
            }
    return source.open(camera)
}

/**
 * Opens [camera] on [dispatcher], never on the caller's (main) thread.
 *
 * [UsbPtpCameraSource.open] blocks on USB control transfers: GET_DEVICE_STATUS, and on a busy body
 * a Device Reset with its settle polls, seconds in all. Run from a camera-row tap it froze the
 * pairing screen. The open itself is not cancellable (it claims the interface); a caller that
 * left while it ran gets a cancellation and the transport it no longer wants is closed.
 */
internal suspend fun UsbPtpCameraSource.openOffMain(
    camera: UsbPtpCamera,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): UsbPtpOpenResult {
    var opened: UsbPtpOpenResult? = null
    try {
        // withContext drops its result when the caller was cancelled meanwhile, so the result
        // is kept here, where the cancellation can still close it.
        withContext(dispatcher + NonCancellable) { opened = open(camera) }
        currentCoroutineContext().ensureActive()
    } catch (cancelled: CancellationException) {
        (opened as? UsbPtpOpenResult.Opened)?.transport?.close()
        throw cancelled
    }
    return checkNotNull(opened)
}

/**
 * Android USB-host seam used by pairing and saved-camera reconnect.
 *
 * It owns `UsbManager`, permission broadcasts, endpoint selection, and raw
 * bytes only. Swift owns PTP container framing, session strategy, camera
 * operations, and Nikon-specific policy through the JNI facade.
 */
public interface UsbPtpCameraSource : Closeable {
    /** Current compatible USB cameras, updated for attach/detach/permission events. */
    public val cameras: StateFlow<List<UsbPtpCamera>>

    /**
     * Re-enumerates the currently attached USB devices on demand. Samsung (and
     * some other OEMs) do NOT deliver `ACTION_USB_DEVICE_ATTACHED` to a
     * runtime-registered receiver, so a camera plugged in after the source was
     * constructed never reaches [cameras] via the broadcast path. The discover
     * UI polls this while it waits so an attached camera is still found.
     */
    public fun refresh()

    /** Requests Android's per-device permission for a [UsbPtpCameraAccess.NEEDS_PERMISSION] camera. */
    public fun requestPermission(camera: UsbPtpCamera)

    /** Opens an authorized compatible camera, or returns actionable recovery copy. */
    public fun open(camera: UsbPtpCamera): UsbPtpOpenResult
}

/**
 * Production [UsbPtpCameraSource] over Android USB Host APIs.
 *
 * The dynamic receiver covers foreground attach/detach while the app's saved
 * camera home is visible. A detached camera closes its live transport before
 * state is published, so Swift's event/session layer observes a hard link
 * loss rather than continuing against a recycled device handle.
 */
public class AndroidUsbPtpCameraSource(
    context: Context,
    private val usbManager: UsbManager = context.getSystemService(UsbManager::class.java),
    /**
     * Closed diagnostic phases for the exported report — see `DiagnosticEventStore`. Only the
     * phase token crosses this seam: never the device path, the vendor/product ids or the serial,
     * only whether each was RESOLVABLE.
     */
    private val onDiagnosticPhase: (String) -> Unit = {},
) : UsbPtpCameraSource {
    private val appContext: Context = context.applicationContext
    private val mutableCameras = MutableStateFlow(emptyList<UsbPtpCamera>())
    override val cameras: StateFlow<List<UsbPtpCamera>> = mutableCameras.asStateFlow()
    private val activeConnections = ConcurrentHashMap<String, AndroidUsbPtpTransport>()
    private val attachmentState = UsbPtpAttachmentState()
    /** Serializes attachment generations with post-claim transport registration. */
    private val lifecycleLock = Any()
    /**
     * The last phase recorded per device, so a 1.5 s enumeration poll writes one breadcrumb per
     * CHANGE rather than forty a minute. A report that scrolls is a report nobody reads.
     */
    private val lastDiagnosticPhase = ConcurrentHashMap<String, String>()
    @Volatile private var closed: Boolean = false

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val device = intent.usbDevice() ?: return
                when (intent.action) {
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                        val transport =
                            synchronized(lifecycleLock) {
                                attachmentState.detach(device.deviceName)
                                activeConnections.remove(device.deviceName)
                            }
                        transport?.close()
                        refresh(excludingToken = device.deviceName)
                        return
                    }
                    usbPermissionAction -> {
                        synchronized(lifecycleLock) {
                            attachmentState.recordPermissionResult(
                                token = device.deviceName,
                                granted =
                                    intent.getBooleanExtra(
                                        UsbManager.EXTRA_PERMISSION_GRANTED,
                                        false,
                                    ),
                            )
                        }
                    }
                }
                refresh()
            }
        }

    init {
        val filter =
            IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
                addAction(usbPermissionAction)
            }
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        refresh()
    }

    override fun requestPermission(camera: UsbPtpCamera) {
        if (
            closed ||
                (camera.access != UsbPtpCameraAccess.NEEDS_PERMISSION &&
                    camera.access != UsbPtpCameraAccess.DENIED)
        ) {
            return
        }
        val device = usbManager.deviceList[camera.token] ?: return
        if (descriptorSelection(device) == null) return
        synchronized(lifecycleLock) {
            if (closed) return
            attachmentState.requestPermissionAgain(camera.token)
        }
        refresh()
        usbManager.requestPermission(device, permissionIntent())
    }

    override fun open(camera: UsbPtpCamera): UsbPtpOpenResult {
        val device = usbManager.deviceList[camera.token]
            ?: return rejectOpen(
                "The USB-C camera is no longer attached. Reconnect the cable and try again.",
                "usb.open.detached",
            )
        val attachmentLease =
            synchronized(lifecycleLock) {
                if (closed) {
                    return rejectOpen(
                        "USB camera discovery is no longer active.",
                        "usb.open.detached",
                    )
                }
                attachmentState.captureOpenLease(device.deviceName)
            }
                ?: return rejectOpen(
                    "The USB-C camera is no longer attached. Reconnect the cable and try again.",
                    "usb.open.detached",
                )
        if (!usbManager.hasPermission(device)) {
            return rejectOpen(
                "Allow USB access for this camera, then try connecting again.",
                "usb.open.noPermission",
            )
        }
        val selection = descriptorSelection(device)
            ?: return rejectOpen(
                "This USB device does not expose the complete PTP camera interface OpenZCine needs.",
                "usb.open.noPtpInterface",
            )
        val hostKey = stableHostKey(device)
        val connection = usbManager.openDevice(device)
            ?: return rejectOpen(
                "Android could not open this USB camera. Disconnect it, approve access again, and retry.",
                "usb.open.device",
            )
        val usbInterface = device.getInterface(selection.interfaceIndex)
        if (!connection.claimInterface(usbInterface, true)) {
            connection.close()
            return rejectOpen(
                "Android could not claim the camera's PTP USB interface. Close other camera apps and retry.",
                "usb.open.claim",
            )
        }
        val bulkIn = endpoint(usbInterface, selection.bulkInAddress)
        val bulkOut = endpoint(usbInterface, selection.bulkOutAddress)
        // The system MTP handler (com.android.mtp) grabs a PTP camera on attach
        // and often leaves a stuck session: its aborted OpenSession stalls the
        // bulk pipes, so our first write fails with -1 even after a force-claim.
        // A clean status can still leave the first GetDeviceInfo probe wedged.
        // Only that establishment probe is eligible for a reset and replay.
        if (!recoverStalledPtpInterface(connection, usbInterface.id, bulkIn.address, bulkOut.address)) {
            connection.releaseInterface(usbInterface)
            connection.close()
            return rejectOpen(
                "The camera did not become ready after USB reset. Reconnect the cable and try again.",
                usbResetDiagnosticPhase(false),
            )
        }
        val eventIn = endpoint(usbInterface, selection.eventInAddress)
        val eventRequest = UsbRequest()
        if (!eventRequest.initialize(connection, eventIn)) {
            connection.releaseInterface(usbInterface)
            connection.close()
            eventRequest.close()
            return rejectOpen(
                "Android could not open the camera's PTP event endpoint. Reconnect the cable and retry.",
                "usb.open.eventEndpoint",
            )
        }
        val transport =
            AndroidUsbPtpTransport(
                connection = connection,
                usbInterface = usbInterface,
                bulkIn = bulkIn,
                bulkOut = bulkOut,
                eventIn = eventIn,
                eventRequest = eventRequest,
                onDiagnosticPhase = onDiagnosticPhase,
            )
        transport.setOnClosed {
            synchronized(lifecycleLock) {
                if (activeConnections.remove(device.deviceName, transport)) {
                    attachmentState.markTransportClosed(device.deviceName)
                }
            }
        }
        var replacedTransport: AndroidUsbPtpTransport? = null
        val rejectOpenedTransport =
            synchronized(lifecycleLock) {
                if (
                    closed ||
                        !attachmentState.isCurrent(attachmentLease) ||
                        usbManager.deviceList[device.deviceName] == null
                ) {
                    true
                } else {
                    replacedTransport = activeConnections.put(device.deviceName, transport)
                    attachmentState.markTransportOpened(device.deviceName)
                    false
                }
            }
        if (rejectOpenedTransport) {
            transport.close()
            return rejectOpen(
                "The USB-C camera changed while Android opened it. Reconnect the cable and try again.",
                "usb.open.changed",
            )
        }
        replacedTransport?.close()
        return UsbPtpOpenResult.Opened(
            transport = transport,
            hostKey = hostKey,
            displayName = displayName(device),
        )
    }

    override fun close() {
        val transports =
            synchronized(lifecycleLock) {
                if (closed) return
                closed = true
                activeConnections.values.toList().also { activeConnections.clear() }
            }
        runCatching { appContext.unregisterReceiver(receiver) }
        transports.forEach(AndroidUsbPtpTransport::close)
        mutableCameras.value = emptyList()
    }

    /**
     * Clears a PTP interface another USB host (Samsung's com.android.mtp) may
     * have left mid-transaction, so our first bulk write does not fail with -1.
     * Status-driven: a camera whose class status already reads OK is left
     * untouched — a blind Device Reset on a healthy ZR makes it silently drop
     * the next command container, which desyncs the whole session.
     *
     * 1. PTP class GET_DEVICE_STATUS (bmRequestType 0xA1, bRequest 0x67). OK
     *    (0x2001) means clean — do nothing.
     * 2. Otherwise: Device Reset Request (0x21, 0x66), CLEAR_FEATURE(HALT) on
     *    both bulk pipes, then poll GET_DEVICE_STATUS until the body reports
     *    OK again (the reset is not instant on the ZR).
     */
    private fun recoverStalledPtpInterface(
        connection: UsbDeviceConnection,
        interfaceId: Int,
        bulkInAddress: Int,
        bulkOutAddress: Int,
    ): Boolean {
        val deadline = UsbWriteDeadline(3_500) { android.os.SystemClock.elapsedRealtime() }
        val status = ptpDeviceStatus(connection, interfaceId, timeoutMillis = 500)
        onDiagnosticPhase(usbStatusDiagnosticPhase(status))
        if (status == PTP_STATUS_OK) return true
        val settled =
            ptpResetAndSettle(connection, interfaceId, bulkInAddress, bulkOutAddress, USB_DIAG_TAG, deadline)
        onDiagnosticPhase(usbResetDiagnosticPhase(settled))
        return settled
    }


    override fun refresh() {
        refresh(excludingToken = null)
    }

    private fun refresh(excludingToken: String? = null) {
        synchronized(lifecycleLock) {
            if (closed) return
            val attached = usbManager.deviceList.values.filter { it.deviceName != excludingToken }
            mutableCameras.value =
                attached
                    .mapNotNull(::camera)
                    .sortedBy(UsbPtpCamera::displayName)
            // Why the list is what it is, per attached device. An empty list and a device the
            // selector rejected look identical on screen — both read "Waiting for camera on
            // USB-C" — and a field report of the wizard waiting for ever with the cable in and
            // permission granted could not be told apart from a cable that was never plugged in.
            // One line per pass says which.
            val states =
                attached.map { device ->
                    val ptp = descriptorSelection(device) != null
                    val permitted = usbManager.hasPermission(device)
                    val serial =
                        if (permitted) {
                            runCatching { device.serialNumber }.getOrNull().isNullOrBlank().not()
                        } else {
                            null
                        }
                    Triple(device, Triple(ptp, permitted, serial), diagnosticPhase(device.deviceName, ptp, permitted, serial))
                }
            android.util.Log.i(
                USB_DIAG_TAG,
                "usb refresh devices=${attached.size} cameras=${mutableCameras.value.size} " +
                    states.joinToString(" ") { (device, facts, _) ->
                        val (ptp, permitted, serial) = facts
                        "[${device.deviceName} vid=${device.vendorId} pid=${device.productId} " +
                            "ptp=$ptp permitted=$permitted serial=$serial]"
                    },
            )
            // The exported report gets the same three facts as CLOSED codes. Logcat needs a
            // device attached and a cable to a laptop; a field report is a file an operator can
            // send, and until now it could not tell a declined dialog from a grant that did not
            // stick from a serial the ROM would not surface.
            for ((device, _, phase) in states) {
                if (phase != null && lastDiagnosticPhase.put(device.deviceName, phase) != phase) {
                    onDiagnosticPhase(phase)
                }
            }
            lastDiagnosticPhase.keys.retainAll(attached.map(UsbDevice::getDeviceName).toSet())
        }
    }

    /** The one closed code that describes this device right now, or null when nothing changed. */
    private fun diagnosticPhase(
        token: String,
        ptp: Boolean,
        permitted: Boolean,
        serial: Boolean?,
    ): String? =
        when {
            !ptp -> "usb.attached.noPtpInterface"
            !permitted ->
                if (attachmentState.isDenied(token)) {
                    "usb.attached.permissionDenied"
                } else {
                    "usb.attached.needsPermission"
                }
            serial == false -> "usb.attached.noSerial"
            else -> "usb.attached.ready"
        }

    private fun camera(device: UsbDevice): UsbPtpCamera? {
        descriptorSelection(device) ?: return null
        val token = device.deviceName
        attachmentState.observeAttached(token)
        val hasPermission = usbManager.hasPermission(device)
        val hostKey = if (hasPermission) stableHostKey(device) else null
        val access =
            attachmentState.access(
                token = token,
                hasUsbPermission = hasPermission,
                hasStableIdentity = hostKey != null,
            ) ?: return null
        return UsbPtpCamera(
            token = token,
            displayName = displayName(device),
            access = access,
            hostKey = if (access == UsbPtpCameraAccess.READY) hostKey else null,
        )
    }

    private fun descriptorSelection(device: UsbDevice): UsbPtpInterfaceSelection? =
        UsbPtpInterfaceSelector.select(
            buildList {
                for (index in 0 until device.interfaceCount) {
                    val usbInterface = device.getInterface(index)
                    add(usbInterface.descriptor(index))
                }
            },
        )

    private fun UsbInterface.descriptor(index: Int): UsbPtpInterfaceDescriptor =
        UsbPtpInterfaceDescriptor(
            index = index,
            interfaceClass = interfaceClass,
            interfaceSubclass = interfaceSubclass,
            interfaceProtocol = interfaceProtocol,
            endpoints =
                List(endpointCount) { endpointIndex ->
                    getEndpoint(endpointIndex).descriptor()
                },
        )

    private fun UsbEndpoint.descriptor(): UsbPtpEndpointDescriptor =
        UsbPtpEndpointDescriptor(
            address = address,
            direction =
                if (direction == UsbConstants.USB_DIR_IN) {
                    UsbPtpEndpointDirection.IN
                } else {
                    UsbPtpEndpointDirection.OUT
                },
            transferType =
                when (type) {
                    UsbConstants.USB_ENDPOINT_XFER_BULK -> UsbPtpTransferType.BULK
                    UsbConstants.USB_ENDPOINT_XFER_INT -> UsbPtpTransferType.INTERRUPT
                    else -> UsbPtpTransferType.OTHER
                },
        )

    private fun endpoint(usbInterface: UsbInterface, address: Int): UsbEndpoint =
        (0 until usbInterface.endpointCount)
            .map(usbInterface::getEndpoint)
            .first { it.address == address }

    private fun stableHostKey(device: UsbDevice): String =
        UsbCameraHostKey.derive(
            vendorId = device.vendorId,
            productId = device.productId,
            serialNumber = runCatching { device.serialNumber }.getOrNull(),
        )

    private fun displayName(device: UsbDevice): String {
        val product = runCatching { device.productName?.trim() }.getOrNull()
        if (!product.isNullOrEmpty()) return product
        return if (device.vendorId == NIKON_VENDOR_ID) "Nikon USB camera" else "USB PTP camera"
    }

    private fun rejectOpen(message: String, diagnosticPhase: String): UsbPtpOpenResult.Rejected {
        onDiagnosticPhase(diagnosticPhase)
        return UsbPtpOpenResult.Rejected(message, diagnosticPhase)
    }

    private fun permissionIntent(): PendingIntent =
        PendingIntent.getBroadcast(
            appContext,
            USB_PERMISSION_REQUEST_CODE,
            Intent(usbPermissionAction).setPackage(appContext.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or pendingIntentMutabilityFlag(),
        )

    private fun pendingIntentMutabilityFlag(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0

    private fun Intent.usbDevice(): UsbDevice? {
        @Suppress("DEPRECATION")
        return getParcelableExtra(UsbManager.EXTRA_DEVICE)
    }

    private companion object {
        const val NIKON_VENDOR_ID: Int = 0x04B0
        const val USB_PERMISSION_REQUEST_CODE: Int = 54054
        const val usbPermissionAction: String = "com.opencapture.openzcine.USB_PTP_PERMISSION"
        const val USB_DIAG_TAG: String = "UsbPtpDiag"
    }
}

/** Copies completed UsbRequest bytes from a heap or direct buffer. */
private fun copyUsbRequestPayload(buffer: ByteBuffer): ByteArray {
    val length = buffer.position().coerceAtLeast(0)
    if (length == 0) return ByteArray(0)
    val bytes = ByteArray(length)
    val savedPosition = buffer.position()
    buffer.rewind()
    buffer.get(bytes)
    buffer.position(savedPosition)
    return bytes
}

private const val PTP_STATUS_OK: Int = 0x2001
private const val PTP_STATUS_DEVICE_BUSY: Int = 0x2019

/**
 * The camera's PTP class status (GET_DEVICE_STATUS) as a closed diagnostic phase, never the raw
 * code: OK, busy, any other code, or unreadable (the request failed or came back short).
 */
internal fun usbStatusDiagnosticPhase(status: Int): String =
    when (status) {
        PTP_STATUS_OK -> "usb.status.ok"
        PTP_STATUS_DEVICE_BUSY -> "usb.status.busy"
        0 -> "usb.status.unreadable"
        else -> "usb.status.other"
    }

/** Whether a PTP Device Reset settled back to OK, as a closed diagnostic phase. */
internal fun usbResetDiagnosticPhase(settled: Boolean): String =
    if (settled) "usb.reset.settled" else "usb.reset.notSettled"

/** A dead bulk-out write made the transport reset the interface and retry. */
internal const val USB_BULK_OUT_RESET_PHASE: String = "usb.bulkOut.reset"

/** Outcome of one bulk-out, including a one-shot reset-and-retry after a dead write. */
internal data class UsbPtpDeadWriteOutcome(
    val byteCount: Int,
    val recoveryAttempted: Boolean,
    val retried: Boolean = false,
)

/** One monotonic budget for the first transfer, every control request, settlement and replay. */
internal class UsbWriteDeadline(timeoutMillis: Int, private val nowMillis: () -> Long) {
    private val end = nowMillis() + timeoutMillis.coerceAtLeast(0)
    fun remaining(): Int = (end - nowMillis()).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
}

/** One per claimed interface, serialized by the transport's command lock. */
internal class UsbBulkOutWriter(private val nowMillis: () -> Long) {
    private var firstTransfer = true

    fun transfer(
        bytes: ByteArray,
        timeoutMillis: Int,
        isClosed: () -> Boolean,
        write: (Int) -> Int,
        reset: (UsbWriteDeadline) -> Boolean,
    ): UsbPtpDeadWriteOutcome {
        val deadline = UsbWriteDeadline(timeoutMillis, nowMillis)
        val probe = firstTransfer && bytes.contentEquals(GET_DEVICE_INFO)
        // Success and partial progress both retire this privilege. A later transfer
        // might be data or part of a command which the body already accepted.
        firstTransfer = false
        val budget = deadline.remaining()
        if (budget == 0 || isClosed()) return UsbPtpDeadWriteOutcome(-1, false)
        val first = write(budget)
        if (!probe || first >= 0 || isClosed() || deadline.remaining() == 0) {
            return UsbPtpDeadWriteOutcome(first, false)
        }
        if (!reset(deadline)) return UsbPtpDeadWriteOutcome(first, true)
        val remaining = deadline.remaining()
        if (remaining == 0 || isClosed()) return UsbPtpDeadWriteOutcome(first, true)
        return UsbPtpDeadWriteOutcome(write(remaining), true, retried = true)
    }

    private companion object {
        // USB command container, no parameters, GetDeviceInfo (0x1001), transaction zero.
        val GET_DEVICE_INFO = byteArrayOf(12, 0, 0, 0, 1, 0, 1, 16, 0, 0, 0, 0)
    }
}

/**
 * How one failed bulk-in read ended. Android's `bulkTransfer` returns -1 for
 * both, so the time the call took is the only way to tell them apart.
 */
internal enum class UsbBulkInFailure(val diagnosticPhase: String) {
    /** The read waited out its whole timeout: the camera sent nothing. */
    TIMEOUT("usb.bulkIn.timeout"),

    /** The read failed before its timeout: a halted pipe or a transfer error. */
    ERROR("usb.bulkIn.error"),
}

/** Closed diagnostic phase for a bulk-in read that succeeded after the pipe was cleared. */
internal const val USB_BULK_IN_RECOVERED_PHASE: String = "usb.bulkIn.recovered"

/**
 * A read counts as a timeout when it used (nearly) its whole wait. The slack
 * covers the kernel's timer granularity; anything shorter failed on its own.
 */
internal fun classifyBulkInFailure(elapsedMillis: Long, timeoutMillis: Int): UsbBulkInFailure =
    if (usedWholeWait(elapsedMillis, timeoutMillis)) {
        UsbBulkInFailure.TIMEOUT
    } else {
        UsbBulkInFailure.ERROR
    }

/** A USB wait that took (nearly) its whole timeout timed out; a shorter one failed on its own. */
internal fun usedWholeWait(elapsedMillis: Long, timeoutMillis: Int): Boolean =
    elapsedMillis >= timeoutMillis - BULK_IN_TIMEOUT_SLACK_MILLIS

/** Outcome of one bulk-in read, including a one-shot pipe clear and retry after an early failure. */
internal data class UsbPtpBulkInReadOutcome(
    val byteCount: Int,
    /** How the first attempt failed, or null when it succeeded or never ran. */
    val firstFailure: UsbBulkInFailure? = null,
    /** How the retry failed, or null when there was no retry or it succeeded. */
    val retryFailure: UsbBulkInFailure? = null,
    val recoveryAttempted: Boolean = false,
    val retried: Boolean = false,
)

/**
 * The bulk-in twin of [recoverDeadBulkOutWrite] (issue #562: a Z 6III failed
 * every USB-C attempt at the first read, about 2.2 s into a 5 s deadline).
 *
 * A read that fails before its timeout is an error, typically a halted pipe
 * left by an earlier holder or an unanswered transaction. Clear the halt on
 * bulk-in only (no Device Reset: that would abort the transaction whose
 * response we are waiting for) and read once more. Everything stays inside the
 * caller's [timeoutMillis]: the clear gets a share of what is left and the
 * retry the rest, and with too little left nothing is retried. A read that used
 * its whole timeout is a timeout; there is no time left to retry it.
 *
 * [verify-on-HW] Z 6III USB-C on Android: the export should show
 * `usb.bulk-in.error` then `usb.bulk-in.recovered` and a connected session, or
 * say which way the read failed if it still does.
 */
internal fun recoverDeadBulkInRead(
    isClosed: () -> Boolean,
    canRecover: Boolean,
    timeoutMillis: Int,
    nowMillis: () -> Long,
    read: (timeoutMillis: Int) -> Int,
    clearHalt: (budgetMillis: Int) -> Unit,
): UsbPtpBulkInReadOutcome {
    if (isClosed()) return UsbPtpBulkInReadOutcome(byteCount = -1)
    val start = nowMillis()
    val first = read(timeoutMillis)
    if (first >= 0) return UsbPtpBulkInReadOutcome(byteCount = first)
    val failure = classifyBulkInFailure(nowMillis() - start, timeoutMillis)
    fun remaining(): Int = (timeoutMillis - (nowMillis() - start)).toInt()
    if (
        failure == UsbBulkInFailure.TIMEOUT ||
            !canRecover ||
            isClosed() ||
            remaining() < BULK_IN_MIN_RETRY_MILLIS
    ) {
        return UsbPtpBulkInReadOutcome(byteCount = -1, firstFailure = failure)
    }
    clearHalt((remaining() / 3).coerceIn(1, BULK_IN_CLEAR_MAX_MILLIS))
    val retryBudget = remaining()
    if (isClosed() || retryBudget < BULK_IN_MIN_RETRY_MILLIS) {
        return UsbPtpBulkInReadOutcome(byteCount = -1, firstFailure = failure, recoveryAttempted = true)
    }
    val retryStart = nowMillis()
    val retried = read(retryBudget)
    return UsbPtpBulkInReadOutcome(
        byteCount = retried,
        firstFailure = failure,
        retryFailure =
            if (retried < 0) classifyBulkInFailure(nowMillis() - retryStart, retryBudget) else null,
        recoveryAttempted = true,
        retried = true,
    )
}

/** Kernel timer slack: a read this close to its timeout timed out. */
private const val BULK_IN_TIMEOUT_SLACK_MILLIS: Int = 50

/** Shortest retry worth issuing; with less left the caller's deadline wins. */
private const val BULK_IN_MIN_RETRY_MILLIS: Int = 100

/** Upper bound for the status read and the halt clear together. */
private const val BULK_IN_CLEAR_MAX_MILLIS: Int = 500

/** PTP class GET_DEVICE_STATUS; returns the status code or 0 on failure. */
private fun ptpDeviceStatus(
    connection: UsbDeviceConnection,
    interfaceId: Int,
    timeoutMillis: Int,
): Int {
    val buffer = ByteArray(4)
    val read = runCatching {
        connection.controlTransfer(0xA1, 0x67, 0, interfaceId, buffer, buffer.size, timeoutMillis)
    }.getOrDefault(-1)
    if (read < 4) return 0
    return (buffer[2].toInt() and 0xFF) or ((buffer[3].toInt() and 0xFF) shl 8)
}

/**
 * PTP class Device Reset + CLEAR_FEATURE(HALT) on both bulk pipes, then poll
 * GET_DEVICE_STATUS until the body reports OK again. The reset is not
 * instant on the ZR — a command sent before it completes is silently
 * dropped, which desyncs every later transaction, so the settle poll is as
 * load-bearing as the reset itself. Returns whether the body settled to OK.
 */
private fun ptpResetAndSettle(
    connection: UsbDeviceConnection,
    interfaceId: Int,
    bulkInAddress: Int,
    bulkOutAddress: Int,
    tag: String,
    deadline: UsbWriteDeadline,
): Boolean {
    fun control(type: Int, request: Int, index: Int): Boolean {
        val budget = minOf(deadline.remaining(), 500)
        if (budget == 0) return false // Android interprets a zero timeout as infinite.
        return runCatching {
            connection.controlTransfer(type, request, 0, index, null, 0, budget) == 0
        }.getOrDefault(false)
    }
    if (!control(0x21, 0x66, interfaceId)) return false
    for (endpoint in intArrayOf(bulkInAddress, bulkOutAddress)) {
        if (!control(0x02, 0x01, endpoint)) return false
    }
    repeat(15) {
        if (deadline.remaining() <= 200) return false
        try {
            Thread.sleep(200L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return false
        }
        val budget = minOf(deadline.remaining(), 500)
        if (budget == 0) return false
        if (ptpDeviceStatus(connection, interfaceId, budget) == PTP_STATUS_OK && deadline.remaining() > 0) {
            android.util.Log.i(tag, "PTP reset settled")
            return true
        }
    }
    android.util.Log.i(tag, "PTP reset did not settle to OK")
    return false
}

/**
 * The `UsbRequest` / `UsbDeviceConnection` calls the interrupt-event pump makes.
 *
 * Isolated behind an interface so JVM tests can model AOSP's queued-flag
 * semantics exactly. `UsbRequest.cancel()` only asks the kernel to abort the
 * transfer; the flag that makes a second `queue()` throw
 * `IllegalStateException("this request is currently queued")` is cleared in
 * `UsbRequest.dequeue()`, and only `UsbDeviceConnection.requestWait()` calls
 * that. A fake that cleared the flag on cancel would hide the whole bug.
 */
internal interface UsbInterruptChannel {
    /** Queues [buffer] on the one interrupt-IN request; false when the connection is gone. */
    fun queue(buffer: ByteBuffer): Boolean

    /** Asks the kernel to abort the queued transfer. Never dequeues it. */
    fun cancel()

    /**
     * Waits for one completion.
     *
     * @return true when the completion was this channel's own request, which the
     *   framework has now dequeued; false for a foreign or error completion,
     *   which leaves our transfer queued.
     * @throws TimeoutException when nothing completed within [timeoutMillis].
     */
    fun awaitCompletion(timeoutMillis: Long): Boolean

    /** Releases the request itself. The connection is closed by its owner. */
    fun close()
}

/**
 * Owns the single interrupt-IN transfer PTP events arrive on.
 *
 * One request stays queued across the sparse-event timeouts a healthy body
 * produces: a Nikon camera only emits events while the host has a transfer
 * outstanding, and the ZR stalls its switch into application mode until the
 * StoreRemoved it posts here is drained. A timeout therefore keeps the exact
 * request and buffer — that path is load bearing.
 *
 * Every other outcome must hand the transfer back to the framework before
 * anything queues again. Cancelling is not enough: AOSP clears its queued flag
 * inside `dequeue()`, which runs only when `requestWait()` returns the request,
 * so a cancelled-but-unreaped request rejects the next `queue()` with
 * `IllegalStateException` and — because that call sat outside the try — killed
 * the process. When the abort cannot be reaped the connection is gone, so the
 * pump retires rather than queue again and its owner closes the session.
 */
internal class UsbInterruptEventPump(
    private val channel: UsbInterruptChannel,
    /** Monotonic milliseconds, to tell an idle wait from an early failure. */
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** Serializes reads against teardown so nothing can queue behind a close. */
    private val lock = Any()
    /** Non-null exactly while the framework still owns a queued transfer. */
    private var queuedBuffer: ByteBuffer? = null
    @Volatile private var retired: Boolean = false
    @Volatile private var stopped: Boolean = false

    /** True once no further transfer can be queued and the session must close. */
    fun isRetired(): Boolean = retired

    /**
     * Queues the first read at claim time, before the event pump starts. Load
     * bearing for Nikon application mode — never fold this into the first [read].
     */
    fun prime(maxBytes: Int) {
        synchronized(lock) {
            if (!stopped && !retired && queuedBuffer == null) queueLocked(maxBytes)
        }
    }

    /**
     * @return the event bytes, an empty array for a healthy sparse-channel
     *   timeout or a dropped oversized event, or null when this read failed.
     */
    fun read(maxBytes: Int, timeoutMillis: Int): ByteArray? =
        synchronized(lock) {
            if (stopped || retired) return@synchronized null
            val buffer = queuedBuffer ?: queueLocked(maxBytes) ?: return@synchronized null
            try {
                val start = nowMillis()
                if (!channel.awaitCompletion(timeoutMillis.toLong())) {
                    // Some ROMs (HyperOS on the Snapdragon 8 Elite among the suspects) return
                    // null from requestWait on an idle timeout instead of throwing: AOSP throws
                    // only when errno is ETIMEDOUT. A null after the whole wait is that idle
                    // timeout, so the request stays queued exactly as for a thrown one; ending
                    // the read here closed every session about a second into live view.
                    if (usedWholeWait(nowMillis() - start, timeoutMillis)) {
                        return@synchronized ByteArray(0)
                    }
                    // An early null (framework error) or foreign completion leaves our
                    // transfer queued, so it has to be aborted and reaped here.
                    releaseQueuedLocked()
                    return@synchronized null
                }
                queuedBuffer = null
                copyUsbRequestPayload(buffer)
            } catch (_: TimeoutException) {
                // A sparse PTP event channel is healthy. The request stays
                // queued on purpose and its buffer is still framework-owned, so
                // neither may be dropped. JNI maps the empty read to a typed
                // Swift timeout and the session keeps draining.
                ByteArray(0)
            } catch (_: BufferOverflowException) {
                // `requestWait` throws this from inside `dequeue`, so the
                // request is already dequeued and only the payload is lost.
                // Drop the oversized event; the pump stays healthy.
                queuedBuffer = null
                ByteArray(0)
            } catch (_: Throwable) {
                releaseQueuedLocked()
                null
            }
        }

    /**
     * Aborts any queued transfer and retires the pump for good. No drain here:
     * the owner closes the connection next, and closing its file descriptor is
     * what discards anything still outstanding. The request itself is released
     * by [release] once that has happened.
     */
    fun shutdown() {
        stopped = true
        // Cancel outside the lock: a reader parked in `awaitCompletion` wakes on
        // the abort, and it has to release the lock before teardown can proceed.
        // ponytail: worst case this still waits one event timeout (~1s) for a
        // reader the abort did not wake. Move teardown off the caller's thread
        // if a detach ever shows up as a main-thread stall.
        runCatching { channel.cancel() }
        synchronized(lock) {
            retired = true
            queuedBuffer = null
        }
    }

    /** Releases the request. Call after the owning connection is closed. */
    fun release() {
        synchronized(lock) { runCatching { channel.close() } }
    }

    /** Queues a fresh buffer, or retires the pump when the framework refuses. */
    private fun queueLocked(maxBytes: Int): ByteBuffer? {
        // Direct: some OEM USB HALs reject UsbRequest.queue on a heap array
        // (HyperOS / Snapdragon 8 Elite) while the bulkTransfer byte[] path
        // still works — handshake succeeds, then the event channel dies.
        val fresh = ByteBuffer.allocateDirect(maxBytes.coerceAtLeast(1))
        // Guarded, not bare: the framework throws for a closed connection or a
        // request teardown retired underneath us, and this is the exact call
        // that used to escape the event pump and kill the process.
        val queued = runCatching { channel.queue(fresh) }.getOrDefault(false)
        if (!queued) {
            retired = true
            return null
        }
        queuedBuffer = fresh
        return fresh
    }

    /**
     * Returns a queued transfer to the framework before anything queues again.
     * A discarded URB is still reaped, so the abort normally comes straight
     * back; if it never does, the connection is gone and the request can never
     * be queued again, so the pump retires instead.
     */
    private fun releaseQueuedLocked() {
        if (queuedBuffer == null) return
        runCatching { channel.cancel() }
        repeat(DRAIN_ATTEMPTS) {
            val reaped =
                runCatching { channel.awaitCompletion(DRAIN_TIMEOUT_MILLIS) }.getOrDefault(false)
            if (reaped) {
                queuedBuffer = null
                return
            }
        }
        retired = true
    }

    private companion object {
        const val DRAIN_ATTEMPTS: Int = 4
        const val DRAIN_TIMEOUT_MILLIS: Long = 50L
    }
}

/** Production [UsbInterruptChannel] over one initialized interrupt-IN request. */
private class UsbRequestInterruptChannel(
    private val connection: UsbDeviceConnection,
    private val request: UsbRequest,
) : UsbInterruptChannel {
    override fun queue(buffer: ByteBuffer): Boolean = request.queue(buffer)

    override fun cancel() {
        request.cancel()
    }

    override fun awaitCompletion(timeoutMillis: Long): Boolean =
        connection.requestWait(timeoutMillis) === request

    override fun close() {
        request.close()
    }
}

/** Platform byte adapter for one claimed USB PTP interface. */
private class AndroidUsbPtpTransport(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val bulkIn: UsbEndpoint,
    private val bulkOut: UsbEndpoint,
    private val eventIn: UsbEndpoint,
    eventRequest: UsbRequest,
    /** Closed bulk-in phases for the exported report; see [UsbBulkInFailure]. */
    private val onDiagnosticPhase: (String) -> Unit = {},
) : UsbPtpTransport {
    private val closeLock = Any()
    private val commandLock = Any()
    private val eventPump =
        UsbInterruptEventPump(UsbRequestInterruptChannel(connection, eventRequest))
    private val eventPacketBytes: Int = interruptUrbSize(eventIn.maxPacketSize, INITIAL_EVENT_BYTES)
    @Volatile private var closed: Boolean = false
    private val writer = UsbBulkOutWriter { android.os.SystemClock.elapsedRealtime() }
    /**
     * Bulk-in pipe clears left for this claim. Two, not one: every connect attempt
     * first drains stale input with short reads, and a halted pipe fails there
     * before the first transaction; the first real read still gets its own clear.
     */
    private var bulkInRecoveriesLeft: Int = 2
    /** Last bulk-in phase reported, so a pipe failing on every read logs one breadcrumb. */
    private var lastBulkInPhase: String? = null
    private var onClosed: (() -> Unit)? = null

    init {
        // Keep one interrupt-IN read pending from claim time: the body only
        // delivers events when the host has a transfer queued. Entering
        // application mode makes the ZR emit StoreRemoved here, and it stalls
        // that switch until the event is drained (see the Swift establish's
        // concurrent event pump). This just ensures a buffer is already
        // waiting before the pump's first read. Size is one interrupt packet,
        // never the bulk-sized chunk Swift asks for on later reads.
        eventPump.prime(eventPacketBytes)
    }

    fun setOnClosed(callback: () -> Unit) {
        val closeNow: Boolean
        synchronized(closeLock) {
            closeNow = closed
            if (!closeNow) onClosed = callback
        }
        if (closeNow) callback()
    }

    override fun writeBulk(bytes: ByteArray, timeoutMillis: Int): Int =
        synchronized(commandLock) {
            val outcome =
                writer.transfer(
                    bytes, timeoutMillis,
                    isClosed = { closed },
                    write = { budget -> connection.bulkTransfer(bulkOut, bytes, bytes.size, budget) },
                    reset = { deadline ->
                        android.util.Log.i(USB_DIAG_TAG, "USB bulk-out wedged; PTP reset")
                        onDiagnosticPhase(USB_BULK_OUT_RESET_PHASE)
                        val settled =
                            ptpResetAndSettle(
                                connection,
                                usbInterface.id,
                                bulkIn.address,
                                bulkOut.address,
                                USB_DIAG_TAG,
                                deadline,
                            )
                        onDiagnosticPhase(usbResetDiagnosticPhase(settled))
                        settled
                    },
                )
            // A failed command or data phase has an unknown outcome. Reconnection
            // must claim a new interface and establish a new session.
            if (outcome.byteCount <= 0) close()
            if (outcome.retried && outcome.byteCount > 0) {
                android.util.Log.i(USB_DIAG_TAG, "USB bulk-out recovered after PTP reset")
            }
            outcome.byteCount
        }

    override fun readBulk(maxBytes: Int, timeoutMillis: Int): ByteArray? =
        synchronized(commandLock) {
            if (closed || maxBytes !in 1..MAX_READ_BYTES) return@synchronized null
            val buffer = ByteArray(maxBytes)
            val outcome =
                recoverDeadBulkInRead(
                    isClosed = { closed },
                    canRecover = bulkInRecoveriesLeft > 0,
                    timeoutMillis = timeoutMillis,
                    nowMillis = { android.os.SystemClock.elapsedRealtime() },
                    read = { budget -> connection.bulkTransfer(bulkIn, buffer, buffer.size, budget) },
                    clearHalt = { budget -> clearBulkInHalt(budget) },
                )
            if (outcome.recoveryAttempted) bulkInRecoveriesLeft -= 1
            reportBulkIn(outcome, timeoutMillis)
            // Swift reads null as a failed link and empty as a timeout. Both failures keep
            // returning null: a timeout here must not turn into the Wi-Fi timeout copy.
            when {
                outcome.byteCount > 0 -> buffer.copyOf(outcome.byteCount)
                outcome.byteCount == 0 -> ByteArray(0)
                else -> null
            }
        }

    /**
     * Logs how a failed read ended and records one breadcrumb per change, so an
     * export says whether the camera never answered or the pipe failed early.
     */
    private fun reportBulkIn(outcome: UsbPtpBulkInReadOutcome, timeoutMillis: Int) {
        val first = outcome.firstFailure ?: return
        android.util.Log.i(
            USB_DIAG_TAG,
            "USB bulk-in read failed: ${first.name.lowercase()} (timeout ${timeoutMillis} ms)" +
                when {
                    !outcome.retried -> ""
                    outcome.byteCount >= 0 -> "; recovered after clearing the pipe"
                    else -> "; retry ${outcome.retryFailure?.name?.lowercase() ?: "failed"}"
                },
        )
        // A short read timing out is the normal answer of an empty pipe (the stale-input
        // drain before each attempt), not a camera that stopped answering.
        if (first == UsbBulkInFailure.TIMEOUT && timeoutMillis < BULK_IN_TIMEOUT_REPORT_FLOOR_MILLIS) return
        val phase =
            if (outcome.retried && outcome.byteCount > 0) USB_BULK_IN_RECOVERED_PHASE else first.diagnosticPhase
        if (outcome.retried && outcome.byteCount > 0) recordBulkInPhase(first.diagnosticPhase)
        recordBulkInPhase(phase)
    }

    private fun recordBulkInPhase(phase: String) {
        if (lastBulkInPhase == phase) return
        lastBulkInPhase = phase
        onDiagnosticPhase(phase)
    }

    /**
     * PTP USB recovery for a halted bulk-in: read the class status (logged, it
     * names what the camera thinks happened), then CLEAR_FEATURE(ENDPOINT_HALT)
     * on bulk-in only. Bounded by [budgetMillis] in total.
     */
    private fun clearBulkInHalt(budgetMillis: Int) {
        val each = (budgetMillis / 2).coerceAtLeast(1)
        val status = ptpDeviceStatus(connection, usbInterface.id, each)
        onDiagnosticPhase(usbStatusDiagnosticPhase(status))
        val cleared =
            runCatching {
                connection.controlTransfer(0x02, 0x01, 0, bulkIn.address, null, 0, each)
            }.getOrDefault(-1)
        android.util.Log.i(
            USB_DIAG_TAG,
            "USB bulk-in failed early; device status 0x${Integer.toHexString(status)}, " +
                "halt clear ${if (cleared >= 0) "sent" else "failed"}",
        )
    }

    override fun readEvent(maxBytes: Int, timeoutMillis: Int): ByteArray? {
        if (closed || maxBytes !in 1..MAX_READ_BYTES) return null
        val bytes = eventPump.read(interruptUrbSize(eventIn.maxPacketSize, maxBytes), timeoutMillis)
        // A retired pump can never queue another interrupt read, so this USB
        // session is over. Close it here instead of letting the caller retry
        // into a pipe that will never deliver; Swift then sees a typed
        // connection-closed failure and the source drops the transport.
        if (eventPump.isRetired()) close()
        return bytes
    }

    override fun isClosed(): Boolean = closed

    override fun close() {
        val callback: (() -> Unit)?
        synchronized(closeLock) {
            if (closed) return
            closed = true
            callback = onClosed
            onClosed = null
        }
        // Retire the pump first: `requestWait` may be blocked on the sparse
        // interrupt pipe, and the abort both wakes it and guarantees no reader
        // can queue another transfer behind this teardown. Release the interface
        // next, and close the request only after the connection is gone.
        eventPump.shutdown()
        runCatching { connection.releaseInterface(usbInterface) }
        connection.close()
        eventPump.release()
        callback?.invoke()
    }

    private companion object {
        const val MAX_READ_BYTES: Int = 1024 * 1024
        const val INITIAL_EVENT_BYTES: Int = 512
        const val USB_DIAG_TAG: String = "UsbPtpDiag"
        /** Reads shorter than this time out on a healthy, empty pipe; not worth a breadcrumb. */
        const val BULK_IN_TIMEOUT_REPORT_FLOOR_MILLIS: Int = 1_000
    }
}
