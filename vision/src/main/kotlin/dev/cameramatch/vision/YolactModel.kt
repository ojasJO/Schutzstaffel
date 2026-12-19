package dev.cameramatch.vision

import android.content.res.AssetManager
import android.os.Build
import android.os.SystemClock
import dev.cameramatch.camera.CameraCrop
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

interface FrameObserver : AutoCloseable {
    /** Runs synchronously while the camera frame lease is valid. */
    fun observe(frame: CameraFrame): LocalObservation?
}

class YolactModel private constructor(
    private val interpreter: Interpreter,
    private val gpu: GpuDelegate?,
) : FrameObserver {
    val backend = if (gpu == null) "CPU" else "GPU"
    private val input = allocate(InputSide * InputSide * 3)
    private val boxes = allocate(Anchors * 4 * Float.SIZE_BYTES)
    private val scores = allocate(Classes * Anchors * Float.SIZE_BYTES)
    private val prototypes = allocate(MaskSide * MaskSide * Coefficients * Float.SIZE_BYTES)
    private val coefficients = allocate(Anchors * Coefficients * Float.SIZE_BYTES)
    private val boxValues = boxes.asFloatBuffer()
    private val scoreValues = scores.asFloatBuffer()
    private val prototypeValues = prototypes.asFloatBuffer()
    private val coefficientValues = coefficients.asFloatBuffer()
    private val outputs = mutableMapOf<Int, Any>(0 to boxes, 1 to scores, 2 to prototypes, 3 to coefficients)
    private val inputScale = interpreter.getInputTensor(0).quantizationParams().scale
    private val inputZero = interpreter.getInputTensor(0).quantizationParams().zeroPoint
    private val quantized = YolactDecoder.quantizedLookup(inputScale, inputZero)
    // Keep letterbox pixels across frames. Bulk upload avoids three direct-buffer calls per pixel.
    private val packed = ByteArray(input.capacity())
    private var previousTransform: PixelTransform? = null
    private var previousCrop: CameraCrop? = null
    private val pixels = IntArray(InputSide * InputSide)
    private val sourceXs = IntArray(pixels.size)
    private val sourceYs = IntArray(pixels.size)
    private var samples = 0
    private val planeBytes = Array(3) { ByteArray(0) }

    init {
        require(interpreter.inputTensorCount == 1 && interpreter.outputTensorCount == 4)
        requireTensor(0, DataType.INT8, intArrayOf(1, InputSide, InputSide, 3), input = true)
        require(inputScale.isFinite() && inputScale > 0f && inputZero in -128..127)
        requireTensor(0, DataType.FLOAT32, intArrayOf(1, Anchors, 4))
        requireTensor(1, DataType.FLOAT32, intArrayOf(1, Classes, Anchors))
        requireTensor(2, DataType.FLOAT32, intArrayOf(1, MaskSide, MaskSide, Coefficients))
        requireTensor(3, DataType.FLOAT32, intArrayOf(1, Anchors, Coefficients))
    }

    private fun requireTensor(index: Int, type: DataType, shape: IntArray, input: Boolean = false) {
        val tensor = if (input) interpreter.getInputTensor(index) else interpreter.getOutputTensor(index)
        require(tensor.dataType() == type && tensor.shape().contentEquals(shape)) {
            "Unexpected camera model tensor contract at index $index"
        }
    }

    @Synchronized
    override fun observe(frame: CameraFrame): LocalObservation? {
        val preview = frame.preview ?: return null
        val matrix = FloatArray(9)
        preview.analysisToPreview.getValues(matrix)
        if (matrix[6] != 0f || matrix[7] != 0f || matrix[8] != 1f) return null
        val previewToAnalysis = PixelTransform(
            matrix[0].toDouble(), matrix[1].toDouble(), matrix[2].toDouble(),
            matrix[3].toDouble(), matrix[4].toDouble(), matrix[5].toDouble(),
        ).inverse() ?: return null
        val modelToAnalysis = prepareInput(frame)
        val analysisToModel = modelToAnalysis.inverse() ?: return null
        val scale = MaskSide.toDouble() / InputSide
        val previewToMask = previewToAnalysis.then(analysisToModel)
            .then(PixelTransform(scale, 0.0, 0.0, 0.0, scale, 0.0))
        val inferenceStart = SystemClock.elapsedRealtimeNanos()
        outputs.values.forEach { (it as ByteBuffer).rewind() }
        interpreter.runForMultipleInputsOutputs(arrayOf(input), outputs)
        val inferenceEnd = SystemClock.elapsedRealtimeNanos()
        val decoded = YolactDecoder.decode(boxValues, scoreValues, prototypeValues, coefficientValues)
        val features = decoded.masks.map { mask ->
            torsoFeature(mask) { mx, my ->
                val ix = ((mx + 0.5) * InputSide / MaskSide).toInt()
                val iy = ((my + 0.5) * InputSide / MaskSide).toInt()
                if (ix !in 0 until InputSide || iy !in 0 until InputSide) return@torsoFeature null
                val sx = floor(modelToAnalysis.xx * (ix + 0.5) + modelToAnalysis.xy * (iy + 0.5) + modelToAnalysis.offsetX).toInt()
                val sy = floor(modelToAnalysis.yx * (ix + 0.5) + modelToAnalysis.yy * (iy + 0.5) + modelToAnalysis.offsetY).toInt()
                if (sx !in frame.crop.left until frame.crop.right || sy !in frame.crop.top until frame.crop.bottom) {
                    return@torsoFeature null
                }
                val offset = (iy * InputSide + ix) * 3
                val b = (((input.get(offset).toInt() - inputZero) * inputScale)).toInt().coerceIn(0, 255)
                val g = (((input.get(offset + 1).toInt() - inputZero) * inputScale)).toInt().coerceIn(0, 255)
                val r = (((input.get(offset + 2).toInt() - inputZero) * inputScale)).toInt().coerceIn(0, 255)
                (r shl 16) or (g shl 8) or b
            }
        }
        val sceneTime = if (frame.timestampDomain == CameraTimestampDomain.REALTIME) {
            frame.capturedAtNanos
        } else {
            frame.arrivedAtNanos
        }
        return LocalObservation(
            frame.id, sceneTime, SystemClock.elapsedRealtimeNanos(), inferenceEnd - inferenceStart,
            preview.generation, preview.width, preview.height,
            "${frame.crop.width}×${frame.crop.height} · ${frame.rotationDegrees}°",
            previewToMask, decoded.masks, decoded.crowded, features,
        )
    }

    private fun prepareInput(frame: CameraFrame): PixelTransform {
        val crop = frame.crop
        val rotation = frame.rotationDegrees
        val rotatedWidth = if (rotation % 180 == 0) crop.width else crop.height
        val rotatedHeight = if (rotation % 180 == 0) crop.height else crop.width
        val scale = minOf(InputSide.toDouble() / rotatedWidth, InputSide.toDouble() / rotatedHeight)
        val padX = (InputSide - rotatedWidth * scale) / 2
        val padY = (InputSide - rotatedHeight * scale) / 2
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
        if (previousTransform != transform || previousCrop != crop) rebuildSamples(transform, crop)
        // Copy each plane within the frame lease. No direct-buffer calls in the pixel loop.
        for (i in 0..2) {
            val buffer = frame.planes[i].buffer.duplicate()
            buffer.rewind()
            if (planeBytes[i].size != buffer.limit()) planeBytes[i] = ByteArray(buffer.limit())
            buffer.get(planeBytes[i])
        }
        val (yBytes, uBytes, vBytes) = planeBytes
        for (i in 0 until samples) {
            val sx = sourceXs[i]
            val sy = sourceYs[i]
            val offset = pixels[i]
            val yy = (yBytes[sy * luma.rowStride + sx * luma.pixelStride].toInt() and 255) - 16
            val u = (uBytes[(sy / 2) * cb.rowStride + (sx / 2) * cb.pixelStride].toInt() and 255) - 128
            val v = (vBytes[(sy / 2) * cr.rowStride + (sx / 2) * cr.pixelStride].toInt() and 255) - 128
            // Limited-range BT.601 in the pinned model's BGR channel order.
            val l = 298 * yy.coerceAtLeast(0)
            packed[offset] = quantized[((l + 516 * u + 128) shr 8).coerceIn(0, 255)]
            packed[offset + 1] = quantized[((l - 100 * u - 208 * v + 128) shr 8).coerceIn(0, 255)]
            packed[offset + 2] = quantized[((l + 409 * v + 128) shr 8).coerceIn(0, 255)]
        }
        input.clear()
        input.put(packed)
        input.rewind()
        return transform
    }

    private fun rebuildSamples(transform: PixelTransform, crop: CameraCrop) {
        packed.fill(quantized[114])
        samples = 0
        var offset = 0
        for (y in 0 until InputSide) {
            var sourceX = transform.xx * 0.5 + transform.xy * (y + 0.5) + transform.offsetX
            var sourceY = transform.yx * 0.5 + transform.yy * (y + 0.5) + transform.offsetY
            for (x in 0 until InputSide) {
                val sx = floor(sourceX).toInt()
                val sy = floor(sourceY).toInt()
                if (sx in crop.left until crop.right && sy in crop.top until crop.bottom) {
                    pixels[samples] = offset
                    sourceXs[samples] = sx
                    sourceYs[samples] = sy
                    samples++
                }
                offset += 3
                sourceX += transform.xx
                sourceY += transform.yx
            }
        }
        previousTransform = transform
        previousCrop = crop
    }

    @Synchronized
    override fun close() {
        try {
            interpreter.close()
        } finally {
            gpu?.close()
        }
    }

    companion object {
        private const val ModelPath = "models/yolact-edge.tflite"
        private const val ModelDigest = "da7fa76f1b4a510581b9c7e99217f2fb751dd2c99cc540e2831d63cd02a123e4"
        private const val ModelBytes = 8_752_416
        private const val InputSide = YolactDecoder.InputSide
        private const val MaskSide = YolactDecoder.MaskSide
        private const val Anchors = YolactDecoder.Anchors
        private const val Classes = YolactDecoder.Classes
        private const val Coefficients = YolactDecoder.Coefficients

        private fun allocate(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())

        /** Open, observe and close on the same single-threaded worker. */
        fun open(assets: AssetManager): YolactModel {
            val manifest = Properties().apply {
                assets.open("models/yolact-edge.properties").use { load(it) }
            }
            require(manifest.getProperty("sha256") == ModelDigest && manifest.getProperty("bytes") == ModelBytes.toString())
            val bytes = assets.open(ModelPath).use { it.readBytes() }
            require(bytes.size == ModelBytes)
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            require(digest == ModelDigest) { "Camera model checksum mismatch" }
            val model = allocate(bytes.size).apply { put(bytes); rewind() }
            // Only opt in the device profile measured against the desktop reference.
            if (Build.MODEL == "SM-M556B" && Build.VERSION.SDK_INT == 36) {
                try {
                    return warm(model, GpuDelegate())
                } catch (_: RuntimeException) {
                    model.rewind()
                } catch (_: LinkageError) {
                    model.rewind()
                }
            }
            return warm(model, null)
        }

        private fun warm(model: ByteBuffer, gpu: GpuDelegate?): YolactModel {
            var runtime: Interpreter? = null
            try {
                val options = Interpreter.Options().setNumThreads(if (gpu == null) 2 else 4).setUseXNNPACK(true)
                if (gpu != null) options.addDelegate(gpu)
                runtime = Interpreter(model, options)
                return YolactModel(runtime, gpu).apply {
                    repeat(input.capacity()) { input.put(quantized[114]) }
                    input.rewind()
                    interpreter.runForMultipleInputsOutputs(arrayOf(input), outputs)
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
