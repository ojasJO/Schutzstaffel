package dev.cameramatch.camera

import android.graphics.Matrix
import java.nio.ByteBuffer

data class CameraCrop(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

enum class CameraTimestampDomain { REALTIME, UNKNOWN }

class CameraPlane internal constructor(
    val buffer: ByteBuffer,
    val rowStride: Int,
    val pixelStride: Int,
)

class CameraPreviewTransform internal constructor(
    val width: Int,
    val height: Int,
    val generation: Long,
    val analysisToPreview: Matrix,
)

/**
 * A YUV_420_888 image lease valid only during the frame callback. Plane memory is
 * read-only and may be reused as soon as the callback returns. Copy data needed
 * outside that callback into owned storage.
 */
class CameraFrame internal constructor(
    val id: Long,
    val width: Int,
    val height: Int,
    val crop: CameraCrop,
    val rotationDegrees: Int,
    val arrivedAtNanos: Long,
    val capturedAtNanos: Long,
    val timestampDomain: CameraTimestampDomain,
    val planes: List<CameraPlane>,
    val preview: CameraPreviewTransform?,
)

sealed interface CameraStatus {
    data object Starting : CameraStatus
    data object Streaming : CameraStatus
    data class Failed(val reason: String) : CameraStatus
}
