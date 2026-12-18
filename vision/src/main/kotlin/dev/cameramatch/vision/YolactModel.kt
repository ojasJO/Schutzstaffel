package dev.cameramatch.vision

import android.content.res.AssetManager
import android.os.SystemClock
import dev.cameramatch.camera.CameraFrame
import dev.cameramatch.camera.CameraTimestampDomain
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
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

class YolactModel private constructor(private val interpreter: Interpreter) : FrameObserver {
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
    private val quantized = ByteArray(256) { (it / inputScale + inputZero).toInt().coerceIn(-128, 127).toByte() }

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
        val candidates = people()
        val crowded = candidates.size > MaximumMasks
        val masks = candidates.take(MaximumMasks).map(::decodeMask)
        val sceneTime = if (frame.timestampDomain == CameraTimestampDomain.REALTIME) {
            frame.capturedAtNanos
        } else {
            frame.arrivedAtNanos
        }
        return LocalObservation(
            frame.id, sceneTime, SystemClock.elapsedRealtimeNanos(), inferenceEnd - inferenceStart,
            preview.generation, preview.width, preview.height,
            "${frame.crop.width}×${frame.crop.height} · ${frame.rotationDegrees}°", previewToMask, masks, crowded,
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
        input.clear()
        for (y in 0 until InputSide) {
            var sourceX = transform.xx * 0.5 + transform.xy * (y + 0.5) + transform.offsetX
            var sourceY = transform.yx * 0.5 + transform.yy * (y + 0.5) + transform.offsetY
            for (x in 0 until InputSide) {
                val sx = floor(sourceX).toInt()
                val sy = floor(sourceY).toInt()
                if (sx in crop.left until crop.right && sy in crop.top until crop.bottom) {
                    val yy = (luma.buffer.get(sy * luma.rowStride + sx * luma.pixelStride).toInt() and 255) - 16
                    val u = (cb.buffer.get((sy / 2) * cb.rowStride + (sx / 2) * cb.pixelStride).toInt() and 255) - 128
                    val v = (cr.buffer.get((sy / 2) * cr.rowStride + (sx / 2) * cr.pixelStride).toInt() and 255) - 128
                    // YUV_420_888 inputs on the reference path use limited-range BT.601.
                    val l = 298 * yy.coerceAtLeast(0)
                    input.put(quantized[((l + 516 * u + 128) shr 8).coerceIn(0, 255)])
                    input.put(quantized[((l - 100 * u - 208 * v + 128) shr 8).coerceIn(0, 255)])
                    input.put(quantized[((l + 409 * v + 128) shr 8).coerceIn(0, 255)])
                } else {
                    repeat(3) { input.put(quantized[114]) }
                }
                sourceX += transform.xx
                sourceY += transform.yx
            }
        }
        input.rewind()
        return transform
    }

    private data class Detection(
        val anchor: Int, val score: Float, val left: Float, val top: Float,
        val right: Float, val bottom: Float,
    ) {
        val area get() = (right - left) * (bottom - top)

        fun overlap(other: Detection): Float {
            val w = (minOf(right, other.right) - maxOf(left, other.left)).coerceAtLeast(0f)
            val h = (minOf(bottom, other.bottom) - maxOf(top, other.top)).coerceAtLeast(0f)
            return w * h / (area + other.area - w * h)
        }
    }

    private fun people(): List<Detection> {
        val candidates = ArrayList<Detection>()
        for (i in 0 until Anchors) {
            val score = scoreValues[i] // COCO class 0 is person.
            if (!score.isFinite() || score < 0.2f) continue
            if ((1 until Classes).any { scoreValues[it * Anchors + i] > score }) continue
            val coordinates = (0..3).map { boxValues[i * 4 + it] }
            if (coordinates.any { !it.isFinite() }) continue
            val (left, top, right, bottom) = coordinates.map { it.coerceIn(0f, 1f) }
            if (right <= left || bottom <= top) continue
            candidates.add(Detection(i, score, left, top, right, bottom))
        }
        candidates.sortByDescending(Detection::score)
        val selected = ArrayList<Detection>()
        for (candidate in candidates) {
            if (selected.none { it.overlap(candidate) > 0.5f }) selected.add(candidate)
            if (selected.size > MaximumMasks) break
        }
        return selected
    }

    private fun decodeMask(detection: Detection): PersonMask {
        val mask = BooleanArray(MaskSide * MaskSide)
        val coefficientOffset = detection.anchor * Coefficients
        val left = floor(detection.left * MaskSide).toInt()
        val right = ceil(detection.right * MaskSide).toInt()
        val top = floor(detection.top * MaskSide).toInt()
        val bottom = ceil(detection.bottom * MaskSide).toInt()
        for (y in top until bottom) for (x in left until right) {
            val pixel = y * MaskSide + x
            var logit = 0f
            for (channel in 0 until Coefficients) {
                logit += prototypeValues[pixel * Coefficients + channel] * coefficientValues[coefficientOffset + channel]
            }
            mask[pixel] = logit > 0f
        }
        return PersonMask(MaskSide, MaskSide, mask, detection.score)
    }

    @Synchronized
    override fun close() = interpreter.close()

    companion object {
        private const val ModelPath = "models/yolact-edge.tflite"
        private const val ModelDigest = "da7fa76f1b4a510581b9c7e99217f2fb751dd2c99cc540e2831d63cd02a123e4"
        private const val ModelBytes = 8_752_416
        private const val InputSide = 550
        private const val MaskSide = 138
        private const val Anchors = 19_248
        private const val Classes = 80
        private const val Coefficients = 32
        private const val MaximumMasks = 8

        private fun allocate(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())

        /** Read, verify and warm once on a worker before allowing ready. */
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
            val interpreter = Interpreter(model, Interpreter.Options().setNumThreads(2).setUseXNNPACK(true))
            try {
                return YolactModel(interpreter).apply {
                    repeat(input.capacity()) { input.put(quantized[114]) }
                    input.rewind()
                    interpreter.runForMultipleInputsOutputs(arrayOf(input), outputs)
                }
            } catch (failure: Throwable) {
                interpreter.close()
                throw failure
            }
        }
    }
}
