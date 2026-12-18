package dev.cameramatch.lan

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import java.nio.ByteBuffer

object LanQr {
    fun encode(invite: LanInvitation, size: Int = 384): Bitmap {
        require(size in 128..1024)
        val qr = QRCodeWriter().encode(invite.encode(), BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(qr.width * qr.height) { index ->
            if (qr[index % qr.width, index / qr.width]) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, qr.width, qr.height, Bitmap.Config.ARGB_8888)
    }

    /** Decode directly from the read-only luminance lease while the camera frame is open. */
    fun decode(luma: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int = 1): LanInvitation? {
        if (width !in 1..4096 || height !in 1..4096 || pixelStride < 1 || rowStride < 1 ||
            (width - 1L) * pixelStride >= rowStride ||
            (height - 1L) * rowStride + (width - 1L) * pixelStride >= luma.remaining()
        ) return null
        val lumaStart = luma.position()
        val pixels = ByteArray(width * height)
        if (pixelStride == 1) {
            val source = luma.duplicate()
            for (y in 0 until height) {
                source.position(lumaStart + y * rowStride)
                source.get(pixels, y * width, width)
            }
        } else {
            for (y in 0 until height) {
                val row = lumaStart + y * rowStride
                for (x in 0 until width) pixels[y * width + x] = luma.get(row + x * pixelStride)
            }
        }
        val source = PlanarYUVLuminanceSource(pixels, width, height, 0, 0, width, height, false)
        return try {
            LanInvitation.parse(QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text)
        } catch (_: ReaderException) {
            null
        }
    }
}
