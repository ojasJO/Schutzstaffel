package dev.cameramatch.vision

import android.content.res.AssetManager
import android.os.Build
import android.os.SystemClock
import dev.cameramatch.camera.CameraFrame
import dev.cameramatch.camera.CameraTimestampDomain
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Properties
import kotlin.math.ceil
import kotlin.math.floor

enum class ObservationMode { DIAGNOSTIC, DUEL, GROUP }

interface FrameObserver : AutoCloseable {
    /** Runs synchronously while the camera frame lease is valid. */
    fun observe(frame: CameraFrame, mode: ObservationMode = ObservationMode.DIAGNOSTIC): LocalObservation?
}

class YolactModel private constructor(
    private val interpreter: Interpreter,
    private val gpu: GpuDelegate?,
    val backend: String,
    private val allowNativePacking: Boolean,
    private val geometry: YolactGeometry,
) : FrameObserver {
    val inputSize = "${geometry.width}x${geometry.height}"
    private val input = allocate(geometry.width * geometry.height * 3)
    private val boxes = allocate(geometry.anchors * 4 * Float.SIZE_BYTES)
    private val scores = allocate(Classes * geometry.anchors * Float.SIZE_BYTES)
    private val prototypes = allocate(geometry.maskWidth * geometry.maskHeight * Coefficients * Float.SIZE_BYTES)
    private val coefficients = allocate(geometry.anchors * Coefficients * Float.SIZE_BYTES)
    private val boxValues = boxes.asFloatBuffer()
    private val scoreValues = scores.asFloatBuffer()
    private val scoreScratch = FloatArray(Classes * geometry.anchors)
    private val prototypeValues = prototypes.asFloatBuffer()
    private val coefficientValues = coefficients.asFloatBuffer()
    private val inputs = arrayOf<Any>(input)
    private val matrixValues = FloatArray(9)
    private val outputs = mutableMapOf<Int, Any>(0 to boxes, 1 to scores, 2 to prototypes, 3 to coefficients)
    private val inputScale = interpreter.getInputTensor(0).quantizationParams().scale
    private val inputZero = interpreter.getInputTensor(0).quantizationParams().zeroPoint
    private val quantized = YolactDecoder.quantizedLookup(inputScale, inputZero)
    private val packer = YuvPacker(geometry.width, quantized, geometry.height)
    private var usedNativePacking = false
    private var closed = false

    init {
        require(interpreter.inputTensorCount == 1 && interpreter.outputTensorCount == 4)
        requireTensor(0, DataType.INT8, intArrayOf(1, geometry.height, geometry.width, 3), input = true)
        require(inputScale.isFinite() && inputScale > 0f && inputZero in -128..127)
        requireTensor(0, DataType.FLOAT32, intArrayOf(1, geometry.anchors, 4))
        requireTensor(1, DataType.FLOAT32, intArrayOf(1, Classes, geometry.anchors))
        requireTensor(2, DataType.FLOAT32, intArrayOf(1, geometry.maskHeight, geometry.maskWidth, Coefficients))
        requireTensor(3, DataType.FLOAT32, intArrayOf(1, geometry.anchors, Coefficients))
    }

    private fun requireTensor(index: Int, type: DataType, shape: IntArray, input: Boolean = false) {
        val tensor = if (input) interpreter.getInputTensor(index) else interpreter.getOutputTensor(index)
        require(tensor.dataType() == type && tensor.shape().contentEquals(shape)) {
            "Unexpected camera model tensor contract at index $index"
        }
    }

    @Synchronized
    override fun observe(frame: CameraFrame, mode: ObservationMode): LocalObservation? {
        if (closed) return null
        val startedAt = SystemClock.elapsedRealtimeNanos()
        val preview = frame.preview ?: return null
        preview.analysisToPreview.getValues(matrixValues)
        if (matrixValues[6] != 0f || matrixValues[7] != 0f || matrixValues[8] != 1f) return null
        val previewToAnalysis = PixelTransform(
            matrixValues[0].toDouble(), matrixValues[1].toDouble(), matrixValues[2].toDouble(),
            matrixValues[3].toDouble(), matrixValues[4].toDouble(), matrixValues[5].toDouble(),
        ).inverse() ?: return null
        val modelToAnalysis = prepareInput(frame)
        val analysisToModel = modelToAnalysis.inverse() ?: return null
        val previewToMask = previewToAnalysis.then(analysisToModel).then(
            PixelTransform(
                geometry.maskWidth.toDouble() / geometry.width, 0.0, 0.0,
                0.0, geometry.maskHeight.toDouble() / geometry.height, 0.0,
            ),
        )
        val inferenceStart = SystemClock.elapsedRealtimeNanos()
        outputs.values.forEach { (it as ByteBuffer).rewind() }
        interpreter.runForMultipleInputsOutputs(inputs, outputs)
        val inferenceEnd = SystemClock.elapsedRealtimeNanos()
        val decoded = YolactDecoder.decode(
            boxValues, scoreValues, prototypeValues, coefficientValues,
            geometry = geometry,
            duelOnly = mode == ObservationMode.DUEL,
            scoreBuffer = scoreScratch,
        )
        val decodedAt = SystemClock.elapsedRealtimeNanos()
        val features = if (mode == ObservationMode.GROUP) decoded.masks.map { mask ->
            torsoFeature(mask) { mx, my ->
                val ix = ((mx + 0.5) * geometry.width / geometry.maskWidth).toInt()
                val iy = ((my + 0.5) * geometry.height / geometry.maskHeight).toInt()
                if (ix !in 0 until geometry.width || iy !in 0 until geometry.height) return@torsoFeature null
                val sx = floor(modelToAnalysis.xx * (ix + 0.5) + modelToAnalysis.xy * (iy + 0.5) + modelToAnalysis.offsetX).toInt()
                val sy = floor(modelToAnalysis.yx * (ix + 0.5) + modelToAnalysis.yy * (iy + 0.5) + modelToAnalysis.offsetY).toInt()
                if (sx !in frame.crop.left until frame.crop.right || sy !in frame.crop.top until frame.crop.bottom) {
                    return@torsoFeature null
                }
                val offset = (iy * geometry.width + ix) * 3
                val b = (((input.get(offset).toInt() - inputZero) * inputScale)).toInt().coerceIn(0, 255)
                val g = (((input.get(offset + 1).toInt() - inputZero) * inputScale)).toInt().coerceIn(0, 255)
                val r = (((input.get(offset + 2).toInt() - inputZero) * inputScale)).toInt().coerceIn(0, 255)
                (r shl 16) or (g shl 8) or b
            }
        } else emptyList()
        val sceneTime = if (frame.timestampDomain == CameraTimestampDomain.REALTIME) {
            frame.capturedAtNanos
        } else {
            frame.arrivedAtNanos
        }
        val completedAt = SystemClock.elapsedRealtimeNanos()
        return LocalObservation(
            frame.id, sceneTime, completedAt, inferenceEnd - inferenceStart,
            preview.generation, preview.width, preview.height,
            "${frame.crop.width}×${frame.crop.height} · ${frame.rotationDegrees}°",
            previewToMask, decoded.masks, decoded.crowded, features,
            VisionTiming(
                startedAt - sceneTime, inferenceStart - startedAt, decodedAt - inferenceEnd,
                completedAt - decodedAt, usedNativePacking, frame.timestampDomain == CameraTimestampDomain.REALTIME,
            ),
        )
    }

    private fun prepareInput(frame: CameraFrame): PixelTransform {
        val crop = frame.crop
        val rotation = frame.rotationDegrees
        val rotatedWidth = if (rotation % 180 == 0) crop.width else crop.height
        val rotatedHeight = if (rotation % 180 == 0) crop.height else crop.width
        val scale = minOf(geometry.width.toDouble() / rotatedWidth, geometry.height.toDouble() / rotatedHeight)
        val padX = (geometry.width - rotatedWidth * scale) / 2
        val padY = (geometry.height - rotatedHeight * scale) / 2
        val modelToRotated = PixelTransform(1 / scale, 0.0, -padX / scale, 0.0, 1 / scale, -padY / scale)
        val rotatedToAnalysis = when (rotation) {
            0 -> PixelTransform(1.0, 0.0, crop.left.toDouble(), 0.0, 1.0, crop.top.toDouble())
            90 -> PixelTransform(0.0, 1.0, crop.left.toDouble(), -1.0, 0.0, crop.bottom.toDouble())
            180 -> PixelTransform(-1.0, 0.0, crop.right.toDouble(), 0.0, -1.0, crop.bottom.toDouble())
            270 -> PixelTransform(0.0, -1.0, crop.right.toDouble(), 1.0, 0.0, crop.top.toDouble())
            else -> error("Unexpected camera rotation")
        }
        val transform = modelToRotated.then(rotatedToAnalysis)
        val (luma, cb, cr) = frame.planes
        usedNativePacking = packer.pack(
            crop, transform,
            YuvPacker.Plane(luma.buffer, luma.rowStride, luma.pixelStride),
            YuvPacker.Plane(cb.buffer, cb.rowStride, cb.pixelStride),
            YuvPacker.Plane(cr.buffer, cr.rowStride, cr.pixelStride),
            input,
            useNative = allowNativePacking && NativeYuv.available,
        )
        return transform
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            interpreter.close()
        } finally {
            gpu?.close()
        }
    }

    companion object {
        private val NnApiQualifiedModels = emptySet<String>()
        private val GpuQualifiedModels = setOf("SM-M556B", "CPH2491")
        private const val ModelPath = "models/yolact-edge.tflite"
        private const val ModelDigest = "da7fa76f1b4a510581b9c7e99217f2fb751dd2c99cc540e2831d63cd02a123e4"
        private const val ModelBytes = 8_752_416
        private const val Classes = YolactDecoder.Classes
        private const val Coefficients = YolactDecoder.Coefficients

        private fun allocate(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())

        /** Open, observe and close on the same single-threaded worker. */
        fun open(assets: AssetManager, allowNativePacking: Boolean = true): YolactModel {
            val manifest = Properties().apply {
                assets.open("models/yolact-edge.properties").use { load(it) }
            }
            require(manifest.getProperty("sha256") == ModelDigest && manifest.getProperty("bytes") == ModelBytes.toString())
            val bytes = assets.open(ModelPath).use { it.readBytes() }
            require(bytes.size == ModelBytes)
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            require(digest == ModelDigest) { "Camera model checksum mismatch" }
            return load(bytes, YolactDecoder.PinnedGeometry, allowNativePacking)
        }

        /** Opens an input size that is still being measured. Callers must restrict this to debug builds. */
        fun openCandidate(bytes: ByteArray, width: Int, height: Int, allowNativePacking: Boolean = true): YolactModel =
            load(bytes, YolactGeometry(width, height), allowNativePacking)

        private fun load(bytes: ByteArray, geometry: YolactGeometry, allowNativePacking: Boolean): YolactModel {
            val model = allocate(bytes.size).apply { put(bytes); rewind() }
            // Only opt in the device profiles measured against the desktop reference.
            if (Build.VERSION.SDK_INT == 36 && Build.MODEL in NnApiQualifiedModels) {
                try {
                    return warm(model, gpu = null, useNnApi = true, allowNativePacking, geometry)
                } catch (_: RuntimeException) {
                    model.rewind()
                } catch (_: LinkageError) {
                    model.rewind()
                }
            }
            if (Build.VERSION.SDK_INT == 36 && Build.MODEL in GpuQualifiedModels) {
                try {
                    return warm(model, GpuDelegate(), useNnApi = false, allowNativePacking, geometry)
                } catch (_: RuntimeException) {
                    model.rewind()
                } catch (_: LinkageError) {
                    model.rewind()
                }
            }
            return warm(model, gpu = null, useNnApi = false, allowNativePacking, geometry)
        }

        private fun warm(
            model: ByteBuffer,
            gpu: GpuDelegate?,
            useNnApi: Boolean,
            allowNativePacking: Boolean,
            geometry: YolactGeometry,
        ): YolactModel {
            var runtime: Interpreter? = null
            try {
                val options = Interpreter.Options()
                    .setNumThreads(if (gpu == null && !useNnApi) 2 else 4)
                    .setUseXNNPACK(true)
                if (useNnApi) options.setUseNNAPI(true)
                if (gpu != null) options.addDelegate(gpu)
                runtime = Interpreter(model, options)
                val backend = when {
                    useNnApi -> "NNAPI"
                    gpu != null -> "GPU"
                    else -> "CPU"
                }
                return YolactModel(runtime, gpu, backend, allowNativePacking, geometry).apply {
                    repeat(input.capacity()) { input.put(quantized[114]) }
                    input.rewind()
                    interpreter.runForMultipleInputsOutputs(inputs, outputs)
                }
            } catch (failure: Throwable) {
                try {
                    runtime?.close()
                } finally {
                    gpu?.close()
                }
                throw failure
            }
        }
    }
}
