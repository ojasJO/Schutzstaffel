package dev.cameramatch.vision

import android.content.res.AssetManager
import android.os.SystemClock
import dev.cameramatch.camera.CameraFrame
import dev.cameramatch.camera.CameraTimestampDomain
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Properties
import kotlin.math.floor

/**
 * On-device YOLO26n-seg 320x320 FP16 backend powered by NCNN CPU.
 *
 * Measured on OnePlus Nord 3 5G (CPH2491): ~16.1 ms p50 (4t) / ~20.6 ms p50 (2t),
 * 5.49 MB weights, exact box/score parity with ONNX/LiteRT.
 *
 * Open, observe, and close on the same single-threaded worker.
 */
class YoloNcnnModel private constructor(
    private var handle: Long,
    val backend: String,
    private val allowNativePacking: Boolean,
) : FrameObserver {
    val inputSize = "${InputSide}x${InputSide}"

    private val bgrScratch = ByteBuffer.allocateDirect(InputSide * InputSide * 3).order(ByteOrder.nativeOrder())
    private val bgrBytes = ByteArray(InputSide * InputSide * 3)
    private val predFloats = FloatArray(YoloSegDecoder.PredictionChannels * Anchors)
    private val protoFloats = FloatArray(MaskSide * MaskSide * YoloSegDecoder.Coefficients)
    private val matrixValues = FloatArray(9)
    private val identityLookup = ByteArray(256) { it.toByte() }
    private val packer = YuvPacker(InputSide, identityLookup, InputSide)

    override fun observe(frame: CameraFrame, mode: ObservationMode): LocalObservation? {
        val current = handle
        if (current == 0L) return null
        val preview = frame.preview ?: return null
        if (frame.planes.size < 3 || frame.crop.width <= 0 || frame.crop.height <= 0) return null

        val startedAt = SystemClock.elapsedRealtimeNanos()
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
        val modelToAnalysis = modelToRotated.then(rotatedToAnalysis)
        val (luma, cb, cr) = frame.planes
        val usedNativePacking = packer.pack(
            crop, modelToAnalysis,
            YuvPacker.Plane(luma.buffer, luma.rowStride, luma.pixelStride),
            YuvPacker.Plane(cb.buffer, cb.rowStride, cb.pixelStride),
            YuvPacker.Plane(cr.buffer, cr.rowStride, cr.pixelStride),
            bgrScratch,
            useNative = allowNativePacking && NativeYuv.available,
        )
        val analysisToMask = modelToAnalysis.inverse()?.then(
            PixelTransform(MaskSide.toDouble() / InputSide, 0.0, 0.0, 0.0, MaskSide.toDouble() / InputSide, 0.0),
        ) ?: return null
        preview.analysisToPreview.getValues(matrixValues)
        val analysisToPreview = PixelTransform(
            matrixValues[0].toDouble(), matrixValues[1].toDouble(), matrixValues[2].toDouble(),
            matrixValues[3].toDouble(), matrixValues[4].toDouble(), matrixValues[5].toDouble(),
        )
        val previewToMask = analysisToPreview.inverse()?.then(analysisToMask) ?: return null

        val inferenceStart = SystemClock.elapsedRealtimeNanos()
        val ok = NativeNcnn.nativeRun(current, bgrScratch, InputSide, InputSide, predFloats, protoFloats)
        val inferenceEnd = SystemClock.elapsedRealtimeNanos()
        if (!ok) return null

        val decoded = YoloSegDecoder.decode(
            predictions = predFloats,
            anchors = Anchors,
            prototypes = protoFloats,
            maskWidth = MaskSide,
            maskHeight = MaskSide,
            protoNchw = true,
            inputWidth = InputSide,
            inputHeight = InputSide,
        )
        val decodedAt = SystemClock.elapsedRealtimeNanos()

        val features = if (mode == ObservationMode.GROUP) {
            bgrScratch.rewind()
            bgrScratch.get(bgrBytes)
            decoded.masks.map { mask ->
                torsoFeature(mask) { mx, my ->
                    val ix = ((mx + 0.5) * InputSide / MaskSide).toInt()
                    val iy = ((my + 0.5) * InputSide / MaskSide).toInt()
                    if (ix !in 0 until InputSide || iy !in 0 until InputSide) return@torsoFeature null
                    val sx = floor(modelToAnalysis.xx * (ix + 0.5) + modelToAnalysis.xy * (iy + 0.5) + modelToAnalysis.offsetX).toInt()
                    val sy = floor(modelToAnalysis.yx * (ix + 0.5) + modelToAnalysis.yy * (iy + 0.5) + modelToAnalysis.offsetY).toInt()
                    if (sx !in crop.left until crop.right || sy !in crop.top until crop.bottom) {
                        return@torsoFeature null
                    }
                    val offset = (iy * InputSide + ix) * 3
                    val b = bgrBytes[offset].toInt() and 0xff
                    val g = bgrBytes[offset + 1].toInt() and 0xff
                    val r = bgrBytes[offset + 2].toInt() and 0xff
                    (r shl 16) or (g shl 8) or b
                }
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
            "${crop.width}×${crop.height} · ${rotation}°",
            previewToMask, decoded.masks, decoded.crowded, features,
            VisionTiming(
                startedAt - sceneTime, inferenceStart - startedAt, decodedAt - inferenceEnd,
                completedAt - decodedAt, usedNativePacking, frame.timestampDomain == CameraTimestampDomain.REALTIME,
            ),
        )
    }

    override fun close() {
        val current = handle
        if (current != 0L) {
            handle = 0L
            NativeNcnn.nativeDestroy(current)
        }
    }

    companion object {
        const val InputSide = 320
        private const val MaskSide = 80
        private const val Anchors = 2100
        private const val PropertiesPath = "models/yolo26n_seg_320.ncnn.properties"
        private const val ParamPath = "models/yolo26n_seg_320.ncnn.param"
        private const val BinPath = "models/yolo26n_seg_320.ncnn.bin"
        private const val ParamBytes = 31_458
        private const val ParamSha256 = "d0b9b1fc1ba440573b2d0eaea780ba647fb3bcd1ad924b3cfdc158f15c549bf6"
        private const val BinBytes = 5_490_584
        private const val BinSha256 = "043defee6c80063ef919ac4f6f9d75ffbfa62d18910e6dcb2427634e6b1e427e"

        val isAvailable: Boolean get() = NativeNcnn.available

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        fun open(
            assets: AssetManager,
            threads: Int = 4,
            allowNativePacking: Boolean = true,
        ): YoloNcnnModel {
            check(NativeNcnn.available) { "libcamera_match_ncnn.so is not built into this APK" }
            val manifest = Properties().apply { assets.open(PropertiesPath).use { load(it) } }
            require(
                manifest.getProperty("param_sha256") == ParamSha256 &&
                    manifest.getProperty("param_bytes") == ParamBytes.toString() &&
                    manifest.getProperty("bin_sha256") == BinSha256 &&
                    manifest.getProperty("bin_bytes") == BinBytes.toString(),
            ) { "NCNN model manifest mismatch" }

            val paramBytes = assets.open(ParamPath).use { it.readBytes() }
            val binBytes = assets.open(BinPath).use { it.readBytes() }
            require(paramBytes.size == ParamBytes && sha256Hex(paramBytes) == ParamSha256) {
                "NCNN param checksum mismatch"
            }
            require(binBytes.size == BinBytes && sha256Hex(binBytes) == BinSha256) {
                "NCNN bin checksum mismatch"
            }

            val handle = NativeNcnn.nativeCreate(paramBytes, binBytes, threads.coerceAtLeast(1))
            check(handle != 0L) { "Failed to initialize NCNN YOLO26n-seg model" }
            return YoloNcnnModel(handle, "NCNN-CPU${threads.coerceAtLeast(1)}", allowNativePacking)
        }
    }
}
