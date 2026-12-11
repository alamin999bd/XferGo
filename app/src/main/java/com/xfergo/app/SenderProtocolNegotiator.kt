package com.xfergo.app

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import javax.net.ssl.SSLSocket

/**
 * Negotiates v2 over the already-pinned TLS connection. Legacy retry is allowed only
 * when the peer closes before sending the v2 ACK; every retry must use the same pin.
 */
internal object SenderProtocolNegotiator {
    private const val MAGIC = 0x58464731

    data class Result(
        val socket: SSLSocket,
        val input: DataInputStream,
        val output: DataOutputStream,
        val useChunkedProtocol: Boolean
    )

    fun negotiate(
        initialSocket: SSLSocket,
        fileCount: Int,
        pin: String,
        pairingNonce: String?,
        reconnectPinned: () -> SSLSocket,
        checkActive: () -> Unit
    ): Result {
        var socket = initialSocket
        try {
            val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            output.writeInt(MAGIC)
            output.writeUTF(pairingNonce.orEmpty())
            output.writeUTF(pin)
            TransferProtocol.writeVersionedHeader(
                output,
                fileCount,
                capabilities = TransferProtocol.CHUNKED_TRANSFER_CAPABILITY or
                    TransferProtocol.RESUME_HANDSHAKE_CAPABILITY,
                maxFiles = 100
            )
            output.flush()
            val acknowledgement = input.readUnsignedByte()
            require(acknowledgement == TransferProtocol.VERSIONED_HEADER_ACK) {
                "Receiver returned an invalid protocol acknowledgement"
            }
            return Result(socket, input, output, useChunkedProtocol = true)
        } catch (legacyPeer: EOFException) {
            // Do not downgrade on TLS, fingerprint or invalid-ACK failures.
            runCatching { socket.close() }
            checkActive()
            socket = reconnectPinned()
            val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            output.writeInt(MAGIC)
            // The old peer may have consumed the one-time QR nonce before rejecting v2.
            // Retry with manual PIN pairing, still over the same pinned receiver identity.
            output.writeUTF("")
            output.writeUTF(pin)
            output.writeInt(fileCount)
            output.flush()
            return Result(socket, input, output, useChunkedProtocol = false)
        }
    }
}
