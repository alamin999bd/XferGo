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
        val fingerprint: String,
        val nonce: String = UUID.randomUUID().toString(),
        val expiresAtEpochSeconds: Long = System.currentTimeMillis() / 1000L + VALIDITY_SECONDS
    )

    fun payload(session: Session, nowMillis: Long = System.currentTimeMillis()): String {
        require(session.host.isNotBlank()) { "Receiver IP is unavailable" }
        require(session.port in 1..65535) { "Invalid receiver port" }
        require(session.pin.matches(Regex("\\d{6}"))) { "Invalid pairing PIN" }
        require(session.fingerprint.matches(Regex("(?i)([0-9a-f]{2}:){31}[0-9a-f]{2}"))) {
            "Invalid TLS fingerprint"
        }
        require(runCatching { UUID.fromString(session.nonce) }.isSuccess) { "Invalid QR nonce" }
        require(session.expiresAtEpochSeconds in (nowMillis / 1000L)..(nowMillis / 1000L + VALIDITY_SECONDS)) { "Invalid QR expiry" }
        return Uri.Builder()
            .scheme("xfergo")
            .authority("pair")
            .appendQueryParameter("v", "1")
            .appendQueryParameter("ip", session.host)
            .appendQueryParameter("port", session.port.toString())
            .appendQueryParameter("pin", session.pin)
            .appendQueryParameter("fp", session.fingerprint)
            .appendQueryParameter("exp", session.expiresAtEpochSeconds.toString())
            .appendQueryParameter("nonce", session.nonce)
            .build()
            .toString()
    }

    fun parsePayload(raw: String, nowMillis: Long = System.currentTimeMillis()): Session {
        val uri = Uri.parse(raw)
        require(uri.scheme == "xfergo" && uri.authority == "pair") { "Unrecognized QR format" }
        require(uri.queryParameterNames == setOf("v", "ip", "port", "pin", "fp", "exp", "nonce")) { "Missing or unexpected QR fields" }
        require(uri.getQueryParameter("v") == "1") { "Unsupported QR version" }
        val host = uri.getQueryParameter("ip") ?: error("Missing receiver IP")
        val octets = host.split(".")
        require(octets.size == 4 && octets.all { part -> part.isNotEmpty() && part.all(Char::isDigit) && part.toIntOrNull()?.let { it in 0..255 } == true }) { "Invalid receiver IP" }
        val port = uri.getQueryParameter("port")?.toIntOrNull() ?: error("Invalid port")
        require(port == LocalTransferEngine.DEFAULT_PORT) { "Unsupported receiver port" }
        val pin = uri.getQueryParameter("pin") ?: error("Missing PIN")
        require(pin.matches(Regex("\\d{6}"))) { "Invalid pairing PIN" }
        val fingerprint = uri.getQueryParameter("fp") ?: error("Missing TLS fingerprint")
        require(fingerprint.matches(Regex("(?i)([0-9a-f]{2}:){31}[0-9a-f]{2}"))) { "Invalid TLS fingerprint" }
        val expiresAt = uri.getQueryParameter("exp")?.toLongOrNull() ?: error("Invalid QR expiry")
        val nowSeconds = nowMillis / 1000L
        require(expiresAt >= nowSeconds && expiresAt <= nowSeconds + VALIDITY_SECONDS) { "Pairing QR has expired or has an invalid lifetime" }
        val nonce = uri.getQueryParameter("nonce") ?: error("Missing QR nonce")
        require(runCatching { UUID.fromString(nonce) }.isSuccess) { "Invalid QR nonce" }
        return Session(host, port, pin, fingerprint.uppercase(), nonce, expiresAt)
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
