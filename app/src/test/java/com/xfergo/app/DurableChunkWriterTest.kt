package com.xfergo.app

import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DurableChunkWriterTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private fun setup(fileSize: Long = 20L): Triple<ResumeManifestStore, File, ResumeManifest> {
        val root = temporaryFolder.newFolder()
        val received = File(root, "Received").apply { mkdirs() }
        val metadata = File(root, "resume").apply { mkdirs() }
        val id = UUID.randomUUID().toString()
        val partialName = ".xfergo-$id.part"
        val manifest = ResumeManifest(
            transferId = id,
            fileIndex = 0,
            fileName = "sample.bin",
            fileSize = fileSize,
            committedOffset = 0L,
            receiverFingerprint = "ab".repeat(32),
            partialFileName = partialName,
            updatedAtMillis = System.currentTimeMillis()
        )
        val store = ResumeManifestStore(metadata)
        store.save(manifest)
        return Triple(store, File(received, partialName), manifest)
    }

    @Test fun appendsSequentialChunksAndPersistsOffsets() {
        val (store, partial, manifest) = setup()
        partial.createNewFile()
        val writer = DurableChunkWriter(partial, store, manifest)
        val first = writer.append(0L, byteArrayOf(1, 2, 3))
        assertEquals(3L, first.committedOffset)
        val second = writer.append(3L, byteArrayOf(4, 5))
        assertEquals(5L, second.committedOffset)
        assertEquals(second, store.load(manifest.transferId))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), partial.readBytes())
    }

    @Test fun rejectsWrongOffsetWithoutChangingFile() {
        val (store, partial, manifest) = setup()
        partial.writeBytes(byteArrayOf(1, 2))
        val writer = DurableChunkWriter(partial, store, manifest)
        try {
            writer.append(1L, byteArrayOf(3))
            fail("Wrong offset accepted")
        } catch (_: IllegalArgumentException) { }
        assertArrayEquals(byteArrayOf(1, 2), partial.readBytes())
        assertEquals(0L, store.load(manifest.transferId)?.committedOffset)
    }

    @Test fun rejectsChunkLargerThanOneMiB() {
        val (store, partial, manifest) = setup(2L * 1024L * 1024L)
        partial.createNewFile()
        val writer = DurableChunkWriter(partial, store, manifest)
        try {
            writer.append(0L, ByteArray(DurableChunkWriter.CHUNK_SIZE + 1))
            fail("Oversized chunk accepted")
        } catch (_: IllegalArgumentException) { }
        assertEquals(0L, store.load(manifest.transferId)?.committedOffset)
    }

    @Test fun recoveryTruncatesUncommittedTailAndHashesCommittedPrefix() {
        val (store, partial, manifest) = setup()
        partial.writeBytes(byteArrayOf(10, 20, 30, 40, 50))
        val committed = manifest.copy(committedOffset = 3L)
        store.save(committed)
        val writer = DurableChunkWriter(partial, store, committed)
        val hash = writer.recoverAndVerify()
        assertArrayEquals(byteArrayOf(10, 20, 30), partial.readBytes())
        assertArrayEquals(
            MessageDigest.getInstance("SHA-256").digest(byteArrayOf(10, 20, 30)),
            hash
        )
    }

    @Test fun recoveryRejectsFileShorterThanCheckpoint() {
        val (store, partial, manifest) = setup()
        partial.writeBytes(byteArrayOf(1))
        val committed = manifest.copy(committedOffset = 2L)
        store.save(committed)
        val writer = DurableChunkWriter(partial, store, committed)
        try {
            writer.recoverAndVerify()
            fail("Short partial file accepted")
        } catch (_: IllegalArgumentException) { }
    }
}
