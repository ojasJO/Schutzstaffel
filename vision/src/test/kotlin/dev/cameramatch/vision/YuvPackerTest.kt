package dev.cameramatch.vision

import dev.cameramatch.camera.CameraCrop
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

class YuvPackerTest {
    @Test
    fun kotlinPackingRespectsRotationChromaStridesAndPadding() {
        val lookup = YolactDecoder.quantizedLookup(1f, -128)
        val packer = YuvPacker(3, lookup)
        fun plane(row: Int, stride: Int, vararg values: Int) =
            YuvPacker.Plane(ByteBuffer.wrap(values.map(Int::toByte).toByteArray()), row, stride)
        val y = plane(4, 1, 16, 235, 0, 0, 76, 128, 0, 0)
        val u = plane(2, 2, 128, 242)
        val v = plane(2, 2, 128, 32)
        val rotate = PixelTransform(0.0, -1.0, 2.0, 1.0, 0.0, 0.0)
        val output = ByteBuffer.allocate(27)
        assertFalse(packer.pack(CameraCrop(0, 0, 2, 2), rotate, y, u, v, output, useNative = false))
        // Rotated source luma 235,128 / 16,76. Row and column three use gray 114.
        val expected = intArrayOf(255, 130, 114, 0, 70, 114, 114, 114, 114)
        assertArrayEquals(expected.flatMap { value -> List(3) { lookup[value] } }.toByteArray(), output.array())
    }

    @Test
    fun wideInputKeepsItsRowStride() {
        val lookup = YolactDecoder.quantizedLookup(1f, -128)
        val gray = YuvPacker.Plane(ByteBuffer.wrap(ByteArray(1) { 128.toByte() }), 1, 1)
        val y = YuvPacker.Plane(ByteBuffer.wrap(byteArrayOf(16, 235.toByte())), 2, 1)
        val output = ByteBuffer.allocate(4 * 2 * 3)
        val identity = PixelTransform(1.0, 0.0, 0.0, 0.0, 1.0, 0.0)
        YuvPacker(4, lookup, 2).pack(CameraCrop(0, 0, 2, 1), identity, y, gray, gray, output, useNative = false)
        val expected = intArrayOf(0, 255, 114, 114, 114, 114, 114, 114)
        assertArrayEquals(expected.flatMap { value -> List(3) { lookup[value] } }.toByteArray(), output.array())
    }

    @Test
    fun nativeAndKotlinMatchAcrossLayoutsWhenHostLibraryIsAvailable() {
        Assume.assumeTrue("Host JNI library unavailable", NativeYuv.available)
        val result = YuvPackingBenchmark.run()
        assertTrue(result, "parity_cases=8" in result)
        println(result)
    }
}
