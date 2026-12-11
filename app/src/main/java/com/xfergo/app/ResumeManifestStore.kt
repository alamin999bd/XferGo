package com.xfergo.app

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Private metadata store. It does not authorize peers or resume transfers by itself. */
data class ResumeManifest(
    val transferId: String,
    val fileIndex: Int,
    val fileName: String,
    val fileSize: Long,
    val committedOffset: Long,
    val receiverFingerprint: String,
    val partialFileName: String,
    val updatedAtMillis: Long,
    val sourceSha256Hex: String = "0".repeat(64),
    val completed: Boolean = false,
    val completedFileName: String = ""
)

class ResumeManifestStore(
    private val directory: File,
    private val maxRecords: Int = DEFAULT_MAX_RECORDS,
    private val retentionMillis: Long = DEFAULT_RETENTION_MILLIS,
    private val atomicReplace: (File, File) -> Unit = { temp, target ->
        Files.move(temp.toPath(), target.toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
) {
    init {
        require(maxRecords in 1..100)
        require(retentionMillis > 0L)
        if (!directory.exists() && !directory.mkdirs()) error("Could not create resume metadata directory")
        require(directory.isDirectory) { "Resume metadata path is not a directory" }
    }

    @Synchronized
    fun save(manifest: ResumeManifest) {
        validate(manifest)
        cleanupExpired()
        val target = manifestFile(manifest.transferId)
        if (!target.exists() && recordFiles().size >= maxRecords) {
            error("Too many incomplete transfers; cancel an old transfer first")
        }
        val temp = File(directory, ".${manifest.transferId}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temp).use { raw ->
                val out = DataOutputStream(raw)
                out.writeInt(MAGIC)
                out.writeInt(FORMAT_VERSION)
                out.writeUTF(manifest.transferId)
                out.writeInt(manifest.fileIndex)
                out.writeUTF(manifest.fileName)
                out.writeLong(manifest.fileSize)
                out.writeLong(manifest.committedOffset)
                out.writeUTF(manifest.receiverFingerprint)
                out.writeUTF(manifest.partialFileName)
                out.writeLong(manifest.updatedAtMillis)
                out.writeUTF(manifest.sourceSha256Hex)
                out.writeBoolean(manifest.completed)
                out.writeUTF(manifest.completedFileName)
                out.flush()
                raw.fd.sync()
            }
            atomicReplace(temp, target)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    @Synchronized
    fun load(transferId: String): ResumeManifest? {
        if (!isUuid(transferId)) return null
        val file = manifestFile(transferId)
        if (!file.isFile) return null
        return try {
            DataInputStream(FileInputStream(file)).use { input ->
                require(input.readInt() == MAGIC)
                require(input.readInt() == FORMAT_VERSION)
                val value = ResumeManifest(
                    input.readUTF(), input.readInt(), input.readUTF(), input.readLong(),
                    input.readLong(), input.readUTF(), input.readUTF(), input.readLong(), input.readUTF(),
                    input.readBoolean(), input.readUTF()
                )
                require(input.read() == -1)
                validate(value)
                require(value.transferId == transferId)
                value
            }
        } catch (_: Exception) {
            runCatching { file.delete() }
            null
        }
    }

    @Synchronized
    fun delete(transferId: String) {
        if (isUuid(transferId)) runCatching { manifestFile(transferId).delete() }
    }

    @Synchronized
    fun cleanupExpired(nowMillis: Long = System.currentTimeMillis()): Int {
        var removed = 0
        recordFiles().forEach { file ->
            val value = load(file.name.removeSuffix(EXTENSION))
            if (value == null || nowMillis < value.updatedAtMillis ||
                nowMillis - value.updatedAtMillis > retentionMillis) {
                if (file.exists() && file.delete()) removed++
            }
        }
        directory.listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith(".") && file.name.endsWith(".tmp") &&
                nowMillis - file.lastModified() > TEMP_FILE_MAX_AGE_MILLIS) {
                runCatching { file.delete() }
            }
        }
        return removed
    }

    private fun validate(m: ResumeManifest) {
        require(isUuid(m.transferId)) { "Invalid transfer ID" }
        require(m.fileIndex in 0..99) { "Invalid file index" }
        require(m.fileName.isNotBlank() && m.fileName.length <= 240) { "Invalid file name" }
        require(!m.fileName.contains('/') && !m.fileName.contains('\\') &&
            m.fileName.none { it.code < 32 || it.code == 127 }) { "Unsafe file name" }
        require(m.fileSize >= 0L && m.committedOffset in 0L..m.fileSize) { "Invalid resume offset" }
        require(m.receiverFingerprint.length in 32..128 &&
            m.receiverFingerprint.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' }) {
            "Invalid receiver fingerprint"
        }
        require(m.partialFileName.matches(Regex("""\.xfergo-[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\.part""", RegexOption.IGNORE_CASE))) {
            "Invalid partial file name"
        }
        require(m.updatedAtMillis > 0L) { "Invalid manifest timestamp" }
        require(m.sourceSha256Hex.matches(Regex("[0-9a-f]{64}"))) { "Invalid source digest" }
        if (m.completed) {
            require(m.committedOffset == m.fileSize) { "Completed file has an incomplete offset" }
            require(m.completedFileName.isNotBlank() && m.completedFileName.length <= 240 &&
                !m.completedFileName.contains('/') && !m.completedFileName.contains('\\') &&
                m.completedFileName.none { it.code < 32 || it.code == 127 }) { "Invalid completed file name" }
        } else require(m.completedFileName.isEmpty()) { "Unexpected completed file name" }
    }

    private fun manifestFile(id: String) = File(directory, id + EXTENSION)
    private fun recordFiles() = directory.listFiles()?.filter {
        it.isFile && it.name.endsWith(EXTENSION)
    } ?: emptyList()

    private fun isUuid(value: String): Boolean =
        value == value.lowercase() && runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

    companion object {
        private const val MAGIC = 0x58465231
        private const val FORMAT_VERSION = 3
        private const val EXTENSION = ".xferresume"
        private const val DEFAULT_MAX_RECORDS = 20
        private const val DEFAULT_RETENTION_MILLIS = 7L * 24L * 60L * 60L * 1000L
        private const val TEMP_FILE_MAX_AGE_MILLIS = 60L * 60L * 1000L
    }
}
