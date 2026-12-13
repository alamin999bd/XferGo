package com.xfergo.app

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

internal data class RemoteSenderSourceRecord(
    val name: String,
    val size: Long,
    val stagedFileName: String,
    val sha256Hex: String
)

internal data class RemoteSenderSessionRecord(
    val transferId: String,
    val remotePeerFingerprint: String,
    val manifestSha256: String,
    val createdAtMillis: Long,
    val sources: List<RemoteSenderSourceRecord>
)

/**
 * Durable metadata for remote sender staging. It does not reconnect or authorize
 * a peer; callers must obtain fresh receiver approval and compare the newly
 * established DTLS fingerprint before using a saved session.
 */
internal class RemoteSenderResumeStore(
    private val recordsDirectory: File,
    private val stagingDirectory: File,
    private val maxRecords: Int = 20,
    private val retentionMillis: Long = 7L * 24L * 60L * 60L * 1000L
) {
    init {
        require(maxRecords in 1..100)
        require(retentionMillis > 0L)
        if (!recordsDirectory.exists() && !recordsDirectory.mkdirs()) error("Could not create remote sender records")
        require(recordsDirectory.isDirectory)
        if (!stagingDirectory.exists() && !stagingDirectory.mkdirs()) error("Could not create remote staging directory")
        require(stagingDirectory.isDirectory)
    }

    @Synchronized
    fun save(
        manifest: RemoteTransferManifest.Manifest,
        remotePeerFingerprint: String,
        stagedSources: List<SourceStager.StagedSource>,
        nowMillis: Long = System.currentTimeMillis()
    ): RemoteSenderSessionRecord {
        validateFingerprint(remotePeerFingerprint)
        require(nowMillis > 0L)
        require(stagedSources.size == manifest.files.size)
        val sources = stagedSources.mapIndexed { index, staged ->
            val entry = manifest.files[index]
            require(staged.name == entry.name && staged.size == entry.size)
            val digest = staged.sha256.joinToString("") { "%02x".format(it) }
            require(digest == entry.sha256)
            val canonicalRoot = stagingDirectory.canonicalFile
            val canonicalFile = staged.file.canonicalFile
            require(canonicalFile.parentFile == canonicalRoot && canonicalFile.isFile)
            require(canonicalFile.name.matches(STAGED_NAME))
            RemoteSenderSourceRecord(staged.name, staged.size, canonicalFile.name, digest)
        }
        val record = RemoteSenderSessionRecord(
            manifest.transferId,
            remotePeerFingerprint.lowercase().replace(":", ""),
            sha256(RemoteTransferManifest.encode(manifest)),
            nowMillis,
            sources
        )
        validate(record)
        cleanupExpired(nowMillis)
        val target = recordFile(record.transferId)
        if (!target.exists() && recordFiles().size >= maxRecords) error("Too many saved remote transfers")
        val temp = File(recordsDirectory, ".${record.transferId}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temp).use { raw ->
                DataOutputStream(raw).use { out ->
                    out.writeInt(MAGIC)
                    out.writeInt(VERSION)
                    out.writeUTF(record.transferId)
                    out.writeUTF(record.remotePeerFingerprint)
                    out.writeUTF(record.manifestSha256)
                    out.writeLong(record.createdAtMillis)
                    out.writeInt(record.sources.size)
                    record.sources.forEach { source ->
                        out.writeUTF(source.name)
                        out.writeLong(source.size)
                        out.writeUTF(source.stagedFileName)
                        out.writeUTF(source.sha256Hex)
                    }
                    out.flush()
                    raw.fd.sync()
                }
            }
            Files.move(temp.toPath(), target.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            if (temp.exists()) temp.delete()
        }
        return record
    }

    @Synchronized
    fun load(transferId: String): RemoteSenderSessionRecord? {
        if (!isCanonicalUuid(transferId)) return null
        val file = recordFile(transferId)
        if (!file.isFile) return null
        return try {
            DataInputStream(FileInputStream(file)).use { input ->
                require(input.readInt() == MAGIC && input.readInt() == VERSION)
                val id = input.readUTF()
                val fingerprint = input.readUTF()
                val digest = input.readUTF()
                val created = input.readLong()
                val count = input.readInt()
                require(count in 1..RemoteTransferManifest.MAX_FILES)
                val sources = List(count) {
                    RemoteSenderSourceRecord(input.readUTF(), input.readLong(), input.readUTF(), input.readUTF())
                }
                require(input.read() == -1)
                RemoteSenderSessionRecord(id, fingerprint, digest, created, sources).also {
                    validate(it)
                    require(it.transferId == transferId)
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    data class RestoredSession(
        val manifest: RemoteTransferManifest.Manifest,
        val stagedSources: List<SourceStager.StagedSource>,
        val remotePeerFingerprint: String,
        val createdAtMillis: Long
    )

    /** Enumerate unexpired saved records for a future resume/discovery UI. */
    @Synchronized
    fun loadPendingRecords(nowMillis: Long = System.currentTimeMillis()): List<RemoteSenderSessionRecord> {
        cleanupExpired(nowMillis)
        return recordFiles().mapNotNull { file ->
            val id = file.name.removeSuffix(EXTENSION)
            load(id)
        }.sortedByDescending { it.createdAtMillis }
    }

    /** Rebuild the immutable manifest and staged-source handles after process restart. */
    @Synchronized
    fun restore(
        transferId: String,
        newlyEstablishedPeerFingerprint: String
    ): RestoredSession? {
        val record = load(transferId) ?: return null
        val manifest = RemoteTransferManifest.Manifest(
            record.transferId,
            record.sources.map { source ->
                RemoteTransferManifest.FileEntry(source.name, source.size, source.sha256Hex)
            }
        )
        if (!verify(record, manifest, newlyEstablishedPeerFingerprint)) return null
        val root = stagingDirectory.canonicalFile
        val staged = record.sources.map { source ->
            val file = File(root, source.stagedFileName).canonicalFile
            SourceStager.StagedSource(
                source.name,
                source.size,
                file,
                source.sha256Hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            )
        }
        return RestoredSession(manifest, staged, record.remotePeerFingerprint, record.createdAtMillis)
    }

    /** Verify peer identity, canonical manifest and every immutable staged source before reuse. */
    fun verify(
        record: RemoteSenderSessionRecord,
        manifest: RemoteTransferManifest.Manifest,
        newlyEstablishedPeerFingerprint: String
    ): Boolean = runCatching {
        validate(record)
        validateFingerprint(newlyEstablishedPeerFingerprint)
        require(record.remotePeerFingerprint == newlyEstablishedPeerFingerprint.lowercase().replace(":", ""))
        require(record.transferId == manifest.transferId)
        require(record.manifestSha256 == sha256(RemoteTransferManifest.encode(manifest)))
        require(record.sources.size == manifest.files.size)
        val root = stagingDirectory.canonicalFile
        record.sources.forEachIndexed { index, source ->
            val entry = manifest.files[index]
            require(source.name == entry.name && source.size == entry.size && source.sha256Hex == entry.sha256)
            val staged = File(root, source.stagedFileName).canonicalFile
            require(staged.parentFile == root && staged.isFile && staged.length() == source.size)
            require(hashFile(staged) == source.sha256Hex)
        }
        true
    }.getOrDefault(false)

    @Synchronized
    fun delete(transferId: String, deleteStagedSources: Boolean = true): Boolean {
        if (!isCanonicalUuid(transferId)) return false
        val record = load(transferId)
        if (deleteStagedSources && record != null) deleteOwnedSources(record)
        val file = recordFile(transferId)
        return !file.exists() || file.delete()
    }

    @Synchronized
    fun cleanupExpired(nowMillis: Long = System.currentTimeMillis()): Int {
        var removed = 0
        recordFiles().forEach { file ->
            val record = load(file.name.removeSuffix(EXTENSION))
            if (record == null || nowMillis < record.createdAtMillis ||
                nowMillis - record.createdAtMillis > retentionMillis) {
                if (record != null) deleteOwnedSources(record)
                if (file.exists() && file.delete()) removed++
            }
        }
        recordsDirectory.listFiles()?.filter {
            it.isFile && it.name.startsWith(".") && it.name.endsWith(".tmp") &&
                nowMillis >= it.lastModified() && nowMillis - it.lastModified() > TEMP_MAX_AGE
        }?.forEach { runCatching { it.delete() } }
        return removed
    }

    private fun deleteOwnedSources(record: RemoteSenderSessionRecord) {
        val root = runCatching { stagingDirectory.canonicalFile }.getOrNull() ?: return
        record.sources.forEach { source ->
            if (source.stagedFileName.matches(STAGED_NAME)) {
                val file = runCatching { File(root, source.stagedFileName).canonicalFile }.getOrNull()
                if (file?.parentFile == root) runCatching { file.delete() }
            }
        }
    }

    private fun validate(record: RemoteSenderSessionRecord) {
        require(isCanonicalUuid(record.transferId))
        validateFingerprint(record.remotePeerFingerprint)
        require(record.manifestSha256.matches(Regex("[0-9a-f]{64}")))
        require(record.createdAtMillis > 0L)
        require(record.sources.size in 1..RemoteTransferManifest.MAX_FILES)
        record.sources.forEach { source ->
            require(source.name.isNotBlank() && source.name.length <= 240 &&
                !source.name.contains('/') && !source.name.contains('\\') &&
                source.name.none { it.code < 32 || it.code == 127 })
            require(source.size >= 0L)
            require(source.stagedFileName.matches(STAGED_NAME))
            require(source.sha256Hex.matches(Regex("[0-9a-f]{64}")))
        }
    }

    private fun validateFingerprint(value: String) {
        require(value.matches(Regex("(?i)[0-9a-f]{64}")) ||
            value.matches(Regex("(?i)([0-9a-f]{2}:){31}[0-9a-f]{2}"))) {
            "Invalid remote peer fingerprint"
        }
    }

    private fun hashFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun recordFile(id: String) = File(recordsDirectory, id + EXTENSION)
    private fun recordFiles() = recordsDirectory.listFiles()?.filter { it.isFile && it.name.endsWith(EXTENSION) } ?: emptyList()
    private fun isCanonicalUuid(value: String) =
        value == value.lowercase() && runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

    companion object {
        private const val MAGIC = 0x58465253
        private const val VERSION = 1
        private const val EXTENSION = ".xferremote"
        private const val TEMP_MAX_AGE = 60L * 60L * 1000L
        private val STAGED_NAME = Regex("""\.xfergo-source-[0-9a-f-]{36}\.bin""")
    }
}
