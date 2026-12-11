package com.xfergo.app

import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.TimeUnit

/**
 * Authenticates a peer at the transfer-protocol layer.
 * Caller must complete the pinned TLS handshake before invoking this function.
 */
internal object TransferAdmission {
    private const val MAGIC = 0x58464731
    private const val MAX_PIN_ATTEMPTS = 5
    private val PIN_LOCKOUT_MILLIS = TimeUnit.SECONDS.toMillis(60)

    internal class PinAttemptLimiter {
        private var failedAttempts = 0
        private var blockedUntilMillis = 0L

        @Synchronized
        fun ensureAllowed(nowMillis: Long = System.currentTimeMillis()) {
            if (nowMillis < blockedUntilMillis) {
                val seconds = ((blockedUntilMillis - nowMillis + 999L) / 1000L).coerceAtLeast(1L)
                throw SecurityException("Too many incorrect PIN attempts. Try again in $seconds seconds.")
            }
            if (blockedUntilMillis != 0L) {
                failedAttempts = 0
                blockedUntilMillis = 0L
            }
        }

        @Synchronized
        fun verify(
            presentedPin: String,
            expectedPin: String,
            nowMillis: Long = System.currentTimeMillis()
        ) {
            ensureAllowed(nowMillis)
            val matches = MessageDigest.isEqual(
                presentedPin.toByteArray(Charsets.UTF_8),
                expectedPin.toByteArray(Charsets.UTF_8)
            )
            if (matches) {
                failedAttempts = 0
                return
            }
            failedAttempts++
            if (failedAttempts >= MAX_PIN_ATTEMPTS) {
                blockedUntilMillis = nowMillis + PIN_LOCKOUT_MILLIS
                throw SecurityException("Too many incorrect PIN attempts. Receiver locked for 60 seconds.")
            }
            val remaining = MAX_PIN_ATTEMPTS - failedAttempts
            throw SecurityException("Incorrect pairing PIN. $remaining attempt(s) remaining before a 60-second lockout.")
        }
    }

    fun authenticate(
        input: DataInputStream,
        output: DataOutputStream,
        expectedPin: String,
        pinAttemptLimiter: PinAttemptLimiter,
        expectedQrNonce: String?,
        expectedQrExpiryEpochSeconds: Long?,
        qrNonceConsumed: AtomicBoolean,
        maxFiles: Int,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000L
    ): TransferProtocol.Header {
        pinAttemptLimiter.ensureAllowed()
        require(input.readInt() == MAGIC) { "Unsupported XferGo connection" }
        val presentedQrNonce = input.readUTF()
        val usesQrPairing = presentedQrNonce.isNotEmpty()
        if (usesQrPairing) {
            require(expectedQrNonce != null && expectedQrExpiryEpochSeconds != null) {
                "This receiver has no active QR pairing session"
            }
            require(presentedQrNonce == expectedQrNonce) {
                "Pairing QR is no longer active. Scan the latest QR code."
            }
            require(nowEpochSeconds <= expectedQrExpiryEpochSeconds) {
                "Pairing QR has expired. Scan the latest QR code."
            }
        }
        pinAttemptLimiter.verify(input.readUTF(), expectedPin)
        // Validate the complete header before consuming the one-time QR nonce.
        val header = TransferProtocol.readHeader(input, maxFiles)
        // Consume a valid one-time QR before acknowledging the header. A replay must
        // never receive a positive protocol ACK, even if its PIN and header are valid.
        if (usesQrPairing) {
            require(qrNonceConsumed.compareAndSet(false, true)) {
                "Pairing QR has already been used. Refresh the QR code."
            }
        }
        if (!header.isLegacy) {
            output.writeByte(TransferProtocol.VERSIONED_HEADER_ACK)
            output.flush()
        }
        return header
    }
}
