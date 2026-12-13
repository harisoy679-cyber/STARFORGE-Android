package org.starforge.android

import java.io.File

/**
 * Streaming Stars / Starless layer operations.
 *
 * Files use raw interleaved RGB32F samples in linear-light space, with no
 * header. The JNI bridge reads and writes bounded tiles; it never loads a
 * complete image into a Kotlin ByteArray or FloatArray.
 */
object StarLayerManager {
    private const val MODE_EXTRACT_STARS = 0
    private const val MODE_COMPOSITE = 1
    const val DEFAULT_TILE_PIXELS = 65_536
    private const val MAX_IMAGE_PIXELS = 150_000_000L
    private const val MAX_TILE_PIXELS = 1_048_576

    private fun expectedRgb32fBytes(width: Int, height: Int): Long? {
        if (width <= 0 || height <= 0) return null
        val pixels = width.toLong() * height.toLong()
        if (pixels <= 0L || pixels > MAX_IMAGE_PIXELS) return null
        return pixels * 3L * 4L
    }

    private fun validTileSize(tilePixels: Int): Boolean =
        tilePixels in 1..MAX_TILE_PIXELS

    private fun validateRgb32f(file: File, width: Int, height: Int): String? {
        if (!file.isFile || file.length() <= 0L) return "File layer tidak ditemukan: ${file.name}"
        val expected = expectedRgb32fBytes(width, height)
            ?: return "Dimensi gambar tidak valid atau melebihi batas 150 megapiksel"
        if (file.length() != expected) {
            return "Ukuran file RGB32F tidak cocok dengan dimensi gambar: ${file.name}"
        }
        return null
    }

    /**
     * Creates a signed residual layer: stars = original - starless.
     * Negative values are preserved; do not convert this intermediate to an
     * unsigned image format before recomposition.
     */
    fun extractStars(
        original: File,
        starless: File,
        outputStars: File,
        width: Int,
        height: Int,
        tilePixels: Int = DEFAULT_TILE_PIXELS
    ): String {
        if (expectedRgb32fBytes(width, height) == null || !validTileSize(tilePixels)) return "ERROR|Dimensi atau ukuran tile tidak valid"
        validateRgb32f(original, width, height)?.let { return "ERROR|$it" }
        validateRgb32f(starless, width, height)?.let { return "ERROR|$it" }
        if (outputStars.canonicalFile == original.canonicalFile ||
            outputStars.canonicalFile == starless.canonicalFile) return "ERROR|File output harus berbeda dari input"
        outputStars.parentFile?.let { if (!it.exists() && !it.mkdirs()) return "ERROR|Tidak dapat membuat folder output" }
        return try {
            NativeBridge.processStarLayerFiles(
                original.absolutePath, starless.absolutePath, outputStars.absolutePath,
                width, height, tilePixels, MODE_EXTRACT_STARS, 1.0f
            )
        } catch (error: UnsatisfiedLinkError) {
            "ERROR|Rust tiled layer engine tidak tersedia"
        } catch (error: Exception) {
            "ERROR|${error.message ?: "Gagal memisahkan layer Stars"}"
        }
    }

    /** Recombines Starless + opacity * signed Stars in linear RGB32F. */
    fun composite(
        starless: File,
        stars: File,
        output: File,
        width: Int,
        height: Int,
        opacity: Float = 1.0f,
        tilePixels: Int = DEFAULT_TILE_PIXELS
    ): String {
        if (width <= 0 || height <= 0 || tilePixels <= 0) return "ERROR|Dimensi atau ukuran tile tidak valid"
        if (!opacity.isFinite() || opacity !in 0.0f..1.0f) return "ERROR|Opacity harus antara 0 dan 1"
        validateRgb32f(starless, width, height)?.let { return "ERROR|$it" }
        validateRgb32f(stars, width, height)?.let { return "ERROR|$it" }
        if (output.canonicalFile == starless.canonicalFile ||
            output.canonicalFile == stars.canonicalFile) return "ERROR|File output harus berbeda dari input"
        output.parentFile?.let { if (!it.exists() && !it.mkdirs()) return "ERROR|Tidak dapat membuat folder output" }
        return try {
            NativeBridge.processStarLayerFiles(
                starless.absolutePath, stars.absolutePath, output.absolutePath,
                width, height, tilePixels, MODE_COMPOSITE, opacity
            )
        } catch (error: UnsatisfiedLinkError) {
            "ERROR|Rust tiled layer engine tidak tersedia"
        } catch (error: Exception) {
            "ERROR|${error.message ?: "Gagal menggabungkan layer"}"
        }
    }
}
