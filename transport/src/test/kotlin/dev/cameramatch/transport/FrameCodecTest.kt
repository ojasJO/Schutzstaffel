package dev.cameramatch.transport

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class FrameCodecTest {
    @Test
    fun framesAreBigEndianAndReadOneAtATime() {
        val output = ByteArrayOutputStream()
        FrameCodec.write(output, byteArrayOf(1, 2, 3))
        FrameCodec.write(output, byteArrayOf(4))
        assertArrayEquals(byteArrayOf(0, 0, 0, 3, 1, 2, 3, 0, 0, 0, 1, 4), output.toByteArray())

        val input = object : ByteArrayInputStream(output.toByteArray()) {
            override fun read(bytes: ByteArray, offset: Int, length: Int) =
                super.read(bytes, offset, minOf(length, 1))
        }
        assertArrayEquals(byteArrayOf(1, 2, 3), FrameCodec.read(input))
        assertArrayEquals(byteArrayOf(4), FrameCodec.read(input))
        assertNull(FrameCodec.read(input))
    }

    @Test
    fun acceptsExactlySixteenKiB() {
        val payload = ByteArray(FrameCodec.MAX_PAYLOAD_BYTES) { it.toByte() }
        val output = ByteArrayOutputStream()
        FrameCodec.write(output, payload)
        val encoded = output.toByteArray()
        assertArrayEquals(byteArrayOf(0, 0, 64, 0), encoded.copyOfRange(0, 4))
        assertArrayEquals(payload, FrameCodec.read(encoded.inputStream()))
    }

    @Test
    fun rejectsBadLengthsBeforeReadingAnyPayload() {
        listOf(
            byteArrayOf(0, 0, 0, 0),
            byteArrayOf(0, 0, 64, 1),
            byteArrayOf(-1, -1, -1, -1),
        ).forEach { header ->
            val input = (header + byteArrayOf(42)).inputStream()
            assertThrows(InvalidFrameException::class.java) { FrameCodec.read(input) }
            assertEquals(42, input.read())
        }
        assertThrows(IllegalArgumentException::class.java) {
            FrameCodec.write(ByteArrayOutputStream(), byteArrayOf())
        }
        assertThrows(IllegalArgumentException::class.java) {
            FrameCodec.write(ByteArrayOutputStream(), ByteArray(FrameCodec.MAX_PAYLOAD_BYTES + 1))
        }
    }

    @Test
    fun distinguishesHeaderAndPayloadTruncationFromCleanEof() {
        assertNull(FrameCodec.read(byteArrayOf().inputStream()))
        assertThrows(EOFException::class.java) {
            FrameCodec.read(byteArrayOf(0, 0).inputStream())
        }
        assertThrows(EOFException::class.java) {
            FrameCodec.read(byteArrayOf(0, 0, 0, 2, 1).inputStream())
        }
    }
}
