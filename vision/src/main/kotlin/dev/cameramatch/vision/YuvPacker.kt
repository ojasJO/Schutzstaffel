package dev.cameramatch.vision

import dev.cameramatch.camera.CameraCrop
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor

/** Reuses the sampling map across frames with the same crop, transform and plane strides. */
internal class YuvPacker(private val width: Int, private val lookup: ByteArray, private val height: Int = width) {
    private val indexes = IntArray(width * height * 4)
    private var nativeIndexes: ByteBuffer? = null
    private val nativeLookup = ByteBuffer.allocateDirect(256).apply { put(lookup); rewind() }
    private val packed = ByteArray(width * height * 3)
    private val planeBytes = Array(3) { ByteArray(0) }
    private var lastLayout: Layout? = null
    private var count = 0
    private val maximum = IntArray(3)

    data class Plane(val bytes: ByteBuffer, val rowStride: Int, val pixelStride: Int)

    private data class Layout(
        val transform: PixelTransform,
        val crop: CameraCrop,
        val yRow: Int, val yPixel: Int,
        val uRow: Int, val uPixel: Int,
        val vRow: Int, val vPixel: Int,
    )

    fun pack(
        crop: CameraCrop,
        transform: PixelTransform,
        y: Plane, u: Plane, v: Plane,
        output: ByteBuffer,
        useNative: Boolean = NativeYuv.available,
    ): Boolean {
        val layout = Layout(transform, crop, y.rowStride, y.pixelStride, u.rowStride, u.pixelStride, v.rowStride, v.pixelStride)
        if (lastLayout != layout) {
            rebuild(layout)
            lastLayout = layout
        }
        require(
            maximum[0] < y.bytes.limit() &&
                maximum[1] < u.bytes.limit() &&
                maximum[2] < v.bytes.limit(),
        ) { "Incomplete YUV camera planes" }
        require(output.capacity() == packed.size) { "Unexpected model input size" }
        output.clear()
        if (useNative && output.isDirect &&
            isFullDirectBuffer(y.bytes) &&
            isFullDirectBuffer(u.bytes) &&
            isFullDirectBuffer(v.bytes)
        ) {
            val map = nativeIndexes ?: ByteBuffer.allocateDirect(count * Int.SIZE_BYTES).order(ByteOrder.nativeOrder())
                .also { it.asIntBuffer().put(indexes, 0, count); nativeIndexes = it }
            if (NativeYuv.pack(map, count / 4, y.bytes, u.bytes, v.bytes, nativeLookup, lookup[114], output)) return true
        }
        val ys = copyPlane(0, y.bytes)
        val us = copyPlane(1, u.bytes)
        val vs = copyPlane(2, v.bytes)
        for (i in 0 until count step 4) {
            val offset = indexes[i]
            val l = 298 * ((ys[indexes[i + 1]].toInt() and 255) - 16).coerceAtLeast(0)
            val cb = (us[indexes[i + 2]].toInt() and 255) - 128
            val cr = (vs[indexes[i + 3]].toInt() and 255) - 128
            packed[offset] = lookup[((l + 516 * cb + 128) shr 8).coerceIn(0, 255)]
            packed[offset + 1] = lookup[((l - 100 * cb - 208 * cr + 128) shr 8).coerceIn(0, 255)]
            packed[offset + 2] = lookup[((l + 409 * cr + 128) shr 8).coerceIn(0, 255)]
        }
        output.put(packed)
        output.rewind()
        return false
    }

    private fun isFullDirectBuffer(buffer: ByteBuffer): Boolean =
        buffer.isDirect && buffer.position() == 0 && buffer.limit() == buffer.capacity()

    private fun copyPlane(index: Int, source: ByteBuffer): ByteArray {
        val bytes = source.duplicate().apply { rewind() }
        if (planeBytes[index].size != bytes.limit()) planeBytes[index] = ByteArray(bytes.limit())
        bytes.get(planeBytes[index])
        return planeBytes[index]
    }

    private fun rebuild(layout: Layout) {
        val (transform, crop) = layout
        require(crop.left >= 0 && crop.top >= 0 && crop.width > 0 && crop.height > 0)
        require(listOf(layout.yRow, layout.yPixel, layout.uRow, layout.uPixel, layout.vRow, layout.vPixel).all { it > 0 })
        nativeIndexes = null
        maximum.fill(-1)
        packed.fill(lookup[114])
        count = 0
        for (y in 0 until height) {
            var sourceX = transform.xx * 0.5 + transform.xy * (y + 0.5) + transform.offsetX
            var sourceY = transform.yx * 0.5 + transform.yy * (y + 0.5) + transform.offsetY
            for (x in 0 until width) {
                val sx = floor(sourceX).toInt()
                val sy = floor(sourceY).toInt()
                if (sx in crop.left until crop.right && sy in crop.top until crop.bottom) {
                    val yi = byteIndex(sx, sy, layout.yRow, layout.yPixel)
                    val ui = byteIndex(sx / 2, sy / 2, layout.uRow, layout.uPixel)
                    val vi = byteIndex(sx / 2, sy / 2, layout.vRow, layout.vPixel)
                    maximum[0] = maxOf(maximum[0], yi)
                    maximum[1] = maxOf(maximum[1], ui)
                    maximum[2] = maxOf(maximum[2], vi)
                    indexes[count++] = (y * width + x) * 3
                    indexes[count++] = yi
                    indexes[count++] = ui
                    indexes[count++] = vi
                }
                sourceX += transform.xx
                sourceY += transform.yx
            }
        }
    }

    private fun byteIndex(x: Int, y: Int, row: Int, pixel: Int): Int =
        Math.toIntExact(y.toLong() * row + x.toLong() * pixel)
}

internal object NativeYuv {
    val available = try {
        System.loadLibrary("camera_match_yuv")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    @JvmStatic external fun pack(
        indexes: ByteBuffer, samples: Int, y: ByteBuffer, u: ByteBuffer, v: ByteBuffer,
        lookup: ByteBuffer, padding: Byte, output: ByteBuffer,
    ): Boolean
}
