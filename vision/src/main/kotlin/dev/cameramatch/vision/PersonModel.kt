package dev.cameramatch.vision

import android.content.res.AssetManager
import android.os.SystemClock
import dev.cameramatch.camera.CameraFrame
import dev.cameramatch.camera.CameraTimestampDomain
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.floor

interface FrameObserver : AutoCloseable {
    /** Runs synchronously while the camera frame lease is valid. */
    fun observe(frame: CameraFrame): LocalObservation?
}

/** Finds every person in a camera frame, with a separate mask for each. */
class PersonModel private constructor(
    private val network: PersonNetwork,
    private val allowNativePacking: Boolean,
) : FrameObserver {
    val backend = "NCNN"
    val inputSize = "${Width}x$Height"
    private val decoder = PersonDecoder(Width, Height)
    private val pixels = ByteBuffer.allocateDirect(Width * Height * 3).order(ByteOrder.nativeOrder())
    private val packer = YuvPacker(Width, ByteArray(256) { it.toByte() }, Height)
    private val matrixValues = FloatArray(9)
    private var usedNativePacking = false
    private var closed = false

    @Synchronized
    override fun observe(frame: CameraFrame): LocalObservation? {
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
        val cell = 1.0 / PersonDecoder.CellSize
        val previewToMask = previewToAnalysis.then(analysisToModel).then(PixelTransform(cell, 0.0, 0.0, 0.0, cell, 0.0))
        val inferenceStart = SystemClock.elapsedRealtimeNanos()
        network.run(pixels)
        val inferenceEnd = SystemClock.elapsedRealtimeNanos()
        val masks = decoder.decode(network.scores, network.reach, network.kernels, network.features)
        val decodedAt = SystemClock.elapsedRealtimeNanos()
        val features = masks.map { mask ->
            torsoFeature(mask) { x, y -> colorAt(x, y, modelToAnalysis, frame) }
        }
        val captureKnown = frame.timestampDomain == CameraTimestampDomain.REALTIME
        val sceneTime = if (captureKnown) frame.capturedAtNanos else frame.arrivedAtNanos
        val completedAt = SystemClock.elapsedRealtimeNanos()
        return LocalObservation(
            frame.id, sceneTime, completedAt, inferenceEnd - inferenceStart,
            preview.generation, preview.width, preview.height,
            "${frame.crop.width}×${frame.crop.height} · ${frame.rotationDegrees}°",
            previewToMask, masks, features,
            VisionTiming(
                startedAt - sceneTime, inferenceStart - startedAt, decodedAt - inferenceEnd,
                completedAt - decodedAt, usedNativePacking, captureKnown,
            ),
        )
    }

    /** The colour that the model saw at a mask cell, or null in the grey border around the camera picture. */
    private fun colorAt(maskX: Int, maskY: Int, modelToAnalysis: PixelTransform, frame: CameraFrame): Int? {
        val x = maskX * PersonDecoder.CellSize + 1
        val y = maskY * PersonDecoder.CellSize + 1
        val sourceX = floor(modelToAnalysis.xx * x + modelToAnalysis.xy * y + modelToAnalysis.offsetX).toInt()
        val sourceY = floor(modelToAnalysis.yx * x + modelToAnalysis.yy * y + modelToAnalysis.offsetY).toInt()
        if (sourceX !in frame.crop.left until frame.crop.right || sourceY !in frame.crop.top until frame.crop.bottom) return null
        val at = (y * Width + x) * 3
        return (pixels[at + 2].toInt() and 255 shl 16) or (pixels[at + 1].toInt() and 255 shl 8) or (pixels[at].toInt() and 255)
    }

    private fun prepareInput(frame: CameraFrame): PixelTransform {
        val crop = frame.crop
        val rotation = frame.rotationDegrees
        val rotatedWidth = if (rotation % 180 == 0) crop.width else crop.height
        val rotatedHeight = if (rotation % 180 == 0) crop.height else crop.width
        val scale = minOf(Width.toDouble() / rotatedWidth, Height.toDouble() / rotatedHeight)
        val padX = (Width - rotatedWidth * scale) / 2
        val padY = (Height - rotatedHeight * scale) / 2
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
            pixels,
            useNative = allowNativePacking && NativeYuv.available,
        )
        return transform
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        network.close()
    }

    companion object {
        /** Input size in pixels, close to the shape of a phone held sideways. Changing it needs a new model file. */
        internal const val Width = 512
        internal const val Height = 224
        private const val Graph = "rtmdet-ins-tiny.ncnn.param"
        private const val GraphDigest = "3b13454987423a2f7d8f3fa5f8676e8922002f9973f501e636b04c2eed60efff"
        private const val Weights = "rtmdet-ins-tiny.ncnn.bin"
        private const val WeightsDigest = "24ad63b06d38f8811856cb087dfe8a21913e4ec01adcc8e391e081c5388b036b"

        /** Open, observe and close on the same single-threaded worker. */
        fun open(assets: AssetManager, allowNativePacking: Boolean = true): PersonModel =
            PersonModel(openNetwork(assets, threads = 4), allowNativePacking)

        internal fun openNetwork(assets: AssetManager, threads: Int): PersonNetwork {
            fun read(name: String, digest: String): ByteArray {
                val bytes = assets.open("models/$name").use { it.readBytes() }
                val found = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                check(found == digest) { "Camera model checksum mismatch" }
                return bytes
            }
            return PersonNetwork(read(Graph, GraphDigest), read(Weights, WeightsDigest), Width, Height, threads)
        }
    }
}
