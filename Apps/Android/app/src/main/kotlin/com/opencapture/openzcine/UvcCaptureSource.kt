package com.opencapture.openzcine

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.DataSpace
import android.os.Build
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ExperimentalLensFacing
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.opencapture.opencine.nikon.CameraIdentity
import com.opencapture.opencine.nikon.CameraRecordingException
import com.opencapture.opencine.nikon.CameraRecordingState
import com.opencapture.opencine.nikon.CameraSession
import com.opencapture.opencine.nikon.CameraSessionState
import com.opencapture.opencine.nikon.LiveFrame
import com.opencapture.opencine.nikon.LiveFrameSource
import com.opencapture.openzcine.bridge.SwiftCore
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "UvcCapture"
private const val FIRST_FRAME_TIMEOUT_MS = 10_000L

@androidx.annotation.OptIn(ExperimentalLensFacing::class)
private fun externalCameraSelector(): CameraSelector =
    CameraSelector.Builder().requireLensFacing(CameraSelector.LENS_FACING_EXTERNAL).build()

private fun Context.canCapture(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

private suspend fun cameraProvider(context: Context): ProcessCameraProvider =
    suspendCancellableCoroutine { continuation ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                if (continuation.isActive) {
                    runCatching { future.get() }.fold(continuation::resume, continuation::resumeWithException)
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

/** Enumerate USB video devices only after the HDMI wizard has camera permission. */
suspend fun hasExternalUvcCamera(context: Context): Boolean = try {
    context.canCapture() && cameraProvider(context).hasCamera(externalCameraSelector())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    false
}

internal enum class CaptureStatus { IDLE, BINDING, AWAITING_FRAME, READY, FAILED }

internal class CaptureBinding {
    val ready = CompletableDeferred<Boolean>()
}

/** A picture-only session. Only the current binding can grant or revoke readiness. */
internal class CaptureOnlyCameraSession(displayName: String) : CameraSession {
    private val identity = CameraIdentity(name = displayName, model = displayName, serialNumber = "")
    private val mutableState = MutableStateFlow<CameraSessionState>(CameraSessionState.Disconnected)
    private val mutableStatus = MutableStateFlow(CaptureStatus.IDLE)
    private var current: CaptureBinding? = null

    val status = mutableStatus.asStateFlow()
    override val state = mutableState.asStateFlow()
    override val recordingState = MutableStateFlow(CameraRecordingState.STANDBY).asStateFlow()

    fun beginBinding(permitted: Boolean): CaptureBinding? {
        retire(if (permitted) CaptureStatus.BINDING else CaptureStatus.FAILED)
        if (!permitted) return null
        mutableState.value = CameraSessionState.Connecting
        return CaptureBinding().also { current = it }
    }

    fun bound(binding: CaptureBinding) {
        if (current === binding && status.value == CaptureStatus.BINDING) {
            mutableStatus.value = CaptureStatus.AWAITING_FRAME
        }
    }

    fun firstFrame(binding: CaptureBinding): Boolean {
        if (current !== binding || status.value != CaptureStatus.AWAITING_FRAME) return false
        mutableState.value = CameraSessionState.Connected(identity)
        mutableStatus.value = CaptureStatus.READY
        binding.ready.complete(true)
        return true
    }

    fun fail(binding: CaptureBinding) {
        if (current === binding) retire(CaptureStatus.FAILED)
    }

    fun unbind(binding: CaptureBinding) {
        if (current === binding) retire(CaptureStatus.IDLE)
    }

    private fun retire(status: CaptureStatus) {
        val previous = current
        current = null
        mutableStatus.value = status
        mutableState.value = CameraSessionState.Disconnected
        previous?.ready?.complete(false)
    }

    override suspend fun connect() = Unit

    override suspend fun setRecording(recording: Boolean) {
        throw CameraRecordingException.Unsupported
    }

    override suspend fun disconnect() = retire(CaptureStatus.IDLE)
}

/** The retained source owns exactly one lifecycle binding. All binding changes run on main. */
internal class UvcFrameSource(
    private val context: Context,
    val session: CaptureOnlyCameraSession,
) : LiveFrameSource {
    private val frameSink = MutableSharedFlow<LiveFrame>(
        // The wizard hands off after the first frame. Keep that lease for the monitor.
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val frames: Flow<LiveFrame> = frameSink
    private var active: Attempt? = null

    /** Wait for real pixels on initial selection and on every change of activity owner. */
    suspend fun start(owner: LifecycleOwner): Boolean {
        val previous = active
        if (previous?.owner === owner && context.canCapture() && previous.isBound() &&
            session.status.value == CaptureStatus.READY
        ) return true
        close()
        val binding = session.beginBinding(context.canCapture()) ?: return false
        val attempt = Attempt(owner, binding)
        active = attempt
        var ready = false
        try {
            ready = withTimeoutOrNull(FIRST_FRAME_TIMEOUT_MS) {
                val provider = cameraProvider(context)
                if (active !== attempt || owner.lifecycle.currentState == Lifecycle.State.DESTROYED) {
                    return@withTimeoutOrNull false
                }
                attempt.bind(provider)
                binding.ready.await() && active === attempt && attempt.isBound()
            } == true
            return ready
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Cannot bind external camera", error)
            return false
        } finally {
            if (!ready) attempt.finish(failed = true)
        }
    }

    fun close() {
        active?.finish(failed = false)
    }

    private inner class Attempt(val owner: LifecycleOwner, val binding: CaptureBinding) :
        DefaultLifecycleObserver, Observer<CameraState> {
        private val executor = Executors.newSingleThreadExecutor()
        private val main = ContextCompat.getMainExecutor(context)
        private val decoder = CaptureDecoder()
        private var provider: ProcessCameraProvider? = null
        private var analysis: ImageAnalysis? = null
        private var cameraState: LiveData<CameraState>? = null
        @Volatile private var closed = false

        fun isBound(): Boolean = analysis?.let { provider?.isBound(it) } == true

        fun bind(cameras: ProcessCameraProvider) {
            val useCase = ImageAnalysis.Builder()
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(
                    ResolutionSelector.Builder().setResolutionStrategy(
                        ResolutionStrategy(
                            Size(1920, 1080),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        )
                    ).build()
                ).build()
            provider = cameras
            analysis = useCase
            owner.lifecycle.addObserver(this)
            useCase.setAnalyzer(executor, ::analyze)
            val camera = cameras.bindToLifecycle(owner, externalCameraSelector(), useCase)
            session.bound(binding)
            cameraState = camera.cameraInfo.cameraState
            cameraState?.observe(owner, this)
        }

        private fun analyze(image: ImageProxy) {
            try {
                if (closed) return
                val frame = decoder.frame(image) ?: return
                if (closed) return
                frameSink.tryEmit(frame)
                if (!binding.ready.isCompleted) main.execute { session.firstFrame(binding) }
            } catch (error: Exception) {
                Log.w(TAG, "Cannot decode external camera image", error)
                main.execute { finish(failed = true) }
            } finally {
                image.close()
            }
        }

        override fun onChanged(value: CameraState) {
            if (value.error != null) finish(failed = true)
        }

        override fun onDestroy(owner: LifecycleOwner) = finish(failed = false)

        fun finish(failed: Boolean) {
            if (active !== this) return
            active = null
            closed = true
            owner.lifecycle.removeObserver(this)
            cameraState?.removeObserver(this)
            // The credential scanner may own a different use case in the same activity.
            analysis?.let {
                it.clearAnalyzer()
                provider?.unbind(it)
            }
            decoder.pool.retire()
            executor.shutdown()
            if (failed) session.fail(binding) else session.unbind(binding)
        }
    }
}

/** Serialized on the analyzer thread. Re-resolve the matrix only when the input format changes. */
private class CaptureDecoder {
    val pool = CapturePixelPool()
    private var lastFrameNanos = 0L
    private var smoothedFps: Double? = null
    private var height = 0
    private var dataSpace = 0
    private var converter: Yuv420Converter? = null

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    fun frame(image: ImageProxy): CaptureFrame? {
        val space = if (Build.VERSION.SDK_INT >= 33) image.image?.dataSpace ?: 0 else 0
        if (converter == null || height != image.height || dataSpace != space) {
            converter = converter(image.height, space)
            height = image.height
            dataSpace = space
        }
        val planes = image.planes
        val pixels = pool.write(image.width, image.height) {
            checkNotNull(converter).convert(image.width, image.height,
                planes[0].yuv(), planes[1].yuv(), planes[2].yuv(), it)
        } ?: return null
        val now = System.nanoTime()
        if (lastFrameNanos != 0L) {
            val instant = 1_000_000_000.0 / (now - lastFrameNanos).coerceAtLeast(1L)
            smoothedFps = smoothedFps?.let { it * 0.9 + instant * 0.1 } ?: instant
        }
        lastFrameNanos = now
        return CaptureFrame(now, pixels, smoothedFps)
    }

    private fun ImageProxy.PlaneProxy.yuv() = YuvPlane(buffer, rowStride, pixelStride)

    private fun converter(height: Int, space: Int): Yuv420Converter {
        check(SwiftCore.isAvailable)
        val standard = if (Build.VERSION.SDK_INT >= 33) {
            when (DataSpace.getStandard(space)) {
                DataSpace.STANDARD_BT709 -> 2
                DataSpace.STANDARD_BT2020 -> 3
                DataSpace.STANDARD_BT601_525, DataSpace.STANDARD_BT601_625,
                DataSpace.STANDARD_BT601_525_UNADJUSTED, DataSpace.STANDARD_BT601_625_UNADJUSTED -> 1
                else -> 0
            }
        } else 0
        // Untagged HDMI video and pre-33 images use video range.
        val full = Build.VERSION.SDK_INT >= 33 && DataSpace.getRange(space) == DataSpace.RANGE_FULL
        return Yuv420Converter(SwiftCore.captureColorCoefficients(height, standard, full))
    }
}
