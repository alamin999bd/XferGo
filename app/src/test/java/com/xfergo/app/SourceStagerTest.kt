package com.xfergo.app

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SourceStagerTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun stagesAndHashesExactBytes() {
        val bytes = "XferGo বাংলা source".toByteArray(Charsets.UTF_8)
        val stager = SourceStager(temporaryFolder.newFolder(), maxCacheBytes = 1024L, reserveFreeBytes = 0L)
        val staged = stager.stage("পরীক্ষা.txt", bytes.size.toLong(), ByteArrayInputStream(bytes))
        assertTrue(staged.file.isFile)
        assertArrayEquals(bytes, staged.file.readBytes())
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(bytes), staged.sha256)
        stager.delete(staged)
        assertFalse(staged.file.exists())
    }

    @Test fun rejectsShortSourceAndRemovesPartialFile() {
        val root = temporaryFolder.newFolder()
        val stager = SourceStager(root, maxCacheBytes = 1024L, reserveFreeBytes = 0L)
        try {
            stager.stage("short.bin", 10L, ByteArrayInputStream(byteArrayOf(1, 2, 3)))
            fail("Short source accepted")
        } catch (_: IllegalArgumentException) { }
        assertEquals(0, java.io.File(root, "xfergo-staging").listFiles()?.size ?: 0)
    }

    @Test fun rejectsLongSourceAndRemovesPartialFile() {
        val root = temporaryFolder.newFolder()
        val stager = SourceStager(root, maxCacheBytes = 1024L, reserveFreeBytes = 0L)
        try {
            stager.stage("long.bin", 2L, ByteArrayInputStream(byteArrayOf(1, 2, 3)))
            fail("Long source accepted")
        } catch (_: IllegalArgumentException) { }
        assertEquals(0, java.io.File(root, "xfergo-staging").listFiles()?.size ?: 0)
    }

    @Test fun enforcesCacheQuotaBeforeCopy() {
        val root = temporaryFolder.newFolder()
        val stager = SourceStager(root, maxCacheBytes = 2L, reserveFreeBytes = 0L)
        try {
            stager.stage("too-large.bin", 3L, ByteArrayInputStream(byteArrayOf(1, 2, 3)))
            fail("Cache quota was ignored")
        } catch (_: IllegalArgumentException) { }
        assertEquals(0, java.io.File(root, "xfergo-staging").listFiles()?.size ?: 0)
    }

    @Test fun cancellationRemovesTemporaryCopy() {
        val root = temporaryFolder.newFolder()
        val stager = SourceStager(root, maxCacheBytes = 1024L, reserveFreeBytes = 0L)
        try {
            stager.stage("cancel.bin", 3L, ByteArrayInputStream(byteArrayOf(1, 2, 3))) {
                throw InterruptedException("cancelled")
            }
            fail("Cancellation was ignored")
        } catch (_: InterruptedException) { }
        assertEquals(0, java.io.File(root, "xfergo-staging").listFiles()?.size ?: 0)
    }
}
