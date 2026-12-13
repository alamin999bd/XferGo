package com.xfergo.app

import org.junit.Assert.*
import org.junit.Test

class RemoteTransferManifestTest {
    private val transferId = "123e4567-e89b-12d3-a456-426614174000"

    @Test
    fun roundTripsValidatedFileMetadata() {
        val manifest = RemoteTransferManifest.Manifest(
            transferId,
            listOf(
                RemoteTransferManifest.FileEntry("photo.jpg", 12_345L, "a".repeat(64)),
                RemoteTransferManifest.FileEntry("report.pdf", 9_876L, "b".repeat(64))
            )
        )
        assertEquals(manifest, RemoteTransferManifest.decode(RemoteTransferManifest.encode(manifest)))
    }

    @Test
    fun rejectsUnsafeNamesAndInvalidMetadata() {
        val unsafe = RemoteTransferManifest.Manifest(
            transferId, listOf(RemoteTransferManifest.FileEntry("../secret.txt", 1L, "a".repeat(64)))
        )
        assertThrows(IllegalArgumentException::class.java) { RemoteTransferManifest.encode(unsafe) }

        val invalidDigest = RemoteTransferManifest.Manifest(
            transferId, listOf(RemoteTransferManifest.FileEntry("photo.jpg", 1L, "not-a-digest"))
        )
        assertThrows(IllegalArgumentException::class.java) { RemoteTransferManifest.encode(invalidDigest) }
    }

    @Test
    fun rejectsTrailingBytesAndOversizedManifest() {
        val valid = RemoteTransferManifest.encode(
            RemoteTransferManifest.Manifest(transferId, listOf(
                RemoteTransferManifest.FileEntry("a.txt", 1L, "c".repeat(64))
            ))
        )
        assertThrows(IllegalArgumentException::class.java) {
            RemoteTransferManifest.decode(valid + byteArrayOf(1))
        }
        val many = RemoteTransferManifest.Manifest(
            transferId,
            (0 until RemoteTransferManifest.MAX_FILES).map {
                RemoteTransferManifest.FileEntry("x".repeat(255 - it.toString().length) + it.toString(), 1L, "d".repeat(64))
            }
        )
        assertThrows(IllegalArgumentException::class.java) { RemoteTransferManifest.encode(many) }
    }
}
