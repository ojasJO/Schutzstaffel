package dev.cameramatch.vision

import java.nio.ByteBuffer

internal object NativeNcnn {
    val available: Boolean = try {
        System.loadLibrary("camera_match_ncnn")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    external fun nativeCreate(paramBytes: ByteArray, binBytes: ByteArray, threads: Int): Long

    external fun nativeRun(
        handle: Long,
        bgrDirectBuffer: ByteBuffer,
        width: Int,
        height: Int,
        outPred: FloatArray,
        outProto: FloatArray,
    ): Boolean

    external fun nativeDestroy(handle: Long)
}
