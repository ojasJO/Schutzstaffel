package dev.cameramatch.transport

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Length framing for byte streams. One owner serializes writes on each output stream. */
object FrameCodec {
    const val MAX_PAYLOAD_BYTES = 16 * 1024
    private const val HEADER_BYTES = 4

    /** Returns null only if the stream ends between frames. */
    @Throws(IOException::class)
    fun read(input: InputStream): ByteArray? {
        val firstByte = input.read()
        if (firstByte == -1) return null

        val header = ByteArray(HEADER_BYTES)
        header[0] = firstByte.toByte()
        readExactly(input, header, offset = 1, part = "header")
        val length = header.fold(0) { length, byte -> (length shl 8) or (byte.toInt() and 255) }
        if (length !in 1..MAX_PAYLOAD_BYTES) {
            throw InvalidFrameException("Invalid frame length: ${Integer.toUnsignedLong(length)}")
        }
        return ByteArray(length).also { readExactly(input, it, offset = 0, part = "payload") }
    }

    /** Writes one complete frame. The caller owns flushing and transport lifecycle. */
    @Throws(IOException::class)
    fun write(output: OutputStream, payload: ByteArray) {
        val length = payload.size
        require(length in 1..MAX_PAYLOAD_BYTES) { "Invalid frame length: $length" }
        val frame = ByteArray(HEADER_BYTES + length)
        for (index in 0 until HEADER_BYTES) {
            frame[index] = (length ushr ((HEADER_BYTES - 1 - index) * Byte.SIZE_BITS)).toByte()
        }
        payload.copyInto(frame, destinationOffset = HEADER_BYTES)
        output.write(frame)
    }

    private fun readExactly(input: InputStream, bytes: ByteArray, offset: Int, part: String) {
        var position = offset
        while (position < bytes.size) {
            val count = input.read(bytes, position, bytes.size - position)
            if (count == -1) throw EOFException("Truncated frame $part")
            if (count == 0) {
                val nextByte = input.read()
                if (nextByte == -1) throw EOFException("Truncated frame $part")
                bytes[position++] = nextByte.toByte()
            } else {
                position += count
            }
        }
    }
}

class InvalidFrameException(message: String) : IOException(message)
