package com.xfergo.app

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Wire-format negotiation for the LAN transfer protocol.
 *
 * Legacy senders write the file count immediately after the authenticated PIN.
 * Versioned senders write the reserved marker, version, capability flags and count.
 * The receiver accepts legacy batches and only explicitly supported versioned headers.
 */
internal object TransferProtocol {
    const val NEGOTIATION_MARKER: Int = Int.MIN_VALUE
    const val CURRENT_VERSION: Int = 2
    const val VERSIONED_HEADER_ACK: Int = 0x5A
    const val CHUNKED_TRANSFER_CAPABILITY: Int = 1 shl 0
    const val RESUME_HANDSHAKE_CAPABILITY: Int = 1 shl 1
    const val SUPPORTED_CAPABILITIES: Int = CHUNKED_TRANSFER_CAPABILITY or RESUME_HANDSHAKE_CAPABILITY

    data class Header(
        val version: Int,
        val capabilities: Int,
        val fileCount: Int,
        val isLegacy: Boolean
    )

    fun readHeader(input: DataInputStream, maxFiles: Int): Header {
        require(maxFiles > 0) { "Invalid local file limit" }
        val first = input.readInt()
        if (first in 1..maxFiles) {
            return Header(version = 1, capabilities = 0, fileCount = first, isLegacy = true)
        }
        require(first == NEGOTIATION_MARKER) { "Invalid transfer header" }

        val version = input.readUnsignedShort()
        require(version == CURRENT_VERSION) { "Unsupported XferGo protocol version: $version" }

        val capabilities = input.readInt()
        require(capabilities >= 0 && capabilities and SUPPORTED_CAPABILITIES.inv() == 0) {
            "Unsupported transfer capability flags"
        }
        require(
            capabilities and RESUME_HANDSHAKE_CAPABILITY == 0 ||
                capabilities and CHUNKED_TRANSFER_CAPABILITY != 0
        ) { "Resume handshake requires chunked transfer support" }

        val count = input.readInt()
        require(count in 1..maxFiles) { "Invalid file count" }
        return Header(version, capabilities, count, isLegacy = false)
    }

    fun writeVersionedHeader(
        output: DataOutputStream,
        fileCount: Int,
        capabilities: Int = 0,
        maxFiles: Int
    ) {
        require(fileCount in 1..maxFiles) { "Invalid file count" }
        require(capabilities >= 0 && capabilities and SUPPORTED_CAPABILITIES.inv() == 0) {
            "Unsupported transfer capability flags"
        }
        require(
            capabilities and RESUME_HANDSHAKE_CAPABILITY == 0 ||
                capabilities and CHUNKED_TRANSFER_CAPABILITY != 0
        ) { "Resume handshake requires chunked transfer support" }
        output.writeInt(NEGOTIATION_MARKER)
        output.writeShort(CURRENT_VERSION)
        output.writeInt(capabilities)
        output.writeInt(fileCount)
    }
}
