package dev.cameramatch.vision

import android.os.SystemClock
import dev.cameramatch.camera.CameraFrame
import dev.cameramatch.camera.CameraTimestampDomain
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor

enum class YoloBackend { CPU, GPU, NNAPI }

/**
 * Parallel YOLO26n-seg LiteRT backend for side-by-side device benchmarking against [YolactModel].
 *
 * Implements [FrameObserver] and emits identical [LocalObservation] and [VisionTiming] records.
 * Weights are NOT bundled in the repo or production APK (Ultralytics YOLO26 exports carry AGPL-3.0
 * licensing terms). Callers pass an external local `.tflite` file for debug/evaluation runs only.
 */
class YoloSegModel private constructor(
    private val interpreter: Interpreter,
    private val gpu: GpuDelegate?,
    val backend: String,
    val inputWidth: Int,
    val inputHeight: Int,
    private val inputType: DataType,
    private val inputScale: Float,
    private val inputZero: Int,
    private val predIndex: Int,
    private val predType: DataType,
    private val predScale: Float,
    private val predZero: Int,
    private val anchors: Int,
    private val protoIndex: Int,
    private val protoType: DataType,
    private val protoScale: Float,
    private val protoZero: Int,
    private val maskWidth: Int,
    private val maskHeight: Int,
    private val protoNchw: Boolean,
    private val allowNativePacking: Boolean,
) : FrameObserver {
    val inputSize = "${inputWidth}x${inputHeight}"

    private val pixelCount = inputWidth * inputHeight
    private val bgrScratch = allocate(pixelCount * 3)
    private val bgrBytes = ByteArray(pixelCount * 3)
    private val inputBuffer = allocate(pixelCount * 3 * typeBytes(inputType))
    private val floatInputView = if (inputType == DataType.FLOAT32) inputBuffer.asFloatBuffer() else null
    private val floatScratch = if (inputType == DataType.FLOAT32) FloatArray(pixelCount * 3) else null
    private val quantScratch = if (inputType == DataType.INT8 || inputType == DataType.UINT8) ByteArray(pixelCount * 3) else null
    private val predCount = YoloSegDecoder.PredictionChannels * anchors
    private val predBuffer = allocate(predCount * typeBytes(predType))
    private val protoCount = maskWidth * maskHeight * YoloSegDecoder.Coefficients
    private val protoBuffer = allocate(protoCount * typeBytes(protoType))
    private val predFloats = FloatArray(predCount)
    private val protoFloats = FloatArray(protoCount)
    private val inputs = arrayOf<Any>(inputBuffer)
    private val outputs = mutableMapOf<Int, Any>(predIndex to predBuffer, protoIndex to protoBuffer)
    private val matrixValues = FloatArray(9)
    private val identityLookup = ByteArray(256) { it.toByte() }
    private val packer = YuvPacker(inputWidth, identityLookup, inputHeight)
    private val floatLookup = FloatArray(256) { it / 255f }
    private val int8Lookup = if (inputType == DataType.INT8) {
        ByteArray(256) { ((it / 255f) / inputScale + inputZero).toInt().coerceIn(-128, 127).toByte() }
    } else null
    private val uint8Lookup = if (inputType == DataType.UINT8) {
        ByteArray(256) { ((it / 255f) / inputScale + inputZero).toInt().coerceIn(0, 255).toByte() }
    } else null
    private var usedNativePacking = false

    override fun observe(frame: CameraFrame, mode: ObservationMode): LocalObservation? {
        val preview = frame.preview ?: return null
        if (frame.planes.size < 3 || frame.crop.width <= 0 || frame.crop.height <= 0) return null
        val startedAt = SystemClock.elapsedRealtimeNanos()
        val modelToAnalysis = prepareInput(frame)
        val analysisToMask = modelToAnalysis.inverse()?.then(
            PixelTransform(maskWidth.toDouble() / inputWidth, 0.0, 0.0, 0.0, maskHeight.toDouble() / inputHeight, 0.0),
        ) ?: return null
        preview.analysisToPreview.getValues(matrixValues)
        val analysisToPreview = PixelTransform(
            matrixValues[0].toDouble(), matrixValues[1].toDouble(), matrixValues[2].toDouble(),
            matrixValues[3].toDouble(), matrixValues[4].toDouble(), matrixValues[5].toDouble(),
        )
        val previewToMask = analysisToPreview.inverse()?.then(analysisToMask) ?: return null

        val inferenceStart = SystemClock.elapsedRealtimeNanos()
        predBuffer.rewind()
        protoBuffer.rewind()
        interpreter.runForMultipleInputsOutputs(inputs, outputs)
        val inferenceEnd = SystemClock.elapsedRealtimeNanos()

        readToFloat(predBuffer, predType, predScale, predZero, predFloats, predCount)
        readToFloat(protoBuffer, protoType, protoScale, protoZero, protoFloats, protoCount)
        val decoded = YoloSegDecoder.decode(
            predictions = predFloats,
            anchors = anchors,
            prototypes = protoFloats,
            maskWidth = maskWidth,
            maskHeight = maskHeight,
            protoNchw = protoNchw,
            inputWidth = inputWidth,
            inputHeight = inputHeight,
        )
        val decodedAt = SystemClock.elapsedRealtimeNanos()

        val features = if (mode == ObservationMode.GROUP) decoded.masks.map { mask ->
            torsoFeature(mask) { mx, my ->
                val ix = ((mx + 0.5) * inputWidth / maskWidth).toInt()
                val iy = ((my + 0.5) * inputHeight / maskHeight).toInt()
                if (ix !in 0 until inputWidth || iy !in 0 until inputHeight) return@torsoFeature null
                val sx = floor(modelToAnalysis.xx * (ix + 0.5) + modelToAnalysis.xy * (iy + 0.5) + modelToAnalysis.offsetX).toInt()
                val sy = floor(modelToAnalysis.yx * (ix + 0.5) + modelToAnalysis.yy * (iy + 0.5) + modelToAnalysis.offsetY).toInt()
                if (sx !in frame.crop.left until frame.crop.right || sy !in frame.crop.top until frame.crop.bottom) {
                    return@torsoFeature null
                }
                val offset = (iy * inputWidth + ix) * 3
                val b = bgrBytes[offset].toInt() and 0xff
                val g = bgrBytes[offset + 1].toInt() and 0xff
                val r = bgrBytes[offset + 2].toInt() and 0xff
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
        val scale = minOf(inputWidth.toDouble() / rotatedWidth, inputHeight.toDouble() / rotatedHeight)
        val padX = (inputWidth - rotatedWidth * scale) / 2
        val padY = (inputHeight - rotatedHeight * scale) / 2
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
        // Reuse the direct-buffer YuvPacker (BGR output), then swap to RGB for YOLO input.
        usedNativePacking = packer.pack(
            crop, transform,
            YuvPacker.Plane(luma.buffer, luma.rowStride, luma.pixelStride),
            YuvPacker.Plane(cb.buffer, cb.rowStride, cb.pixelStride),
            YuvPacker.Plane(cr.buffer, cr.rowStride, cr.pixelStride),
            bgrScratch,
            useNative = allowNativePacking && NativeYuv.available,
        )
        bgrScratch.rewind()
        bgrScratch.get(bgrBytes)
        inputBuffer.clear()
        val count = pixelCount * 3
        when (inputType) {
            DataType.FLOAT32 -> {
                val dst = floatScratch!!
                val lut = floatLookup
                var i = 0
                while (i < count) {
                    dst[i] = lut[bgrBytes[i + 2].toInt() and 0xff]
                    dst[i + 1] = lut[bgrBytes[i + 1].toInt() and 0xff]
                    dst[i + 2] = lut[bgrBytes[i].toInt() and 0xff]
                    i += 3
                }
                floatInputView!!.apply {
                    clear()
                    put(dst)
                    rewind()
                }
            }
            DataType.INT8 -> {
                val dst = quantScratch!!
                val lut = int8Lookup!!
                var i = 0
                while (i < count) {
                    dst[i] = lut[bgrBytes[i + 2].toInt() and 0xff]
                    dst[i + 1] = lut[bgrBytes[i + 1].toInt() and 0xff]
                    dst[i + 2] = lut[bgrBytes[i].toInt() and 0xff]
                    i += 3
                }
                inputBuffer.put(dst)
            }
            DataType.UINT8 -> {
                val dst = quantScratch!!
                val lut = uint8Lookup!!
                var i = 0
                while (i < count) {
                    dst[i] = lut[bgrBytes[i + 2].toInt() and 0xff]
                    dst[i + 1] = lut[bgrBytes[i + 1].toInt() and 0xff]
                    dst[i + 2] = lut[bgrBytes[i].toInt() and 0xff]
                    i += 3
                }
                inputBuffer.put(dst)
            }
            else -> error("Unsupported YOLO input type: $inputType")
        }
        inputBuffer.rewind()
        return transform
    }

    override fun close() {
        try {
            interpreter.close()
        } finally {
            gpu?.close()
        }
    }

    companion object {
        private fun allocate(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())

        private fun typeBytes(type: DataType): Int = when (type) {
            DataType.FLOAT32 -> Float.SIZE_BYTES
            DataType.INT8, DataType.UINT8 -> 1
            else -> error("Unsupported YOLO tensor type: $type")
        }

        private fun readToFloat(
            buffer: ByteBuffer,
            type: DataType,
            scale: Float,
            zero: Int,
            dst: FloatArray,
            count: Int,
        ) {
            buffer.rewind()
            when (type) {
                DataType.FLOAT32 -> buffer.asFloatBuffer().get(dst, 0, count)
                DataType.INT8 -> for (i in 0 until count) dst[i] = (buffer.get().toInt() - zero) * scale
                DataType.UINT8 -> for (i in 0 until count) dst[i] = ((buffer.get().toInt() and 0xff) - zero) * scale
                else -> error("Unsupported YOLO output type: $type")
            }
        }

        /** Open an external debug/evaluation `.tflite` export on the single-threaded vision worker. */
        fun openFile(
            file: File,
            requestedBackend: YoloBackend = YoloBackend.CPU,
            threads: Int = 2,
            allowNativePacking: Boolean = true,
        ): YoloSegModel {
            require(file.exists() && file.isFile) { "YOLO model file not found: ${file.absolutePath}" }
            return openBytes(file.readBytes(), requestedBackend, threads, allowNativePacking)
        }

        fun openBytes(
            bytes: ByteArray,
            requestedBackend: YoloBackend = YoloBackend.CPU,
            threads: Int = 2,
            allowNativePacking: Boolean = true,
        ): YoloSegModel {
            val model = allocate(bytes.size).apply { put(bytes); rewind() }
            if (requestedBackend == YoloBackend.NNAPI) {
                try {
                    return warm(model, gpu = null, useNnApi = true, threads = maxOf(threads, 4), allowNativePacking)
                } catch (_: RuntimeException) {
                    model.rewind()
                } catch (_: LinkageError) {
                    model.rewind()
                }
            }
            if (requestedBackend == YoloBackend.GPU || requestedBackend == YoloBackend.NNAPI) {
                try {
                    return warm(model, GpuDelegate(), useNnApi = false, threads = maxOf(threads, 4), allowNativePacking)
                } catch (_: RuntimeException) {
                    model.rewind()
                } catch (_: LinkageError) {
                    model.rewind()
                }
            }
            return warm(model, gpu = null, useNnApi = false, threads = threads.coerceAtLeast(1), allowNativePacking)
        }

        private fun warm(
            model: ByteBuffer,
            gpu: GpuDelegate?,
            useNnApi: Boolean,
            threads: Int,
            allowNativePacking: Boolean,
        ): YoloSegModel {
            var runtime: Interpreter? = null
            try {
                val options = Interpreter.Options().setNumThreads(threads).setUseXNNPACK(true)
                if (useNnApi) options.setUseNNAPI(true)
                if (gpu != null) options.addDelegate(gpu)
                runtime = Interpreter(model, options)

                require(runtime.inputTensorCount == 1) { "Expected 1 input tensor, got ${runtime.inputTensorCount}" }
                val inputTensor = runtime.getInputTensor(0)
                val inShape = inputTensor.shape()
                require(inShape.size == 4 && inShape[0] == 1 && inShape[3] == 3) {
                    "Expected NHWC [1, H, W, 3] input tensor, got ${inShape.contentToString()}"
                }

                require(runtime.outputTensorCount == 2) { "Expected 2 output tensors, got ${runtime.outputTensorCount}" }
                val t0 = runtime.getOutputTensor(0)
                val t1 = runtime.getOutputTensor(1)
                val (predIndex, predTensor, protoIndex, protoTensor) = when {
                    t0.shape().size == 3 && t1.shape().size == 4 -> Quad(0, t0, 1, t1)
                    t1.shape().size == 3 && t0.shape().size == 4 -> Quad(1, t1, 0, t0)
                    else -> error("Expected [1, 116, N] predictions and [1, Hm, Wm, 32] prototypes")
                }
                val predShape = predTensor.shape()
                require(predShape[0] == 1 && predShape[1] == YoloSegDecoder.PredictionChannels && predShape[2] > 0) {
                    "Unexpected YOLO prediction shape: ${predShape.contentToString()}"
                }
                val protoShape = protoTensor.shape()
                val protoNchw = when {
                    protoShape[0] == 1 && protoShape[3] == YoloSegDecoder.Coefficients -> false
                    protoShape[0] == 1 && protoShape[1] == YoloSegDecoder.Coefficients -> true
                    else -> error("Unexpected YOLO prototype shape: ${protoShape.contentToString()}")
                }
                val maskHeight = if (protoNchw) protoShape[2] else protoShape[1]
                val maskWidth = if (protoNchw) protoShape[3] else protoShape[2]

                val inQuant = inputTensor.quantizationParams()
                val predQuant = predTensor.quantizationParams()
                val protoQuant = protoTensor.quantizationParams()
                val backend = when {
                    useNnApi -> "NNAPI"
                    gpu != null -> "GPU"
                    else -> "CPU"
                }
                return YoloSegModel(
                    interpreter = runtime,
                    gpu = gpu,
                    backend = backend,
                    inputWidth = inShape[2],
                    inputHeight = inShape[1],
                    inputType = inputTensor.dataType(),
                    inputScale = if (inQuant.scale > 0f) inQuant.scale else 1f,
                    inputZero = inQuant.zeroPoint,
                    predIndex = predIndex,
                    predType = predTensor.dataType(),
                    predScale = if (predQuant.scale > 0f) predQuant.scale else 1f,
                    predZero = predQuant.zeroPoint,
                    anchors = predShape[2],
                    protoIndex = protoIndex,
                    protoType = protoTensor.dataType(),
                    protoScale = if (protoQuant.scale > 0f) protoQuant.scale else 1f,
                    protoZero = protoQuant.zeroPoint,
                    maskWidth = maskWidth,
                    maskHeight = maskHeight,
                    protoNchw = protoNchw,
                    allowNativePacking = allowNativePacking,
                ).apply {
                    inputBuffer.clear()
                    while (inputBuffer.hasRemaining()) inputBuffer.put(0)
                    inputBuffer.rewind()
                    predBuffer.rewind()
                    protoBuffer.rewind()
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

        private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
    }
}
