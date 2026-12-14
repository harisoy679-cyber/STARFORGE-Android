package org.starforge.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

object Raw16DemosaicManager {

    private const val CACHE_PREFIX = "starforge_raw16_cache_"
    private const val MAX_CACHE_BYTES = 1536L * 1024L * 1024L
    // Amortize directory-wide LRU scans; scanning/sorting after every decoded
    // frame causes avoidable metadata I/O in long (100+ frame) sessions.
    private val cacheTrimCounter = AtomicInteger(0)
    private const val CACHE_TRIM_INTERVAL = 8

    private fun sourceKey(context: Context, uri: Uri): String {
        var size = -1L
        var modified = -1L
        var name = uri.lastPathSegment.orEmpty()
        try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE, "last_modified"),
                null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val modifiedIndex = cursor.getColumnIndex("last_modified")
                    if (nameIndex >= 0) name = cursor.getString(nameIndex).orEmpty()
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                    if (modifiedIndex >= 0 && !cursor.isNull(modifiedIndex)) modified = cursor.getLong(modifiedIndex)
                }
            }
        } catch (_: Exception) { }
        val raw = "${uri}|$name|$size|$modified"
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    /** Returns an already decoded RAW16 cache entry without changing its timestamp. */
    fun cachedPpm(context: Context, uri: Uri): File? {
        return try {
            File(File(context.cacheDir, "raw16"), CACHE_PREFIX + sourceKey(context, uri) + ".ppm")
                .takeIf { it.isFile && it.length() > 0L }
        } catch (_: Exception) { null }
    }

    private fun trimCache(directory: File, keep: File, inUse: Collection<File>) {
        if (cacheTrimCounter.incrementAndGet() % CACHE_TRIM_INTERVAL != 0) return
        // List cache entries once. Most sessions remain below the limit, so do
        // not canonicalize and sort every entry unless eviction is actually needed.
        val cacheFiles = directory.listFiles()?.filter {
            it.isFile && it.name.startsWith(CACHE_PREFIX)
        } ?: return
        var total = cacheFiles.sumOf { it.length() }
        if (total <= MAX_CACHE_BYTES) return

        val protectedPaths = (inUse + keep).mapNotNull {
            try { it.canonicalPath } catch (_: Exception) { null }
        }.toSet()
        val evictionCandidates = cacheFiles.filter {
            try { it.canonicalPath !in protectedPaths } catch (_: Exception) { true }
        }.sortedBy { it.lastModified() }
        for (file in evictionCandidates) {
            if (total <= MAX_CACHE_BYTES) break
            val size = file.length()
            if (file.delete()) total -= size
        }
    }

    fun convert(context: Context, uri: Uri, inUse: Collection<File> = emptyList()): Result<File> {
        var inputFile: File? = null
        var outputFile: File? = null
        var cacheFile: File? = null

        return try {
            val cacheDir = File(context.cacheDir, "raw16")
            if (!cacheDir.exists() && !cacheDir.mkdirs()) {
                throw Exception("Tidak dapat membuat cache RAW16")
            }
            cacheFile = File(cacheDir, CACHE_PREFIX + sourceKey(context, uri) + ".ppm")
            if (cacheFile.isFile && cacheFile.length() > 0L) {
                // Do not mutate the decoded file timestamp: calibration-master
                // cache fingerprints include file metadata and must remain stable
                // across runs for unchanged DNG sources.
                return Result.success(cacheFile)
            }

            inputFile = File.createTempFile("starforge_raw16_input_", ".dng", context.cacheDir)
            context.contentResolver.openInputStream(uri)?.use { input ->
                inputFile.outputStream().use { output -> input.copyTo(output, 1024 * 1024) }
            } ?: throw Exception("Tidak dapat membuka file DNG")
            if (inputFile.length() <= 0L) throw Exception("File DNG kosong")

            outputFile = File.createTempFile("starforge_rgb16_work_", ".ppm", cacheDir)
            val response = NativeBridge.demosaicRawToPpm16(
                inputFile.absolutePath, outputFile.absolutePath
            )
            if (!response.startsWith("OK|")) throw Exception(response)
            if (!outputFile.isFile || outputFile.length() <= 0L) {
                throw Exception("File PPM16 tidak ditemukan")
            }
            if (cacheFile.exists() && !cacheFile.delete()) {
                throw Exception("Tidak dapat mengganti cache RAW16 lama")
            }
            if (!outputFile.renameTo(cacheFile)) {
                outputFile.copyTo(cacheFile, overwrite = true)
                outputFile.delete()
            }
            trimCache(cacheDir, cacheFile, inUse)
            Result.success(cacheFile)
        } catch (error: Exception) {
            outputFile?.delete()
            cacheFile?.takeIf { it.length() <= 0L }?.delete()
            Result.failure(error)
        } catch (error: UnsatisfiedLinkError) {
            outputFile?.delete()
            Result.failure(Exception("Native RAW16 tidak tersedia"))
        } finally {
            inputFile?.delete()
            outputFile?.delete()
        }
    }
}
