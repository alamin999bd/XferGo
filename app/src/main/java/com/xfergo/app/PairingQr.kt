package com.xfergo.app

import android.graphics.Bitmap
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.util.UUID

/**
 * Creates a short-lived XferGo pairing payload.
 * The QR is intended for a trusted nearby sender on the same local network.
 */
object PairingQr {
    private const val VALIDITY_SECONDS = 5 * 60L

    data class Session(
        val host: String,
        val port: Int,
        val pin: String,
        val fingerprint: String
    )

    fun payload(session: Session, nowMillis: Long = System.currentTimeMillis()): String {
        require(session.host.isNotBlank()) { "Receiver IP is unavailable" }
        require(session.port in 1..65535) { "Invalid receiver port" }
        require(session.pin.matches(Regex("\\d{6}"))) { "Invalid pairing PIN" }
        require(session.fingerprint.matches(Regex("(?i)([0-9a-f]{2}:){31}[0-9a-f]{2}"))) {
            "Invalid TLS fingerprint"
        }
        val expiresAt = nowMillis / 1000L + VALIDITY_SECONDS
        return Uri.Builder()
            .scheme("xfergo")
            .authority("pair")
            .appendQueryParameter("v", "1")
            .appendQueryParameter("ip", session.host)
            .appendQueryParameter("port", session.port.toString())
            .appendQueryParameter("pin", session.pin)
            .appendQueryParameter("fp", session.fingerprint)
            .appendQueryParameter("exp", expiresAt.toString())
            .appendQueryParameter("nonce", UUID.randomUUID().toString())
            .build()
            .toString()
    }

    fun createBitmap(content: String, size: Int = 720): Bitmap {
        require(content.isNotBlank()) { "QR content is empty" }
        require(size in 256..1600) { "Invalid QR image size" }
        val hints = mapOf(
            EncodeHintType.MARGIN to 2,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { bitmap ->
            for (y in 0 until size) {
                for (x in 0 until size) {
                    bitmap.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                }
            }
        }
    }
}
