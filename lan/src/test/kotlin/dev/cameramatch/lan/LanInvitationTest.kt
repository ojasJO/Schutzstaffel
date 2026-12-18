package dev.cameramatch.lan

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer

class LanInvitationTest {
    @Test
    fun roundTripsNumericIpv4AndUnscopedIpv6() {
        for (host in listOf("192.168.4.1", "fe80::1234", "fd00::2")) {
            val invite = invitation(host)
            val copy = LanInvitation.parse(invite.encode())
            assertNotNull(copy)
            assertEquals(host, copy?.host)
            assertEquals(invite.encode(), copy?.encode())
            assertFalse(invite.toString().contains(invite.token))
        }
    }

    @Test
    fun rejectsMalformedAndUnverifiedInvitations() {
        val uri = invitation().encode()
        assertNull(LanInvitation.parse(uri.replace("192.168.4.1", "example.com")))
        assertNull(LanInvitation.parse(uri.replace("192.168.4.1", "192.168.4.999")))
        assertNull(LanInvitation.parse(uri.replace("pin=", "pin=broken")))
        assertNull(LanInvitation.parse(uri + "&pin=another"))
        assertNull(LanInvitation.parse(uri.replace("v=1", "v=2")))
        assertNull(LanInvitation.parse(uri.replace(":4097", ":0")))
    }

    @Test
    fun readsQrFromPaddedStridedLuminanceWithoutChangingBufferPosition() {
        val text = invitation().encode()
        val qr = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 320, 320)
        val pixelStride = 2
        val rowStride = qr.width * pixelStride + 12
        val buffer = ByteBuffer.allocate(5 + rowStride * qr.height)
        buffer.position(5)
        for (y in 0 until qr.height) {
            for (x in 0 until qr.width) {
                buffer.put(5 + y * rowStride + x * pixelStride, if (qr[x, y]) 0 else 0xff.toByte())
            }
        }
        assertEquals(text, LanQr.decode(buffer.asReadOnlyBuffer(), qr.width, qr.height, rowStride, pixelStride)?.encode())
        assertEquals(5, buffer.position())
        assertNull(LanQr.decode(buffer, qr.width, qr.height + 1, rowStride, pixelStride))
    }

    private fun invitation(host: String = "192.168.4.1"): LanInvitation =
        LanInvitation(host, 4097, "room_13", "invite_secret", "cafe".repeat(16), 1_900_000_000)
}
