package com.xfergo.app

import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class RemoteResumeProtocolTest {
    private val transferId = "123e4567-e89b-12d3-a456-426614174000"
    private val payload = byteArrayOf(1, 2, 3, 4)
    private val digest = MessageDigest.getInstance("SHA-256").digest(payload)
        .joinToString("") { "%02x".format(it) }
    private val manifest = RemoteTransferManifest.Manifest(
        transferId,
        listOf(
            RemoteTransferManifest.FileEntry("one.bin", 4L, digest),
            RemoteTransferManifest.FileEntry("empty-progress.bin", 8L, "a".repeat(64))
        )
    )

    @Test
    fun roundTripsReceiverDurableOffsets() {
        val checkpoint = RemoteResumeProtocol.create(manifest, listOf(2L, 8L))
        val bytes = RemoteResumeProtocol.encode(RemoteResumeProtocol.Kind.REQUEST, checkpoint, manifest)
        val (kind, decoded) = RemoteResumeProtocol.decode(bytes, manifest)
        assertEquals(RemoteResumeProtocol.Kind.REQUEST, kind)
        assertEquals(listOf(2L, 8L), decoded.committedOffsets)
        assertEquals(checkpoint.manifestSha256, decoded.manifestSha256)
    }

    @Test
    fun rejectsOffsetBeyondDeclaredFileSize() {
        assertThrows(IllegalArgumentException::class.java) {
            RemoteResumeProtocol.create(manifest, listOf(5L, 0L))
        }
    }

    @Test
    fun rejectsManifestMismatchAndWrongTransfer() {
        val checkpoint = RemoteResumeProtocol.create(manifest, listOf(1L, 0L))
        val changed = manifest.copy(files = manifest.files.toMutableList().also {
            it[0] = it[0].copy(name = "renamed.bin")
        })
        assertThrows(IllegalArgumentException::class.java) {
            RemoteResumeProtocol.encode(RemoteResumeProtocol.Kind.ACCEPT, checkpoint, changed)
        }
        val otherTransfer = manifest.copy(transferId = "123e4567-e89b-12d3-a456-426614174001")
        assertThrows(IllegalArgumentException::class.java) {
            RemoteResumeProtocol.decode(
                RemoteResumeProtocol.encode(RemoteResumeProtocol.Kind.REQUEST, checkpoint, manifest),
                otherTransfer
            )
        }
    }

    @Test
    fun rejectsTruncatedAndTrailingBytes() {
        val checkpoint = RemoteResumeProtocol.create(manifest, listOf(1L, 0L))
        val encoded = RemoteResumeProtocol.encode(RemoteResumeProtocol.Kind.REQUEST, checkpoint, manifest)
        assertThrows(IllegalArgumentException::class.java) {
            RemoteResumeProtocol.decode(encoded.copyOf(encoded.size - 1), manifest)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteResumeProtocol.decode(encoded + byteArrayOf(0), manifest)
        }
    }
}
