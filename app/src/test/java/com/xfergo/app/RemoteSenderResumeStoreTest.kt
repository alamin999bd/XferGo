package com.xfergo.app

import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class RemoteSenderResumeStoreTest {
    private val payload = "remote staged bytes".toByteArray()
    private val digest = MessageDigest.getInstance("SHA-256").digest(payload)
        .joinToString("") { "%02x".format(it) }
    private val transferId = "123e4567-e89b-12d3-a456-426614174000"
    private val peerFingerprint = "a".repeat(64)

    private data class Fixture(
        val root: java.io.File,
        val staging: SourceStager,
        val staged: SourceStager.StagedSource,
        val manifest: RemoteTransferManifest.Manifest,
        val store: RemoteSenderResumeStore
    )

    private fun fixture(): Fixture {
        val root = Files.createTempDirectory("remote-sender-resume").toFile()
        val stagingDirectory = java.io.File(root, "staging")
        val stager = SourceStager(stagingDirectory, maxCacheBytes = 1024 * 1024, reserveFreeBytes = 0)
        val staged = stager.stage("clip.bin", payload.size.toLong(), ByteArrayInputStream(payload))
        val manifest = RemoteTransferManifest.Manifest(
            transferId,
            listOf(RemoteTransferManifest.FileEntry("clip.bin", payload.size.toLong(), digest))
        )
        return Fixture(
            root, stager, staged, manifest,
            RemoteSenderResumeStore(java.io.File(root, "records"), java.io.File(stagingDirectory.absolutePath + "/xfergo-staging"))
        )
    }

    @Test
    fun savesLoadsAndVerifiesImmutableSourceForSamePeer() {
        val f = fixture()
        val saved = f.store.save(f.manifest, peerFingerprint, listOf(f.staged), nowMillis = 10_000L)
        val loaded = f.store.load(transferId)
        assertEquals(saved, loaded)
        assertTrue(f.store.verify(requireNotNull(loaded), f.manifest, peerFingerprint))
        assertFalse(f.store.verify(requireNotNull(loaded), f.manifest, "b".repeat(64)))
    }

    @Test
    fun restoresManifestAndVerifiedStagedHandlesAfterStoreRecreation() {
        val f = fixture()
        f.store.save(f.manifest, peerFingerprint, listOf(f.staged), nowMillis = 10_000L)
        val reopenedStore = RemoteSenderResumeStore(
            java.io.File(f.root, "records"),
            java.io.File(f.staged.file.parentFile, "")
        )

        val pending = reopenedStore.loadPendingRecords(nowMillis = 11_000L)
        assertEquals(1, pending.size)
        assertEquals(transferId, pending.single().transferId)

        val restored = reopenedStore.restore(transferId, peerFingerprint)
        assertNotNull(restored)
        assertEquals(f.manifest, requireNotNull(restored).manifest)
        assertEquals(1, restored.stagedSources.size)
        assertEquals(payload.toList(), restored.stagedSources.single().file.readBytes().toList())
        assertFalse(reopenedStore.restore(transferId, "b".repeat(64)) != null)
    }

    @Test
    fun doesNotRestoreWhenStagedFileWasChangedAfterProcessRestart() {
        val f = fixture()
        f.store.save(f.manifest, peerFingerprint, listOf(f.staged), nowMillis = 10_000L)
        f.staged.file.writeBytes("tampered".toByteArray())
        val reopenedStore = RemoteSenderResumeStore(
            java.io.File(f.root, "records"),
            java.io.File(f.staged.file.parentFile, "")
        )
        assertNull(reopenedStore.restore(transferId, peerFingerprint))
    }

    @Test
    fun rejectsChangedManifestAndChangedStagedBytes() {
        val f = fixture()
        val saved = f.store.save(f.manifest, peerFingerprint, listOf(f.staged), nowMillis = 10_000L)
        val changed = f.manifest.copy(files = listOf(
            f.manifest.files.single().copy(name = "changed.bin")
        ))
        assertFalse(f.store.verify(saved, changed, peerFingerprint))
        f.staged.file.writeBytes("tampered".toByteArray())
        assertFalse(f.store.verify(saved, f.manifest, peerFingerprint))
    }

    @Test
    fun expiryDeletesOnlyOwnedStagedFilesAndMetadata() {
        val f = fixture()
        f.store.save(f.manifest, peerFingerprint, listOf(f.staged), nowMillis = 10_000L)
        assertEquals(1, f.store.cleanupExpired(nowMillis = 10_000L + 8L * 24L * 60L * 60L * 1000L))
        assertNull(f.store.load(transferId))
        assertFalse(f.staged.file.exists())
    }

    @Test
    fun malformedPeerFingerprintIsRejected() {
        val f = fixture()
        assertThrows(IllegalArgumentException::class.java) {
            f.store.save(f.manifest, "not-a-fingerprint", listOf(f.staged), nowMillis = 10_000L)
        }
    }
    @Test
    fun savesAndRestoresZeroByteSource() {
        val root = Files.createTempDirectory("remote-empty-source").toFile()
        val stagingDirectory = java.io.File(root, "staging")
        val stager = SourceStager(stagingDirectory, maxCacheBytes = 1024, reserveFreeBytes = 0)
        val emptyBytes = ByteArray(0)
        val emptyDigest = MessageDigest.getInstance("SHA-256").digest(emptyBytes)
            .joinToString("") { "%02x".format(it) }
        val staged = stager.stage("empty.bin", 0L, ByteArrayInputStream(emptyBytes))
        val manifest = RemoteTransferManifest.Manifest(
            transferId,
            listOf(RemoteTransferManifest.FileEntry("empty.bin", 0L, emptyDigest))
        )
        val store = RemoteSenderResumeStore(
            java.io.File(root, "records"),
            java.io.File(stagingDirectory, "xfergo-staging")
        )
        store.save(manifest, peerFingerprint, listOf(staged), nowMillis = 10_000L)
        val reopened = RemoteSenderResumeStore(
            java.io.File(root, "records"), java.io.File(staged.file.parentFile, "")
        )
        val restored = reopened.restore(transferId, peerFingerprint)
        assertNotNull(restored)
        assertEquals(0L, requireNotNull(restored).stagedSources.single().size)
        assertEquals(0L, restored.stagedSources.single().file.length())
    }

}
