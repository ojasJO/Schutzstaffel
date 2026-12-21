package dev.cameramatch.vision

import dev.cameramatch.camera.CameraCrop
import java.nio.ByteBuffer
import kotlin.math.ceil

/** Deterministic, camera-free check of the same packer used in gameplay. */
object YuvPackingBenchmark {
    fun run(): String {
        check(NativeYuv.available) { "Native YUV library unavailable" }
        val side = YolactDecoder.InputSide
        val lookup = YolactDecoder.quantizedLookup(1f, -128)
        val packer = YuvPacker(side, lookup)
        val kotlin = ByteBuffer.allocateDirect(side * side * 3)
        val native = ByteBuffer.allocateDirect(kotlin.capacity())
        val crop = CameraCrop(10, 6, 630, 354)
        fun plane(row: Int, pixel: Int, height: Int, salt: Int): YuvPacker.Plane {
            val bytes = ByteBuffer.allocateDirect(row * height)
            repeat(bytes.capacity()) { bytes.put(((it * salt) xor (it / row * 13)).toByte()) }
            bytes.rewind()
            return YuvPacker.Plane(bytes.asReadOnlyBuffer(), row, pixel)
        }
        val y = plane(656, 1, 360, 37)
        val contiguousU = plane(336, 1, 180, 17)
        val contiguousV = plane(336, 1, 180, 43)
        val stridedU = plane(672, 2, 180, 17)
        val stridedV = plane(688, 2, 180, 43)
        val transform = PixelTransform(1.2, 0.0, -8.0, 0.0, 1.2, -150.0)
        val rotations = listOf(
            transform,
            PixelTransform(0.0, 1.2, -8.0, -1.2, 0.0, 510.0),
            PixelTransform(-1.2, 0.0, 648.0, 0.0, -1.2, 510.0),
            PixelTransform(0.0, -1.2, 648.0, 1.2, 0.0, -150.0),
        )
        for ((u, v) in listOf(contiguousU to contiguousV, stridedU to stridedV)) {
            for (rotation in rotations) {
                check(!packer.pack(crop, rotation, y, u, v, kotlin, useNative = false))
                check(packer.pack(crop, rotation, y, u, v, native))
                check(kotlin == native) { "Native and Kotlin tensors differ for a padded or rotated crop" }
            }
        }
        fun measure(useNative: Boolean): Long {
            val start = System.nanoTime()
            packer.pack(crop, transform, y, stridedU, stridedV, if (useNative) native else kotlin, useNative)
            return (System.nanoTime() - start) / 1_000
        }
        repeat(20) { measure(false); measure(true) }
        val kotlinTimes = LongArray(50)
        val nativeTimes = LongArray(kotlinTimes.size)
        for (i in kotlinTimes.indices) {
            if (i % 2 == 0) {
                kotlinTimes[i] = measure(false)
                nativeTimes[i] = measure(true)
            } else {
                nativeTimes[i] = measure(true)
                kotlinTimes[i] = measure(false)
            }
        }
        fun summary(name: String, times: LongArray): String {
            times.sort()
            return "${name}_p50_us=${times[times.size / 2]} ${name}_p95_us=${times[ceil(times.size * .95).toInt() - 1]}"
        }
        return "preprocess valid=true parity_cases=8 samples=50 ${summary("kotlin", kotlinTimes)} ${summary("native", nativeTimes)}"
    }
}
