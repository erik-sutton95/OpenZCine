package com.opencapture.openzcine.media

import com.opencapture.opencine.media.MediaLinkSpeedTest
import com.opencapture.opencine.nikon.NikonMediaClipRecord
import com.opencapture.opencine.nikon.NikonMediaContentKind
import com.opencapture.opencine.nikon.NikonNative
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

/** #464 card read speed: SIMULATED camera transfers, no PTP or physical qualification. */
class LinkReadSpeedTest {
    /** A clock the transfer advances: each chunk takes [chunkNanos]. */
    private class Clock(var now: Long = 0L)

    /** Delivers [chunk]-sized pieces synchronously, as the Swift pump does on its thread. */
    private class SimulatedBridge(
        private val clock: Clock,
        private val chunkNanos: Long,
        private val chunk: Int = 1 shl 20,
        private val failure: String? = null,
    ) : MediaObjectTransferBridge {
        var stops = 0
        override val isAvailable = true
        override fun resolveMediaSize(handle: Int, reportedSize: Long) = reportedSize
        override fun startMediaTransfer(handle: Int, reportedSize: Long, resumeOffset: Long,
            listener: NikonNative.MediaTransferListener) {
            failure?.let { return listener.onFailed(it) }
            listener.onStarted(reportedSize)
            var offset = resumeOffset
            while (offset < reportedSize) {
                val size = minOf(chunk.toLong(), reportedSize - offset).toInt()
                clock.now += chunkNanos
                if (!listener.onChunk(offset, ByteArray(size))) {
                    return listener.onFailed("The progressive media cache rejected a camera chunk.")
                }
                offset += size
            }
            listener.onCompleted(offset)
        }
        override fun stopMediaTransfer() { stops += 1 }
    }

    private object Ignored : NikonNative.MediaTransferListener {
        override fun onStarted(totalBytes: Long) = Unit
        override fun onChunk(offset: Long, bytes: ByteArray) = true
        override fun onCompleted(totalBytes: Long) = Unit
        override fun onStopped(cachedBytes: Long) = Unit
        override fun onFailed(message: String) = Unit
    }

    private fun clip(handle: Long, size: Long) = NikonMediaClipRecord(handle = handle, storageId = 1, sizeBytes = size,
        captureDate = "20261211T100000", pixelWidth = 6_048, pixelHeight = 3_402, filename = "C$handle.MOV",
        contentKind = NikonMediaContentKind.PLAYABLE_PROXY, stillPhoto = null)

    @Test fun aFinishedDownloadCountsTheBytesSinceItsResumePoint() {
        val clock = Clock()
        val speed = LinkReadSpeed { clock.now }
        speed.bind(owner = 7L, overUsb = false)
        val listener = speed.measuring(Ignored, resumeOffset = 10_000_000L)
        clock.now += 2_000_000_000L
        listener.onCompleted(30_000_000L)
        assertEquals("10 MB/s · Fast Wi-Fi", speed.readout.value)
        speed.bind(owner = 8L, overUsb = false)
        assertNull(speed.readout.value, "another session starts over")
    }

    @Test fun theProbeReadsTheSharedLengthAndRefusesTheRest() = runBlocking {
        val clock = Clock()
        val bridge = SimulatedBridge(clock, chunkNanos = 100_000_000L, chunk = 4 shl 20)
        val result = probeLinkSpeed(bridge, handle = 3, objectBytes = 90_000_000L, overUsb = true) { clock.now }
        assertEquals(LinkSpeedProbeResult.Measured(16L * (4 shl 20), 1.6), result)
        assertEquals(0, bridge.stops, "a refused chunk already ended the transfer")
    }

    @Test fun theProbeStopsAtTheTimeLimitOnASlowLink() = runBlocking {
        val clock = Clock()
        val bridge = SimulatedBridge(clock, chunkNanos = 1_000_000_000L)
        val result = probeLinkSpeed(bridge, handle = 3, objectBytes = 90_000_000L, overUsb = false) { clock.now }
        assertEquals(LinkSpeedProbeResult.Measured(6L shl 20, 6.0), result)
    }

    @Test fun aTestReportsTheSharedStatusWhenItCannotMeasure() = runBlocking {
        val clock = Clock()
        val speed = LinkReadSpeed { clock.now }
        fun target(vararg sizes: Long) = LinkSpeedTestTarget(1L, overUsb = false) {
            sizes.mapIndexed { index, size -> clip(index.toLong() + 1, size) }
        }
        val bridge = SimulatedBridge(clock, chunkNanos = 100_000_000L)
        assertEquals(MediaLinkSpeedTest.NEEDS_LISTING, runLinkSpeedTest(target(), speed, bridge) { clock.now })
        assertEquals(MediaLinkSpeedTest.NEEDS_LARGER_CLIP,
            runLinkSpeedTest(target(1_000_000L), speed, bridge) { clock.now })
        assertEquals(MediaLinkSpeedTest.READ_FAILED, runLinkSpeedTest(target(90_000_000L), speed,
            SimulatedBridge(clock, 1L, failure = "A camera-media transfer is already active.")) { clock.now })
        assertNull(speed.readout.value)
        assertNull(runLinkSpeedTest(target(2_000_000L, 90_000_000L), speed, bridge) { clock.now })
        assertEquals("10 MB/s · Fast Wi-Fi", speed.readout.value)
    }
}
