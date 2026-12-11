package com.xfergo.app

import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReceiverResumeCoordinatorTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private val fingerprint = "ab".repeat(32)

    private data class Fixture(
        val coordinator: ReceiverResumeCoordinator,
        val request: ResumeHandshake.Request,
        val manifest: ResumeManifest,
        val partial: File
    )

    private fun fixture(): Fixture {
        val root = temporaryFolder.newFolder()
        val received = File(root, "Received").apply { mkdirs() }
        val metadata = File(root, "resume").apply { mkdirs() }
        val id = UUID.randomUUID().toString()
        val partialName = ".xfergo-$id.part"
        val partial = File(received, partialName).apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val manifest = ResumeManifest(
            transferId = id,
            fileIndex = 0,
            fileName = "sample.bin",
            fileSize = 20L,
            committedOffset = 3L,
            receiverFingerprint = fingerprint,
            partialFileName = partialName,
            updatedAtMillis = System.currentTimeMillis(),
            sourceSha256Hex = "cd".repeat(32)
        )
        val store = ResumeManifestStore(metadata).apply { save(manifest) }
        val request = ResumeHandshake.Request(
            transferId = id,
            receiverFingerprint = fingerprint,
            files = listOf(
                ResumeHandshake.FileIdentity(0, "sample.bin", 20L, "cd".repeat(32))
            )
        )
        return Fixture(
            ReceiverResumeCoordinator(received, store, fingerprint),
            request, manifest, partial
        )
    }

    private fun digestHex(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    @Test fun advancesPastVerifiedCompletedFileToNextFile() {
        val root = temporaryFolder.newFolder()
        val received = File(root, "Received").apply { mkdirs() }
        val metadata = File(root, "resume").apply { mkdirs() }
        val firstBytes = byteArrayOf(1, 2, 3)
        File(received, "first.bin").writeBytes(firstBytes)
        val id = UUID.randomUUID().toString()
        val nextIdentity = ResumeHandshake.FileIdentity(1, "second.bin", 10L, "ef".repeat(32))
        val completed = ResumeManifest(
            transferId = id,
            fileIndex = 0,
            fileName = "first.bin",
            fileSize = firstBytes.size.toLong(),
            committedOffset = firstBytes.size.toLong(),
            receiverFingerprint = fingerprint,
            partialFileName = ".xfergo-$id.part",
            updatedAtMillis = System.currentTimeMillis(),
            sourceSha256Hex = digestHex(firstBytes),
            completed = true,
            completedFileName = "first.bin"
        )
        val store = ResumeManifestStore(metadata).apply { save(completed) }
        val request = ResumeHandshake.Request(
            id, fingerprint,
            listOf(
                ResumeHandshake.FileIdentity(0, "first.bin", firstBytes.size.toLong(), digestHex(firstBytes)),
                nextIdentity
            )
        )
        val result = ReceiverResumeCoordinator(received, store, fingerprint).inspect(request)
        assertEquals(ResumeHandshake.Decision.RESUME, result.response.decision)
        assertEquals(1, result.response.fileIndex)
        assertEquals(0L, result.response.offset)
        assertNotNull(result.manifest)
        assertTrue(result.partialFile!!.isFile)
        assertEquals(1, store.load(id)?.fileIndex)
    }

    @Test fun returnsCompleteWhenLastFileWasAlreadyFinalized() {
        val root = temporaryFolder.newFolder()
        val received = File(root, "Received").apply { mkdirs() }
        val metadata = File(root, "resume").apply { mkdirs() }
        val bytes = byteArrayOf(9, 8, 7, 6)
        File(received, "done.bin").writeBytes(bytes)
        val id = UUID.randomUUID().toString()
        val hash = digestHex(bytes)
        val completed = ResumeManifest(
            id, 0, "done.bin", bytes.size.toLong(), bytes.size.toLong(), fingerprint,
            ".xfergo-$id.part", System.currentTimeMillis(), hash, true, "done.bin"
        )
        val store = ResumeManifestStore(metadata).apply { save(completed) }
        val request = ResumeHandshake.Request(
            id, fingerprint,
            listOf(ResumeHandshake.FileIdentity(0, "done.bin", bytes.size.toLong(), hash))
        )
        val result = ReceiverResumeCoordinator(received, store, fingerprint).inspect(request)
        assertEquals(ResumeHandshake.Decision.COMPLETE, result.response.decision)
        assertEquals(1, result.response.fileIndex)
        assertEquals(0L, result.response.offset)
    }

    @Test fun rejectsCompletedFileThatFailsDigestVerification() {
        val root = temporaryFolder.newFolder()
        val received = File(root, "Received").apply { mkdirs() }
        val metadata = File(root, "resume").apply { mkdirs() }
        File(received, "tampered.bin").writeBytes(byteArrayOf(1, 2, 3))
        val id = UUID.randomUUID().toString()
        val manifest = ResumeManifest(
            id, 0, "tampered.bin", 3L, 3L, fingerprint,
            ".xfergo-$id.part", System.currentTimeMillis(), "ab".repeat(32), true, "tampered.bin"
        )
        val store = ResumeManifestStore(metadata).apply { save(manifest) }
        val request = ResumeHandshake.Request(
            id, fingerprint,
            listOf(ResumeHandshake.FileIdentity(0, "tampered.bin", 3L, "ab".repeat(32)))
        )
        val result = ReceiverResumeCoordinator(received, store, fingerprint).inspect(request)
        assertEquals(ResumeHandshake.Decision.REJECT, result.response.decision)
    }

    @Test fun returnsCommittedOffsetAndRecoversUncommittedTail() {
        val f = fixture()
        val result = f.coordinator.inspect(f.request)
        assertEquals(ResumeHandshake.Decision.RESUME, result.response.decision)
        assertEquals(0, result.response.fileIndex)
        assertEquals(3L, result.response.offset)
        assertEquals(byteArrayOf(1, 2, 3).toList(), f.partial.readBytes().toList())
        assertNotNull(result.committedPrefixSha256)
    }

    @Test fun startsNewWhenNoCheckpointExists() {
        val f = fixture()
        val emptyRoot = temporaryFolder.newFolder()
        val store = ResumeManifestStore(temporaryFolder.newFolder())
        val result = ReceiverResumeCoordinator(emptyRoot, store, fingerprint).inspect(f.request)
        assertEquals(ResumeHandshake.Decision.START_NEW, result.response.decision)
    }

    @Test fun rejectsDifferentReceiverFingerprint() {
        val f = fixture()
        val result = ReceiverResumeCoordinator(
            f.partial.parentFile!!,
            ResumeManifestStore(temporaryFolder.root.resolve("resume-unused")).also {
                it.save(f.manifest)
            },
            "cd".repeat(32)
        ).inspect(f.request)
        assertEquals(ResumeHandshake.Decision.REJECT, result.response.decision)
    }

    @Test fun rejectsChangedFileMetadata() {
        val f = fixture()
        val changed = f.request.copy(files = listOf(
            f.request.files[0].copy(size = 21L)
        ))
        assertEquals(
            ResumeHandshake.Decision.REJECT,
            f.coordinator.inspect(changed).response.decision
        )
    }

    @Test fun rejectsChangedSourceContentDigest() {
        val f = fixture()
        val changed = f.request.copy(files = listOf(
            f.request.files[0].copy(sha256Hex = "ef".repeat(32))
        ))
        assertEquals(
            ResumeHandshake.Decision.REJECT,
            f.coordinator.inspect(changed).response.decision
        )
    }

    @Test fun recoversCrashAfterFinalRenameBeforeCompletedCheckpoint() {
        val root = temporaryFolder.newFolder()
        val received = File(root, "Received").apply { mkdirs() }
        val metadata = File(root, "resume").apply { mkdirs() }
        val bytes = byteArrayOf(4, 8, 15, 16, 23, 42)
        val digest = digestHex(bytes)
        val finalFile = File(received, "crash-window.bin").apply { writeBytes(bytes) }
        val id = UUID.randomUUID().toString()
        val partialName = ".xfergo-$id.part"
        val manifest = ResumeManifest(
            id, 0, "crash-window.bin", bytes.size.toLong(), bytes.size.toLong(),
            fingerprint, partialName, System.currentTimeMillis(), digest
        )
        val store = ResumeManifestStore(metadata).apply { save(manifest) }
        val request = ResumeHandshake.Request(
            id, fingerprint,
            listOf(ResumeHandshake.FileIdentity(0, "crash-window.bin", bytes.size.toLong(), digest))
        )

        val result = ReceiverResumeCoordinator(received, store, fingerprint).inspect(request)

        assertEquals(ResumeHandshake.Decision.COMPLETE, result.response.decision)
        val recovered = store.load(id)!!
        assertTrue(recovered.completed)
        assertEquals(finalFile.name, recovered.completedFileName)
        assertEquals(bytes.size.toLong(), recovered.committedOffset)
    }

    @Test fun recoversCrashWindowUsingCollisionSafeFinalName() {
        val root = temporaryFolder.newFolder()
        val received = File(root, "Received").apply { mkdirs() }
        val metadata = File(root, "resume").apply { mkdirs() }
        val bytes = byteArrayOf(2, 7, 1, 8)
        val digest = digestHex(bytes)
        File(received, "duplicate.pdf").writeBytes(byteArrayOf(9, 9, 9, 9))
        val finalFile = File(received, "duplicate (1).pdf").apply { writeBytes(bytes) }
        val id = UUID.randomUUID().toString()
        val manifest = ResumeManifest(
            id, 0, "duplicate.pdf", bytes.size.toLong(), bytes.size.toLong(),
            fingerprint, ".xfergo-$id.part", System.currentTimeMillis(), digest
        )
        val store = ResumeManifestStore(metadata).apply { save(manifest) }
        val request = ResumeHandshake.Request(
            id, fingerprint,
            listOf(ResumeHandshake.FileIdentity(0, "duplicate.pdf", bytes.size.toLong(), digest))
        )

        val result = ReceiverResumeCoordinator(received, store, fingerprint).inspect(request)

        assertEquals(ResumeHandshake.Decision.COMPLETE, result.response.decision)
        assertEquals(finalFile.name, store.load(id)!!.completedFileName)
    }

    @Test fun doesNotPromoteSameNameFileWhenCommittedOffsetIsIncomplete() {
        val root = temporaryFolder.newFolder()
        val received = File(root, "Received").apply { mkdirs() }
        val metadata = File(root, "resume").apply { mkdirs() }
        val bytes = byteArrayOf(1, 2, 3, 4)
        val digest = digestHex(bytes)
        File(received, "partial.bin").writeBytes(bytes)
        val id = UUID.randomUUID().toString()
        val manifest = ResumeManifest(
            id, 0, "partial.bin", 10L, 3L, fingerprint,
            ".xfergo-$id.part", System.currentTimeMillis(), digest
        )
        val store = ResumeManifestStore(metadata).apply { save(manifest) }
        val request = ResumeHandshake.Request(
            id, fingerprint,
            listOf(ResumeHandshake.FileIdentity(0, "partial.bin", 10L, digest))
        )

        val result = ReceiverResumeCoordinator(received, store, fingerprint).inspect(request)

        assertEquals(ResumeHandshake.Decision.REJECT, result.response.decision)
        assertFalse(store.load(id)!!.completed)
    }

    @Test fun rejectsMissingOrShortPartialFile() {
        val f = fixture()
        f.partial.writeBytes(byteArrayOf(1))
        assertEquals(
            ResumeHandshake.Decision.REJECT,
            f.coordinator.inspect(f.request).response.decision
        )
    }

    @Test fun restoresCheckpointFromFreshStoreInstanceAfterReceiverProcessRestart() {
        val root = temporaryFolder.newFolder()
        val received = File(root, "Received").apply { mkdirs() }
        val metadata = File(root, "resume").apply { mkdirs() }
        val id = UUID.randomUUID().toString()
        val partialName = ".xfergo-$id.part"
        val partial = File(received, partialName).apply {
            writeBytes(byteArrayOf(10, 20, 30, 40, 50))
        }
        val sourceDigest = "ef".repeat(32)
        val manifest = ResumeManifest(
            id, 0, "restart.bin", 100L, 3L, fingerprint,
            partialName, System.currentTimeMillis(), sourceDigest
        )
        ResumeManifestStore(metadata).save(manifest)

        // Re-open all persistent state as a new app process would.
        val restartedStore = ResumeManifestStore(metadata)
        val restartedCoordinator = ReceiverResumeCoordinator(received, restartedStore, fingerprint)
        val request = ResumeHandshake.Request(
            id, fingerprint,
            listOf(ResumeHandshake.FileIdentity(0, "restart.bin", 100L, sourceDigest))
        )
        val result = restartedCoordinator.inspect(request)

        assertEquals(ResumeHandshake.Decision.RESUME, result.response.decision)
        assertEquals(3L, result.response.offset)
        assertEquals(listOf<Byte>(10, 20, 30), partial.readBytes().toList())
        assertEquals(manifest, restartedStore.load(id))
    }
}
