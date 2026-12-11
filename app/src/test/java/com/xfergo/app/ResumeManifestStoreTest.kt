package com.xfergo.app

import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResumeManifestStoreTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private fun manifest(
        id: String = UUID.randomUUID().toString(),
        size: Long = 4096L,
        offset: Long = 1024L,
        updated: Long = System.currentTimeMillis()
    ) = ResumeManifest(
        id, 0, "পরীক্ষা.pdf", size, offset, "ab".repeat(32),
        ".xfergo-${UUID.randomUUID()}.part", updated, "cd".repeat(32)
    )

    @Test fun savesAndLoadsManifest() {
        val store = ResumeManifestStore(temporaryFolder.newFolder())
        val expected = manifest()
        store.save(expected)
        assertEquals(expected, store.load(expected.transferId))
    }

    @Test fun failedAtomicReplacementPreservesPreviousCommittedManifest() {
        val directory = temporaryFolder.newFolder()
        val initial = manifest(offset = 1024L)
        val store = ResumeManifestStore(directory)
        store.save(initial)

        val failingStore = ResumeManifestStore(
            directory,
            atomicReplace = { _, _ ->
                throw java.io.IOException("Injected atomic replacement failure")
            }
        )
        val next = initial.copy(
            committedOffset = 2048L,
            updatedAtMillis = System.currentTimeMillis() + 1L
        )

        try {
            failingStore.save(next)
            fail("Injected replacement failure was not propagated")
        } catch (error: java.io.IOException) {
            assertEquals("Injected atomic replacement failure", error.message)
        }

        assertEquals("Previous committed checkpoint must remain readable", initial,
            ResumeManifestStore(directory).load(initial.transferId))
        assertTrue("Failed temporary manifest must be cleaned",
            directory.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test fun failedInitialAtomicCommitLeavesNoReadableManifestOrTempFile() {
        val directory = temporaryFolder.newFolder()
        val value = manifest()
        val failingStore = ResumeManifestStore(
            directory,
            atomicReplace = { _, _ ->
                throw java.io.IOException("Injected first-commit failure")
            }
        )

        try {
            failingStore.save(value)
            fail("Injected first-commit failure was not propagated")
        } catch (error: java.io.IOException) {
            assertEquals("Injected first-commit failure", error.message)
        }

        assertNull(ResumeManifestStore(directory).load(value.transferId))
        assertTrue("Failed temporary manifest must be cleaned",
            directory.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test fun rejectsOffsetBeyondFileSize() {
        val store = ResumeManifestStore(temporaryFolder.newFolder())
        try { store.save(manifest(size = 10L, offset = 11L)); fail("Invalid offset accepted") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun rejectsUnsafeFileName() {
        val store = ResumeManifestStore(temporaryFolder.newFolder())
        try { store.save(manifest().copy(fileName = "../private.txt")); fail("Unsafe name accepted") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun expiresOldRecords() {
        val store = ResumeManifestStore(temporaryFolder.newFolder(), retentionMillis = 1_000L)
        val old = manifest(updated = 1_000L)
        store.save(old)
        assertEquals(1, store.cleanupExpired(nowMillis = 3_000L))
        assertNull(store.load(old.transferId))
    }

    @Test fun rejectsNonCanonicalUppercaseTransferId() {
        val store = ResumeManifestStore(temporaryFolder.newFolder())
        val uppercaseId = UUID.randomUUID().toString().uppercase()
        assertNull(store.load(uppercaseId))
        try { store.save(manifest(id = uppercaseId)); fail("Uppercase transfer ID accepted") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun persistsCompletedFileState() {
        val store = ResumeManifestStore(temporaryFolder.newFolder())
        val completed = manifest().copy(
            committedOffset = manifest().fileSize,
            completed = true,
            completedFileName = "পরীক্ষা.pdf"
        )
        store.save(completed)
        assertEquals(completed, store.load(completed.transferId))
    }

    @Test fun rejectsCompletedManifestWithPartialOffset() {
        val store = ResumeManifestStore(temporaryFolder.newFolder())
        try {
            store.save(manifest().copy(completed = true, completedFileName = "done.bin"))
            fail("Completed manifest with partial offset accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun rejectsCompletedManifestWithUnsafeFinalName() {
        val store = ResumeManifestStore(temporaryFolder.newFolder())
        try {
            store.save(manifest().copy(
                committedOffset = manifest().fileSize,
                completed = true,
                completedFileName = "../outside.bin"
            ))
            fail("Unsafe completed filename accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun rejectsMalformedSourceDigest() {
        val store = ResumeManifestStore(temporaryFolder.newFolder())
        try {
            store.save(manifest().copy(sourceSha256Hex = "not-a-digest"))
            fail("Malformed source digest accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun rejectsMalformedPartialFileUuid() {
        val store = ResumeManifestStore(temporaryFolder.newFolder())
        try {
            store.save(manifest().copy(partialFileName = ".xfergo-not-a-uuid.part"))
            fail("Malformed partial filename accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun discardsTruncatedManifest() {
        val directory = temporaryFolder.newFolder()
        val store = ResumeManifestStore(directory)
        val id = UUID.randomUUID().toString()
        java.io.File(directory, "$id.xferresume").writeBytes(byteArrayOf(0x58, 0x46, 0x52))
        assertNull(store.load(id))
        assertFalse(java.io.File(directory, "$id.xferresume").exists())
    }

    @Test fun enforcesIncompleteRecordLimit() {
        val directory = temporaryFolder.newFolder()
        val store = ResumeManifestStore(directory, maxRecords = 1)
        store.save(manifest())
        try { store.save(manifest()); fail("Record limit was not enforced") }
        catch (_: IllegalStateException) { }
    }

    @Test fun deletesSelectedRecord() {
        val store = ResumeManifestStore(temporaryFolder.newFolder())
        val saved = manifest()
        store.save(saved)
        store.delete(saved.transferId)
        assertNull(store.load(saved.transferId))
    }
}
