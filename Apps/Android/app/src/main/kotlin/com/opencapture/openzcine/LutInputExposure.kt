package com.opencapture.openzcine

import com.opencapture.opencine.media.LiveColorScience
import com.opencapture.opencine.media.MonitorLUTCube
import com.opencapture.opencine.media.MonitorLUTExposureCompensation
import com.opencapture.opencine.media.MonitorTransfer
import kotlin.math.pow

/**
 * Match Exposure (S02-015, #448): remaps the cube's inputs so a pulled log code lands where the
 * cube expects nominal exposure, the twin of Swift `CubeLUT.compensatingExposure`. The pull is in
 * [transfer]'s linear light; the shared core owns the range and the snap, and the camera EV is
 * untouched. A pull that snaps to 0 returns this cube.
 */
internal fun MonitorLUTCube.compensatingExposure(stops: Double, transfer: MonitorTransfer): MonitorLUTCube {
    val value = MonitorLUTExposureCompensation.snap(stops)
    if (value == 0.0) return this
    val gain = 2.0.pow(value)
    val n = size
    val denominator = (n - 1).toDouble()
    // The remap is per channel, so each lattice coordinate is converted once.
    val codes = FloatArray(n) { index ->
        LiveColorScience.encode(LiveColorScience.linearize(index / denominator, transfer) * gain, transfer).toFloat()
    }
    val out = ByteArray(rgba.size)
    for (g in 0 until n) for (b in 0 until n) for (r in 0 until n) {
        val (red, green, blue) = map(codes[r], codes[g], codes[b])
        val dst = (g * n * n + b * n + r) * 4
        out[dst] = MonitorLUTCube.quantizedRGBAChannel(red)
        out[dst + 1] = MonitorLUTCube.quantizedRGBAChannel(green)
        out[dst + 2] = MonitorLUTCube.quantizedRGBAChannel(blue)
        out[dst + 3] = rgba[dst + 3]
    }
    return MonitorLUTCube(n, out)
}
