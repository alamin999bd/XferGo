package com.xfergo.app

import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SenderResumeStoreTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private fun session(id: String = UUID.randomUUID().toString(), created: Long = System.currentTimeMillis()) =
        SenderResumeSession(
            id, "ab".repeat(32), "192.168.43.1", 43821, created,
            listOf(SenderResumeSource("বাংলা.pdf", 4096L,
                ".xfergo-source-${UUID.randomUUID()}.bin", "cd".repeat(32)))
        )

    @Test fun persistsAndLoadsStagedSourceIdentity() {
        val store = SenderResumeStore(temporaryFolder.newFolder())
        val expected = session()
        store.save(expected)
        assertEquals(expected, store.load(expected.transferId))
        assertEquals(1, store.list().size)
    }

    @Test fun rejectsUnsafeStagedFileName() {
        val store = SenderResumeStore(temporaryFolder.newFolder())
        val value = session().copy(sources = listOf(
            SenderResumeSource("safe.pdf", 10L, "../outside", "cd".repeat(32))
        ))
        try { store.save(value); fail("Unsafe staged path accepted") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun rejectsInvalidDigest() {
        val store = SenderResumeStore(temporaryFolder.newFolder())
        val value = session().copy(sources = listOf(
            SenderResumeSource("file.bin", 10L, ".xfergo-source-${UUID.randomUUID()}.bin", "xyz")
        ))
        try { store.save(value); fail("Invalid digest accepted") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun rejectsNonCanonicalTransferId() {
        val store = SenderResumeStore(temporaryFolder.newFolder())
        try { store.save(session(UUID.randomUUID().toString().uppercase())); fail("Uppercase ID accepted") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun expiresOldSessions() {
        val store = SenderResumeStore(temporaryFolder.newFolder(), retentionMillis = 1000L)
        val old = session(created = 1000L)
        store.save(old)
        assertEquals(1, store.cleanupExpired(nowMillis = 3000L))
        assertNull(store.load(old.transferId))
    }

    @Test fun enforcesRecordLimit() {
        val store = SenderResumeStore(temporaryFolder.newFolder(), maxRecords = 1)
        store.save(session())
        try { store.save(session()); fail("Record limit ignored") }
        catch (_: IllegalStateException) { }
    }

    @Test fun verifiesPersistedStagedSourceBytes() {
        val root = temporaryFolder.newFolder()
        val bytes = "XferGo immutable staged bytes".toByteArray()
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { byte -> "%02x".format(byte) }
        val fileName = ".xfergo-source-${UUID.randomUUID()}.bin"
        java.io.File(root, fileName).writeBytes(bytes)
        val value = session().copy(sources = listOf(
            SenderResumeSource("source.bin", bytes.size.toLong(), fileName, digest)
        ))
        val store = SenderResumeStore(temporaryFolder.newFolder())
        store.save(value)
        assertTrue(store.verifyStagedSources(root, value))
        java.io.File(root, fileName).appendBytes(byteArrayOf(9))
        assertFalse(store.verifyStagedSources(root, value))
    }

    @Test fun rejectsMissingStagedSource() {
        val root = temporaryFolder.newFolder()
        val value = session()
        val store = SenderResumeStore(temporaryFolder.newFolder())
        store.save(value)
        assertFalse(store.verifyStagedSources(root, value))
    }

    @Test fun deletesSession() {
        val store = SenderResumeStore(temporaryFolder.newFolder())
        val value = session()
        store.save(value)
        store.delete(value.transferId)
        assertNull(store.load(value.transferId))
    }
}
