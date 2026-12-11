package com.xfergo.app

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

internal data class SenderResumeSource(
    val name: String,
    val size: Long,
    val stagedFileName: String,
    val sha256Hex: String
)

internal data class SenderResumeSession(
    val transferId: String,
    val receiverFingerprint: String,
    val host: String,
    val port: Int,
    val createdAtMillis: Long,
    val sources: List<SenderResumeSource>
)

/** Persistent sender-side identity for a staged transfer; does not itself reconnect. */
internal class SenderResumeStore(
    private val directory: File,
    private val maxRecords: Int = 20,
    private val retentionMillis: Long = 7L * 24L * 60L * 60L * 1000L
) {
    init {
        require(maxRecords in 1..100)
        require(retentionMillis > 0L)
        if (!directory.exists() && !directory.mkdirs()) error("Could not create sender resume directory")
        require(directory.isDirectory) { "Sender resume path is not a directory" }
    }

    @Synchronized
    fun save(session: SenderResumeSession) {
        validate(session)
        cleanupExpired()
        val target = recordFile(session.transferId)
        if (!target.exists() && recordFiles().size >= maxRecords) {
            error("Too many pending sender transfers; remove an old transfer first")
        }
        val temp = File(directory, ".${session.transferId}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temp).use { raw ->
                val out = DataOutputStream(raw)
                out.writeInt(MAGIC)
                out.writeInt(VERSION)
                out.writeUTF(session.transferId)
                out.writeUTF(session.receiverFingerprint)
                out.writeUTF(session.host)
                out.writeInt(session.port)
                out.writeLong(session.createdAtMillis)
                out.writeInt(session.sources.size)
                session.sources.forEach { source ->
                    out.writeUTF(source.name)
                    out.writeLong(source.size)
                    out.writeUTF(source.stagedFileName)
                    out.writeUTF(source.sha256Hex)
                }
                out.flush()
                raw.fd.sync()
            }
            Files.move(temp.toPath(), target.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    @Synchronized
    fun load(transferId: String): SenderResumeSession? {
        if (!isCanonicalUuid(transferId)) return null
        val file = recordFile(transferId)
        if (!file.isFile) return null
        return try {
            DataInputStream(FileInputStream(file)).use { input ->
                require(input.readInt() == MAGIC)
                require(input.readInt() == VERSION)
                val id = input.readUTF()
                val fingerprint = input.readUTF()
                val host = input.readUTF()
                val port = input.readInt()
                val created = input.readLong()
                val count = input.readInt()
                require(count in 1..100)
                val sources = List(count) {
                    SenderResumeSource(input.readUTF(), input.readLong(), input.readUTF(), input.readUTF())
                }
                require(input.read() == -1)
                SenderResumeSession(id, fingerprint, host, port, created, sources).also {
                    validate(it)
                    require(it.transferId == transferId)
                }
            }
        } catch (_: Exception) {
            runCatching { file.delete() }
            null
        }
    }

    @Synchronized
    fun list(): List<SenderResumeSession> {
        cleanupExpired()
        return recordFiles().mapNotNull { load(it.name.removeSuffix(EXT)) }
            .sortedByDescending { it.createdAtMillis }
    }

    @Synchronized
    fun delete(transferId: String) {
        if (isCanonicalUuid(transferId)) runCatching { recordFile(transferId).delete() }
    }

    @Synchronized
    fun cleanupExpired(nowMillis: Long = System.currentTimeMillis()): Int {
        var removed = 0
        recordFiles().forEach { file ->
            val session = load(file.name.removeSuffix(EXT))
            if (session == null || nowMillis < session.createdAtMillis ||
                nowMillis - session.createdAtMillis > retentionMillis) {
                if (file.exists() && file.delete()) removed++
            }
        }
        directory.listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith(".") && file.name.endsWith(".tmp") &&
                nowMillis - file.lastModified() > 60L * 60L * 1000L) runCatching { file.delete() }
        }
        return removed
    }

    private fun validate(s: SenderResumeSession) {
        require(isCanonicalUuid(s.transferId)) { "Invalid sender transfer ID" }
        require(s.receiverFingerprint.length in 32..128 &&
            s.receiverFingerprint.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' }) {
            "Invalid receiver fingerprint"
        }
        require(s.host.isNotBlank() && s.host.length <= 255 &&
            s.host.none { it.code < 33 || it.code == 127 }) { "Invalid receiver host" }
        require(s.port in 1..65535) { "Invalid receiver port" }
        require(s.createdAtMillis > 0L)
        require(s.sources.size in 1..100)
        s.sources.forEach { source ->
            require(source.name.isNotBlank() && source.name.length <= 240 &&
                !source.name.contains('/') && !source.name.contains('\\') &&
                source.name.none { it.code < 32 || it.code == 127 }) { "Unsafe source name" }
            require(source.size >= 0L)
            require(source.stagedFileName.matches(Regex("""\.xfergo-source-[0-9a-f-]{36}\.bin"""))) {
                "Invalid staged source file name"
            }
            require(source.sha256Hex.matches(Regex("""[0-9a-f]{64}"""))) { "Invalid staged source digest" }
        }
    }

    private fun recordFile(id: String) = File(directory, id + EXT)
    private fun recordFiles() = directory.listFiles()?.filter { it.isFile && it.name.endsWith(EXT) } ?: emptyList()
    private fun isCanonicalUuid(value: String): Boolean =
        value == value.lowercase() && runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

    companion object {
        private const val MAGIC = 0x58465331
        private const val VERSION = 1
        private const val EXT = ".xfersender"
    }
}
