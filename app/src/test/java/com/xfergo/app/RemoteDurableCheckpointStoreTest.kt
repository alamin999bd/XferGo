package com.xfergo.app

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.nio.file.Files
import java.util.UUID

class RemoteDurableCheckpointStoreTest {
    private val localDevice = "a".repeat(64)
    private val remotePeer = "b".repeat(64)
    private val firstBytes = "first-file".toByteArray()
    private val secondBytes = "second".toByteArray()
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private fun manifest() = RemoteTransferManifest.Manifest(
        UUID.randomUUID().toString(),
        listOf(
            RemoteTransferManifest.FileEntry("first.bin", firstBytes.size.toLong(), sha(firstBytes)),
            RemoteTransferManifest.FileEntry("second.bin", secondBytes.size.toLong(), sha(secondBytes))
        )
    )

    private fun store(): Pair<File, RemoteDurableCheckpointStore> {
        val root = Files.createTempDirectory("xfergo-remote-checkpoint-").toFile()
        return root to RemoteDurableCheckpointStore(root)
    }

    @Test
    fun persistsOnlyFsyncedOffsetsAndRestoresPartialFile() {
        val (root, store) = store()
        try {
            val manifest = manifest()
            store.create(manifest, localDevice, remotePeer)
            val firstChunk = firstBytes.copyOfRange(0, 4)
            val updated = store.append(manifest, localDevice, remotePeer, 0, 0L, firstChunk)
            assertEquals(4L, updated.offsets[0])

            // Simulate bytes written after the last committed checkpoint.
            updated.partialFiles[0].appendBytes(byteArrayOf(9, 9, 9))
            val restartedStore = RemoteDurableCheckpointStore(root)
            val restored = restartedStore.load(manifest, localDevice, remotePeer)!!
            assertEquals(4L, restored.offsets[0])
            assertEquals(4L, restored.partialFiles[0].length())
            assertArrayEquals(firstChunk, restored.partialFiles[0].readBytes())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsDifferentLocalIdentityAndChangedManifest() {
        val (root, store) = store()
        try {
            val manifest = manifest()
            store.create(manifest, localDevice, remotePeer)
            assertNull(store.load(manifest, "c".repeat(64), remotePeer))
            assertNull(store.load(manifest, localDevice, "c".repeat(64)))
            assertNotNull("A foreign identity must not delete the saved checkpoint", store.load(manifest, localDevice, remotePeer))
            val changed = manifest.copy(files = manifest.files.toMutableList().also {
                it[0] = it[0].copy(name = "changed.bin")
            })
            assertNull(store.load(changed, localDevice, remotePeer))
            assertNotNull("A changed manifest must not delete the original checkpoint", store.load(manifest, localDevice, remotePeer))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun requiresSequentialFilesAndExactCommittedOffset() {
        val (root, store) = store()
        try {
            val manifest = manifest()
            store.create(manifest, localDevice, remotePeer)
            assertThrows(IllegalArgumentException::class.java) {
                store.append(manifest, localDevice, remotePeer, 1, 0L, byteArrayOf(1))
            }
            assertThrows(IllegalArgumentException::class.java) {
                store.append(manifest, localDevice, remotePeer, 0, 1L, byteArrayOf(1))
            }
            val full = store.append(manifest, localDevice, remotePeer, 0, 0L, firstBytes)
            assertEquals(firstBytes.size.toLong(), full.offsets[0])
            val next = store.append(manifest, localDevice, remotePeer, 1, 0L, secondBytes)
            assertEquals(secondBytes.size.toLong(), next.offsets[1])
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun enforcesStorageLimitWithoutAdvancingCheckpoint() {
        val root = Files.createTempDirectory("xfergo-remote-limit-").toFile()
        try {
            val store = RemoteDurableCheckpointStore(root, maxRetainedBytes = 3L)
            val manifest = manifest()
            store.create(manifest, localDevice, remotePeer)
            assertThrows(IllegalArgumentException::class.java) {
                store.append(manifest, localDevice, remotePeer, 0, 0L, firstBytes)
            }
            val unchanged = store.load(manifest, localDevice, remotePeer)!!
            assertEquals(0L, unchanged.offsets[0])
            assertEquals(0L, unchanged.partialFiles[0].length())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun removesExpiredCheckpointAndEnforcesTransferCount() {
        val root = Files.createTempDirectory("xfergo-remote-expiry-").toFile()
        try {
            val store = RemoteDurableCheckpointStore(root, maxTransfers = 1, retentionMillis = 60_000L)
            val first = manifest()
            store.create(first, localDevice, remotePeer)
            assertThrows(IllegalStateException::class.java) {
                store.create(manifest(), localDevice, remotePeer)
            }
            assertEquals(1, store.cleanupExpired(System.currentTimeMillis() + 120_000L))
            assertNull(store.load(first, localDevice, remotePeer))
            store.create(manifest(), localDevice, remotePeer)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsMalformedDeviceIdentityFingerprint() {
        val root = Files.createTempDirectory("xfergo-remote-fingerprint-").toFile()
        try {
            val store = RemoteDurableCheckpointStore(root)
            assertThrows(IllegalArgumentException::class.java) {
                store.create(manifest(), "not-a-sha256-fingerprint", remotePeer)
            }
            assertEquals(0, root.listFiles()?.size ?: 0)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsUnsafeOrUnknownTransferIds() {
        val (root, store) = store()
        try {
            assertFalse(store.delete("../escape"))
            assertNull(store.load(
                RemoteTransferManifest.Manifest(
                    UUID.randomUUID().toString(),
                    listOf(RemoteTransferManifest.FileEntry("ok", 1L, sha(byteArrayOf(1))))
                ), localDevice, remotePeer
            ))
        } finally {
            root.deleteRecursively()
        }
    }
}
