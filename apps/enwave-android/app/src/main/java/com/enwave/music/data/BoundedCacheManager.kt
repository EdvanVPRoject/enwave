package com.enwave.music.data

import java.io.File

/**
 * B6 Bounded Disk LRU Cache for temporary artwork and catalog data.
 * Evicts least-recently-used files when total size exceeds [maxBytes].
 * Strictly refuses to delete or modify any file inside [protectedDirs] (such as explicit offline downloads).
 */
class BoundedCacheManager(
    private val cacheDir: File,
    val maxBytes: Long = DEFAULT_MAX_CACHE_BYTES,
    private val protectedDirs: Set<File> = emptySet()
) {
    companion object {
        const val DEFAULT_MAX_CACHE_BYTES: Long = 64L * 1024L * 1024L // 64 MB

        fun formatBytesShort(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe < 1024L -> "$safe B"
                safe < 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f KB", safe / 1024.0)
                else -> String.format(java.util.Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
            }
        }
    }

    private fun isProtected(file: File): Boolean {
        val canonicalTarget = try { file.canonicalPath } catch (_: Throwable) { file.absolutePath }
        return protectedDirs.any { dir ->
            val canonicalDir = try { dir.canonicalPath } catch (_: Throwable) { dir.absolutePath }
            canonicalTarget == canonicalDir ||
                canonicalTarget.startsWith(canonicalDir + File.separator)
        }
    }

    private fun collectCacheFiles(): List<File> {
        if (!cacheDir.exists() || !cacheDir.isDirectory) return emptyList()
        val files = mutableListOf<File>()
        fun walk(dir: File) {
            if (isProtected(dir)) return
            val children = dir.listFiles() ?: return
            for (child in children) {
                if (isProtected(child)) continue
                if (child.isDirectory) walk(child) else if (child.isFile) files.add(child)
            }
        }
        walk(cacheDir)
        return files
    }

    fun currentSizeBytes(): Long = collectCacheFiles().sumOf { it.length().coerceAtLeast(0L) }

    fun put(key: String, bytes: ByteArray, nowMs: Long = System.currentTimeMillis()): File {
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val safeName = key.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(120).ifBlank { "entry" }
        val file = File(cacheDir, safeName)
        if (isProtected(file)) {
            throw IllegalArgumentException("Refusing to write cache entry inside protected directory")
        }
        file.writeBytes(bytes)
        file.setLastModified(nowMs)
        trimToBudget()
        return file
    }

    fun get(key: String, nowMs: Long = System.currentTimeMillis()): File? {
        val safeName = key.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(120).ifBlank { "entry" }
        val file = File(cacheDir, safeName)
        if (!file.exists() || !file.isFile || isProtected(file)) return null
        file.setLastModified(nowMs)
        return file
    }

    /**
     * Evicts oldest last-modified temporary files until total size <= [maxBytes].
     * Returns count of evicted files.
     */
    fun trimToBudget(): Int {
        val files = collectCacheFiles().sortedBy { it.lastModified() }
        var total = files.sumOf { it.length().coerceAtLeast(0L) }
        if (total <= maxBytes) return 0
        var evicted = 0
        for (file in files) {
            if (total <= maxBytes) break
            val size = file.length().coerceAtLeast(0L)
            if (file.delete()) {
                total = (total - size).coerceAtLeast(0L)
                evicted++
            }
        }
        return evicted
    }

    /**
     * Explicitly clears all temporary cache files while preserving any protected download directories.
     * Returns total freed bytes.
     */
    fun clearTemporaryCache(): Long {
        val files = collectCacheFiles()
        var freed = 0L
        for (file in files) {
            if (isProtected(file)) continue
            val sz = file.length().coerceAtLeast(0L)
            if (file.delete()) {
                freed += sz
            }
        }
        return freed
    }
}
