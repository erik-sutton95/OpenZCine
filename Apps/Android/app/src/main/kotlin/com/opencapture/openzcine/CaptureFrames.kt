package com.opencapture.openzcine

import android.graphics.Bitmap
import com.opencapture.opencine.nikon.LiveFrame
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** The Nikon boundary also carries header-only frames. Those have no picture payload. */
internal sealed interface FramePixels {
    class Jpeg(val bytes: ByteArray) : FramePixels

    /** A revocable view. The array can only be used inside [read]. */
    class Decoded internal constructor(
        val width: Int,
        val height: Int,
        private val slot: CapturePixelPool.Slot,
        private val version: Long,
    ) : FramePixels {
        fun <T> read(consume: (IntArray) -> T): T? = slot.read(version, consume)
    }
}

/** Adapt the pinned LiveFrame contract here. A decoded capture never carries a JPEG. */
internal class CaptureFrame(timestamp: Long, val pixels: FramePixels.Decoded, fps: Double?) :
    LiveFrame(timestampNanos = timestamp, jpegData = NO_JPEG, measuredFramesPerSecond = fps) {
    private companion object {
        val NO_JPEG = ByteArray(0)
    }
}

internal fun LiveFrame.picture(): FramePixels? = when {
    this is CaptureFrame -> pixels
    jpegData.isNotEmpty() -> FramePixels.Jpeg(jpegData)
    else -> null
}

/** Single analyzer writer. Readers pin a slot only while copying or sampling. A late
 * collector drops an expired frame, and the analyzer drops input if every slot is busy. */
internal class CapturePixelPool(capacity: Int = 3) {
    private val slots = Array(capacity) { Slot() }
    private var next = 0

    fun write(width: Int, height: Int, fill: (IntArray) -> Unit): FramePixels.Decoded? {
        repeat(slots.size) {
            val slot = slots[next]
            next = (next + 1) % slots.size
            slot.write(width, height, fill)?.let { return it }
        }
        return null
    }

    fun retire() = slots.forEach { it.retire() }

    internal class Slot {
        private var pixels = IntArray(0)
        private var version = 0L
        private var readers = 0
        private var retired = false

        fun write(width: Int, height: Int, fill: (IntArray) -> Unit): FramePixels.Decoded? {
            val current = synchronized(this) {
                if (retired || readers != 0) return null
                ++version
            }
            if (pixels.size != width * height) pixels = IntArray(width * height)
            fill(pixels)
            return FramePixels.Decoded(width, height, this, current)
        }

        fun <T> read(expected: Long, consume: (IntArray) -> T): T? {
            synchronized(this) {
                if (retired || version != expected) return null
                readers++
            }
            return try {
                consume(pixels)
            } finally {
                synchronized(this) { readers-- }
            }
        }

        @Synchronized fun retire() {
            retired = true
        }
    }
}

/** One bitmap ring per consumer, independent of the camera's writable buffers. */
internal class CaptureBitmapRing(depth: Int = 3) {
    private val slots = arrayOfNulls<Bitmap>(depth)
    private var index = 0

    fun copy(frame: FramePixels.Decoded): Bitmap? = frame.read { pixels ->
        val bitmap = slots[index]?.takeIf { it.width == frame.width && it.height == frame.height }
            ?: Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888).also { slots[index] = it }
        index = (index + 1) % slots.size
        bitmap.setPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
        bitmap
    }
}

/** A single relay collector reuses both its copy and the compressor's output stream. */
internal class CaptureJpegEncoder {
    private val bitmap = CaptureBitmapRing(depth = 1)
    private val output = ByteArrayOutputStream()

    fun encode(frame: FramePixels.Decoded): ByteArray? {
        val image = bitmap.copy(frame) ?: return null
        output.reset()
        return if (image.compress(Bitmap.CompressFormat.JPEG, 90, output)) output.toByteArray() else null
    }
}

internal fun LiveFrame.relayJpeg(hasWatchers: Boolean, encode: (FramePixels.Decoded) -> ByteArray?): ByteArray? =
    when (val input = picture()) {
        is FramePixels.Jpeg -> input.bytes
        is FramePixels.Decoded -> if (hasWatchers) encode(input)?.takeIf { it.isNotEmpty() } else null
        null -> null
    }

/** Each plane has its own offset, row padding, and sampling stride, including shared UV buffers. */
internal class YuvPlane(buffer: ByteBuffer, private val rowStride: Int, val pixelStride: Int) {
    private val data = buffer.duplicate()
    private val base = buffer.position()

    fun copyRow(row: Int, count: Int, output: ByteArray) {
        data.position(base + row * rowStride)
        data.get(output, 0, (count - 1) * pixelStride + 1)
    }
}

/** Applies Swift's Q14 matrix directly into compact ARGB storage without a padded bitmap. */
internal class Yuv420Converter(weights: IntArray) {
    private val offset = weights[0]
    private val scale = weights[1]
    private val red = weights[2]
    private val greenU = weights[3]
    private val greenV = weights[4]
    private val blue = weights[5]
    private var luma = ByteArray(0)
    private var cb = ByteArray(0)
    private var cr = ByteArray(0)

    fun convert(width: Int, height: Int, y: YuvPlane, u: YuvPlane, v: YuvPlane, pixels: IntArray) {
        val chromaWidth = (width + 1) / 2
        if (luma.size < width * y.pixelStride) luma = ByteArray(width * y.pixelStride)
        if (cb.size < chromaWidth * u.pixelStride) cb = ByteArray(chromaWidth * u.pixelStride)
        if (cr.size < chromaWidth * v.pixelStride) cr = ByteArray(chromaWidth * v.pixelStride)
        var dest = 0
        for (row in 0 until height) {
            y.copyRow(row, width, luma)
            if (row % 2 == 0) {
                u.copyRow(row / 2, chromaWidth, cb)
                v.copyRow(row / 2, chromaWidth, cr)
            }
            for (column in 0 until chromaWidth) {
                val du = (cb[column * u.pixelStride].toInt() and 255) - 128
                val dv = (cr[column * v.pixelStride].toInt() and 255) - 128
                val r = red * dv
                val g = greenU * du + greenV * dv
                val b = blue * du
                val x = column * 2
                pixels[dest++] = argb(x * y.pixelStride, r, g, b)
                if (x + 1 < width) pixels[dest++] = argb((x + 1) * y.pixelStride, r, g, b)
            }
        }
    }

    private fun argb(index: Int, r: Int, g: Int, b: Int): Int {
        val y = ((luma[index].toInt() and 255) - offset) * scale + 8192
        return (255 shl 24) or (channel(y + r) shl 16) or (channel(y + g) shl 8) or channel(y + b)
    }

    private fun channel(value: Int): Int = (value shr 14).coerceIn(0, 255)
}
