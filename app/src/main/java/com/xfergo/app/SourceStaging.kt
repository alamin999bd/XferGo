package com.xfergo.app

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Immutable app-private snapshots of picker streams for safe future resume. */
internal class SourceStager(
    cacheDirectory: File,
    private val maxCacheBytes: Long = DEFAULT_MAX_CACHE_BYTES,
    private val reserveFreeBytes: Long = DEFAULT_RESERVE_FREE_BYTES
) {
    private val directory = File(cacheDirectory, "xfergo-staging")

    init {
        require(maxCacheBytes > 0L)
        require(reserveFreeBytes >= 0L)
        if (!directory.exists() && !directory.mkdirs()) error("Could not create XferGo staging cache")
        require(directory.isDirectory) { "XferGo staging cache is not a directory" }
    }

    data class StagedSource(val name: String, val size: Long, val file: File, val sha256: ByteArray)

    @Synchronized
    fun stage(name: String, declaredSize: Long, source: InputStream, ensureActive: () -> Unit = {}): StagedSource {
        require(name.isNotBlank() && name.length <= 240) { "Invalid source name" }
        require(declaredSize >= 0L) { "Invalid source size" }
        cleanupExpired()
        val used = directory.listFiles()?.filter { it.isFile }?.fold(0L) { total, file ->
            Math.addExact(total, file.length())
        } ?: 0L
        val required = Math.addExact(used, declaredSize)
        require(required <= maxCacheBytes) {
            "Staging cache limit exceeded. Need \${formatBytes(required)}, limit \${formatBytes(maxCacheBytes)}."
        }
        val usable = directory.usableSpace
        val requiredWithReserve = Math.addExact(declaredSize, reserveFreeBytes)
        require(usable >= requiredWithReserve) {
            "Not enough free storage to prepare $name. Need \${formatBytes(requiredWithReserve)}, available \${formatBytes(usable)}."
        }

        val id = UUID.randomUUID().toString()
        val temporary = File(directory, ".xfergo-stage-$id.tmp")
        val target = File(directory, ".xfergo-source-$id.bin")
        val digest = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        val buffer = ByteArray(BUFFER_SIZE)
        return try {
            source.use { input ->
                FileOutputStream(temporary).use { raw ->
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        require(read > 0) { "Source stream returned no data" }
                        copied = Math.addExact(copied, read.toLong())
                        require(copied <= declaredSize) { "Source is larger than its declared size: $name" }
                        raw.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                    }
                    require(copied == declaredSize) {
                        "Source size changed while preparing $name. Expected $declaredSize bytes, read $copied."
                    }
                    raw.flush()
                    raw.fd.sync()
                }
            }
            ensureActive()
            require(temporary.renameTo(target)) { "Could not finalize staged source: $name" }
            target.setLastModified(System.currentTimeMillis())
            StagedSource(name, copied, target, digest.digest())
        } catch (error: Exception) {
            runCatching { source.close() }
            runCatching { temporary.delete() }
            runCatching { target.delete() }
            throw error
        }
    }

    @Synchronized
    fun delete(staged: StagedSource) {
        if (staged.file.parentFile?.canonicalFile == directory.canonicalFile &&
            staged.file.name.matches(Regex("""\.xfergo-source-[0-9a-f-]{36}\.bin"""))
        ) runCatching { staged.file.delete() }
    }

    @Synchronized
    fun cleanupExpired(nowMillis: Long = System.currentTimeMillis()): Int {
        val cutoff = nowMillis - TimeUnit.HOURS.toMillis(STALE_AFTER_HOURS)
        var removed = 0
        directory.listFiles()?.forEach { file ->
            if (file.isFile &&
                (file.name.matches(Regex("""\.xfergo-source-[0-9a-f-]{36}\.bin""")) ||
                    file.name.matches(Regex("""\.xfergo-stage-[0-9a-f-]{36}\.tmp"""))) &&
                file.lastModified() < cutoff
            ) if (runCatching { file.delete() }.getOrDefault(false)) removed++
        }
        return removed
    }

    private fun formatBytes(value: Long): String = when {
        value >= 1024L * 1024L * 1024L -> String.format(java.util.Locale.ROOT, "%.2f GB", value / (1024.0 * 1024.0 * 1024.0))
        value >= 1024L * 1024L -> String.format(java.util.Locale.ROOT, "%.1f MB", value / (1024.0 * 1024.0))
        value >= 1024L -> String.format(java.util.Locale.ROOT, "%.1f KB", value / 1024.0)
        else -> "$value B"
    }

    companion object {
        const val DEFAULT_MAX_CACHE_BYTES = 2L * 1024L * 1024L * 1024L
        const val DEFAULT_RESERVE_FREE_BYTES = 16L * 1024L * 1024L
        private const val BUFFER_SIZE = 64 * 1024
        private const val STALE_AFTER_HOURS = 168L
    }
}
