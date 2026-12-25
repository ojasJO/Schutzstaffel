package dev.cameramatch.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil

/**
 * Debug-only standalone Camera2 latency probe.
 *
 * Bypasses CameraX to measure `arrivedAtNanos - sensorTimestampNanos` directly
 * from `ImageReader` across configurable buffer counts and ISP modes.
 */
class Camera2LatencyProbe(
    context: Context,
    private val width: Int = 1280,
    private val height: Int = 720,
    private val maxImages: Int = 2,
    private val targetFrames: Int = 60,
    private val warmupFrames: Int = 0,
    private val noiseReductionMode: Int = CaptureRequest.NOISE_REDUCTION_MODE_FAST,
    private val edgeMode: Int = CaptureRequest.EDGE_MODE_FAST,
    private val cameraId: String? = null,
    private val onComplete: ((Summary) -> Unit)? = null,
    private val onError: ((String, Throwable?) -> Unit)? = null,
) : AutoCloseable {
    data class Summary(
        val cameraId: String,
        val width: Int,
        val height: Int,
        val maxImages: Int,
        val frames: Int,
        val warmupFrames: Int,
        val noiseReductionMode: Int,
        val edgeMode: Int,
        val timestampSource: String,
        val minUs: Long,
        val p50Us: Long,
        val p95Us: Long,
        val maxUs: Long,
        val meanUs: Long,
    )

    private val appContext = context.applicationContext
    private val closed = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val samplesUs = ArrayList<Long>(targetFrames.coerceAtLeast(1))
    private var seenWarmup = 0

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var imageReader: ImageReader? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null

    private var resolvedCameraId: String = ""
    private var timestampSource: Int = CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN
    private var appliedNoiseReductionMode: Int = noiseReductionMode
    private var appliedEdgeMode: Int = edgeMode

    init {
        require(width > 0 && height > 0) { "Resolution must be positive: ${width}x$height" }
        require(maxImages >= 1) { "maxImages must be >= 1: $maxImages" }
        require(targetFrames >= 1) { "targetFrames must be >= 1: $targetFrames" }
        require(warmupFrames >= 0) { "warmupFrames must be >= 0: $warmupFrames" }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        check(!closed.get()) { "Camera2LatencyProbe is already closed" }
        if (!started.compareAndSet(false, true)) return

        val manager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (manager == null) {
            fail("CameraManager unavailable", null)
            return
        }

        val id = try {
            resolveCameraId(manager)
        } catch (e: CameraAccessException) {
            fail("Failed to enumerate cameras", e)
            return
        }
        if (id == null) {
            fail("No suitable camera found", null)
            return
        }
        resolvedCameraId = id

        val characteristics = try {
            manager.getCameraCharacteristics(id)
        } catch (e: CameraAccessException) {
            fail("Failed to read characteristics for camera $id", e)
            return
        }

        timestampSource = characteristics.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
            ?: CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN

        val availableNr = characteristics.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
        appliedNoiseReductionMode = selectMode(
            requested = noiseReductionMode,
            available = availableNr,
            label = "NOISE_REDUCTION_MODE",
        )
        val availableEdge = characteristics.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
        appliedEdgeMode = selectMode(
            requested = edgeMode,
            available = availableEdge,
            label = "EDGE_MODE",
        )

        val probeThread = HandlerThread("Camera2Probe").also { it.start() }
        val probeHandler = Handler(probeThread.looper)
        thread = probeThread
        handler = probeHandler

        val reader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, maxImages)
        imageReader = reader
        reader.setOnImageAvailableListener({ r -> onImageAvailable(r) }, probeHandler)

        Log.i(
            TAG,
            "start camera=$id size=${width}x$height maxImages=$maxImages targetFrames=$targetFrames " +
                "warmup=$warmupFrames nr=$appliedNoiseReductionMode edge=$appliedEdgeMode " +
                "tsSource=${timestampSourceName(timestampSource)}",
        )

        try {
            manager.openCamera(id, stateCallback, probeHandler)
        } catch (e: SecurityException) {
            fail("Missing CAMERA permission", e)
        } catch (e: CameraAccessException) {
            fail("openCamera failed for $id", e)
        } catch (e: IllegalArgumentException) {
            fail("Invalid camera id $id", e)
        }
    }

    private fun onImageAvailable(reader: ImageReader) {
        if (closed.get()) return
        val image = try {
            reader.acquireLatestImage()
        } catch (e: IllegalStateException) {
            null
        } ?: return

        val arrivedAtNanos = nowNanos()
        val sensorTimestampNanos = try {
            image.timestamp
        } finally {
            image.close()
        }

        if (seenWarmup < warmupFrames) {
            seenWarmup += 1
            return
        }

        val latencyUs = (arrivedAtNanos - sensorTimestampNanos) / 1_000L
        samplesUs.add(latencyUs)

        if (samplesUs.size >= targetFrames) {
            val summary = summarize(samplesUs)
            Log.i(
                TAG,
                "result camera=${summary.cameraId} size=${summary.width}x${summary.height} " +
                    "maxImages=${summary.maxImages} frames=${summary.frames} warmup=${summary.warmupFrames} " +
                    "nr=${summary.noiseReductionMode} edge=${summary.edgeMode} tsSource=${summary.timestampSource} " +
                    "min_us=${summary.minUs} p50_us=${summary.p50Us} p95_us=${summary.p95Us} " +
                    "max_us=${summary.maxUs} mean_us=${summary.meanUs}",
            )
            val callback = onComplete
            close()
            callback?.invoke(summary)
        }
    }

    private val stateCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) {
            if (closed.get()) {
                camera.close()
                return
            }
            cameraDevice = camera
            createSession(camera)
        }

        override fun onDisconnected(camera: CameraDevice) {
            if (!closed.get()) {
                fail("Camera $resolvedCameraId disconnected", null)
            } else {
                camera.close()
            }
        }

        override fun onError(camera: CameraDevice, error: Int) {
            if (!closed.get()) {
                fail("Camera $resolvedCameraId error=$error", null)
            } else {
                camera.close()
            }
        }
    }

    private fun createSession(camera: CameraDevice) {
        val surface = imageReader?.surface
        val probeHandler = handler
        if (surface == null || probeHandler == null || closed.get()) return

        val executor = Executor { command -> probeHandler.post(command) }
        val config = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            listOf(OutputConfiguration(surface)),
            executor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (closed.get()) {
                        session.close()
                        return
                    }
                    captureSession = session
                    startRepeating(camera, session, surface)
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    fail("Capture session configure failed for $resolvedCameraId", null)
                }
            },
        )
        try {
            camera.createCaptureSession(config)
        } catch (e: CameraAccessException) {
            fail("createCaptureSession failed", e)
        } catch (e: IllegalStateException) {
            fail("Camera closed before createCaptureSession", e)
        }
    }

    private fun startRepeating(
        camera: CameraDevice,
        session: CameraCaptureSession,
        surface: android.view.Surface,
    ) {
        val probeHandler = handler ?: return
        try {
            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_CAPTURE_INTENT, CaptureRequest.CONTROL_CAPTURE_INTENT_PREVIEW)
                set(CaptureRequest.NOISE_REDUCTION_MODE, appliedNoiseReductionMode)
                set(CaptureRequest.EDGE_MODE, appliedEdgeMode)
            }.build()
            session.setRepeatingRequest(request, null, probeHandler)
        } catch (e: CameraAccessException) {
            fail("setRepeatingRequest failed", e)
        } catch (e: IllegalStateException) {
            fail("Session closed before setRepeatingRequest", e)
        }
    }

    private fun resolveCameraId(manager: CameraManager): String? {
        cameraId?.let { return it }
        val ids = manager.cameraIdList
        for (id in ids) {
            val facing = manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
            if (facing == CameraCharacteristics.LENS_FACING_BACK) return id
        }
        return ids.firstOrNull()
    }

    private fun selectMode(requested: Int, available: IntArray?, label: String): Int {
        if (available == null || available.isEmpty() || available.contains(requested)) return requested
        val fallback = available.first()
        Log.w(TAG, "$label=$requested unsupported; available=${available.contentToString()}; using $fallback")
        return fallback
    }

    private fun nowNanos(): Long =
        if (timestampSource == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME) {
            SystemClock.elapsedRealtimeNanos()
        } else {
            System.nanoTime()
        }

    private fun summarize(values: List<Long>): Summary {
        val sorted = values.toLongArray().also { it.sort() }
        val n = sorted.size
        var sum = 0L
        for (v in sorted) sum += v
        return Summary(
            cameraId = resolvedCameraId,
            width = width,
            height = height,
            maxImages = maxImages,
            frames = n,
            warmupFrames = warmupFrames,
            noiseReductionMode = appliedNoiseReductionMode,
            edgeMode = appliedEdgeMode,
            timestampSource = timestampSourceName(timestampSource),
            minUs = sorted[0],
            p50Us = percentile(sorted, 0.50),
            p95Us = percentile(sorted, 0.95),
            maxUs = sorted[n - 1],
            meanUs = sum / n,
        )
    }

    private fun percentile(sorted: LongArray, fraction: Double): Long {
        val index = (ceil(fraction * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)
        return sorted[index]
    }

    private fun fail(message: String, cause: Throwable?) {
        Log.e(TAG, message, cause)
        val callback = onError
        close()
        callback?.invoke(message, cause)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return

        val session = captureSession
        captureSession = null
        if (session != null) {
            try {
                session.stopRepeating()
            } catch (_: Exception) {
            }
            try {
                session.close()
            } catch (_: Exception) {
            }
        }

        val camera = cameraDevice
        cameraDevice = null
        if (camera != null) {
            try {
                camera.close()
            } catch (_: Exception) {
            }
        }

        val reader = imageReader
        imageReader = null
        if (reader != null) {
            try {
                reader.close()
            } catch (_: Exception) {
            }
        }

        val probeThread = thread
        thread = null
        handler = null
        if (probeThread != null) {
            probeThread.quitSafely()
        }
    }

    private fun timestampSourceName(source: Int): String = when (source) {
        CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME -> "REALTIME"
        CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN -> "UNKNOWN"
        else -> "OTHER($source)"
    }

    companion object {
        const val TAG = "Camera2Probe"
    }
}
