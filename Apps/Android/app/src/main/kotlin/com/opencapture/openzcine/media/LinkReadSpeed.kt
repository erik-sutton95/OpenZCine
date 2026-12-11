package com.opencapture.openzcine.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.opencapture.opencine.cameracontrols.MonitorSettingsLinkSpeedSource
import com.opencapture.opencine.media.MediaLinkSpeedTest
import com.opencapture.opencine.media.MediaReadSpeedLog
import com.opencapture.opencine.nikon.NikonMediaClipRecord
import com.opencapture.opencine.nikon.NikonNative
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Card read speed this camera session (#464): finished camera transfers and Test Link Speed feed
 * one shared [MediaReadSpeedLog], and Settings shows [readout]. iOS: `NativeAppModel.mediaReadSpeed`.
 */
internal class LinkReadSpeed(private val nanoTime: () -> Long = System::nanoTime) {
    private val log = MediaReadSpeedLog()
    private val current = MutableStateFlow<String?>(null)
    private var owner: Long? = null
    private var overUsb = false

    /** "40 MB/s · USB 2 · peak 61 MB/s", null until a read counted. */
    val readout: StateFlow<String?> = current

    /** The active camera session; another session (or transport) starts the log over. */
    @Synchronized
    fun bind(owner: Long?, overUsb: Boolean) {
        if (owner != this.owner || overUsb != this.overUsb) reset()
        this.owner = owner
        this.overUsb = overUsb
    }

    @Synchronized
    fun record(bytes: Long, seconds: Double, overUsb: Boolean): Long? =
        log.record(bytes, seconds, overUsb).also { current.value = log.readout }

    @Synchronized
    fun reset() {
        log.reset()
        current.value = null
    }

    /** [listener] with its finished or stopped transfer counted as a card read from [resumeOffset]. */
    fun measuring(listener: NikonNative.MediaTransferListener, resumeOffset: Long): NikonNative.MediaTransferListener {
        val started = nanoTime()
        val usb = synchronized(this) { overUsb }
        return object : NikonNative.MediaTransferListener by listener {
            override fun onCompleted(totalBytes: Long) {
                count(totalBytes)
                listener.onCompleted(totalBytes)
            }

            override fun onStopped(cachedBytes: Long) {
                count(cachedBytes)
                listener.onStopped(cachedBytes)
            }

            private fun count(endOffset: Long) {
                record(endOffset - resumeOffset, (nanoTime() - started) / 1e9, usb)
            }
        }
    }

    companion object {
        /** The app's one log: every transfer bridge and Settings read it. */
        val shared = LinkReadSpeed()
    }
}

/** What Test Link Speed reads from: the Swift connection owner, its transport and the last listing. */
internal class LinkSpeedTestTarget(
    val connectionOwner: Long,
    val overUsb: Boolean,
    val clips: () -> List<NikonMediaClipRecord>,
)

internal sealed interface LinkSpeedProbeResult {
    data class Measured(val bytes: Long, val seconds: Double) : LinkSpeedProbeResult

    data class Failed(val message: String) : LinkSpeedProbeResult
}

/**
 * Test Link Speed (#464): reads the start of one camera object through the Swift-owned transfer,
 * keeps nothing, and times it. The shared [MediaLinkSpeedTest] sets how much and for how long;
 * refusing the next chunk ends the transfer there. Swift twin: `NikonLinkSpeedProbe`.
 */
internal suspend fun probeLinkSpeed(
    bridge: MediaObjectTransferBridge,
    handle: Int,
    objectBytes: Long,
    overUsb: Boolean,
    nanoTime: () -> Long = System::nanoTime,
): LinkSpeedProbeResult = withContext(Dispatchers.IO) {
    val length = MediaLinkSpeedTest.readLength(objectBytes, overUsb)
    val limit = MediaLinkSpeedTest.TIME_LIMIT.inWholeNanoseconds
    val result = CompletableDeferred<LinkSpeedProbeResult>()
    val started = nanoTime()
    var read = 0L
    fun measured() = LinkSpeedProbeResult.Measured(read, (nanoTime() - started) / 1e9)
    try {
        bridge.startMediaTransfer(handle, objectBytes, 0L, object : NikonNative.MediaTransferListener {
            override fun onStarted(totalBytes: Long) = Unit

            override fun onChunk(offset: Long, bytes: ByteArray): Boolean {
                read += bytes.size
                if (read < length && nanoTime() - started < limit) return true
                result.complete(measured())
                return false
            }

            override fun onCompleted(totalBytes: Long) {
                result.complete(measured())
            }

            override fun onStopped(cachedBytes: Long) {
                result.complete(measured())
            }

            override fun onFailed(message: String) {
                result.complete(LinkSpeedProbeResult.Failed(message))
            }
        })
        withTimeoutOrNull(MediaLinkSpeedTest.TIME_LIMIT + 10.seconds) { result.await() }
            ?: LinkSpeedProbeResult.Failed("The test read did not finish.")
    } finally {
        if (!result.isCompleted) bridge.stopMediaTransfer()
    }
}

/**
 * One Test Link Speed run: the largest listed clip, read and folded into [speed]. Returns the
 * shared status copy when the test gave no reading, null after a reading.
 */
internal suspend fun runLinkSpeedTest(
    target: LinkSpeedTestTarget,
    speed: LinkReadSpeed,
    bridge: MediaObjectTransferBridge = SwiftCoreMediaObjectTransferBridge(target.connectionOwner),
    nanoTime: () -> Long = System::nanoTime,
): String? {
    val clips = withContext(Dispatchers.IO) { target.clips() }.filter { it.sizeBytes in 1 until 0xFFFF_FFFFL }
    val index = MediaLinkSpeedTest.sourceIndex(clips.map { it.sizeBytes })
        ?: return if (clips.isEmpty()) MediaLinkSpeedTest.NEEDS_LISTING else MediaLinkSpeedTest.NEEDS_LARGER_CLIP
    val clip = clips[index]
    return when (val result = probeLinkSpeed(bridge, clip.handle.toInt(), clip.sizeBytes, target.overUsb, nanoTime)) {
        is LinkSpeedProbeResult.Measured ->
            if (speed.record(result.bytes, result.seconds, target.overUsb) == null) MediaLinkSpeedTest.READ_TOO_SHORT
            else null
        is LinkSpeedProbeResult.Failed -> MediaLinkSpeedTest.READ_FAILED
    }
}

/** Settings > Link > Link Speed over [speed]; Test runs only with a [target] session. */
@Composable
internal fun rememberLinkSpeedSource(
    target: LinkSpeedTestTarget?,
    speed: LinkReadSpeed = LinkReadSpeed.shared,
): MonitorSettingsLinkSpeedSource {
    val readout by speed.readout.collectAsState()
    var testing by remember { mutableStateOf(false) }
    var status by remember(target?.connectionOwner) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    return MonitorSettingsLinkSpeedSource(readout, status, isTesting = testing, canTest = target != null) {
        val run = target ?: return@MonitorSettingsLinkSpeedSource
        if (testing) return@MonitorSettingsLinkSpeedSource
        testing = true
        status = null
        scope.launch {
            try {
                status = runLinkSpeedTest(run, speed)
            } finally {
                testing = false
            }
        }
    }
}
