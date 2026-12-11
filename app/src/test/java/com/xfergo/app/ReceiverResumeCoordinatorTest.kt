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

    @Test fun rejectsMissingOrShortPartialFile() {
        val f = fixture()
        f.partial.writeBytes(byteArrayOf(1))
        assertEquals(
            ResumeHandshake.Decision.REJECT,
            f.coordinator.inspect(f.request).response.decision
        )
    }
}
