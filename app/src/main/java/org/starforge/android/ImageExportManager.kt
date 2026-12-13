package org.starforge.android

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import android.provider.DocumentsContract
import android.net.Uri
import java.io.File
import java.io.IOException

object ImageExportManager {
    enum class Format { PNG, JPEG }

    /** Export a Gallery-friendly JPEG preview while preserving the 16-bit master. */
    fun savePpmPreviewToGallery(
        context: Context,
        ppmFile: File,
        is16Bit: Boolean,
        maxDimension: Int = 2560,
        outputTreeUri: Uri? = null
    ): Result<String> {
        var bitmap: Bitmap? = null
        return try {
            if (!ppmFile.isFile || ppmFile.length() <= 0L) {
                throw IOException("File hasil stacking tidak ditemukan atau kosong")
            }
            bitmap = if (is16Bit) Ppm16PreviewLoader.load(ppmFile, maxDimension)
                else PpmPreviewLoader.load(ppmFile, maxDimension)
            val image = bitmap ?: throw IOException("Data gambar hasil stacking tidak dapat dibaca")
            Result.success(
                if (outputTreeUri == null) saveToGallery(context, image, Format.JPEG).getOrThrow()
                else saveToTree(context, image, Format.JPEG, outputTreeUri).getOrThrow()
            )
        } catch (error: Exception) {
            Result.failure(error)
        } finally {
            bitmap?.recycle()
        }
    }

    private fun saveToTree(
        context: Context,
        bitmap: Bitmap,
        format: Format,
        treeUri: Uri
    ): Result<String> {
        return try {
            val isPng = format == Format.PNG
            val extension = if (isPng) "png" else "jpg"
            val mimeType = if (isPng) "image/png" else "image/jpeg"
            val fileName = "STARFORGE_${System.currentTimeMillis()}.$extension"
            val parentId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId)
            val resolver = context.contentResolver
            val uri = DocumentsContract.createDocument(resolver, parentUri, mimeType, fileName)
                ?: throw IOException("Tidak dapat membuat gambar di folder pilihan")
            try {
                resolver.openOutputStream(uri, "w")?.use { output ->
                    val ok = bitmap.compress(
                        if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,
                        96, output
                    )
                    if (!ok) throw IOException("Kompresi gambar gagal")
                    output.flush()
                } ?: throw IOException("Tidak dapat membuka file gambar tujuan")
                Result.success(fileName)
            } catch (error: Exception) {
                resolver.delete(uri, null, null)
                throw error
            }
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    fun saveToGallery(context: Context, bitmap: Bitmap, format: Format): Result<String> {
        return try {
            val isPng = format == Format.PNG
            val extension = if (isPng) "png" else "jpg"
            val mimeType = if (isPng) "image/png" else "image/jpeg"
            val fileName = "STARFORGE_${System.currentTimeMillis()}.$extension"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/STARFORGE")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Tidak dapat membuat gambar di Galeri")
            try {
                resolver.openOutputStream(uri, "w")?.use { output ->
                    val ok = bitmap.compress(
                        if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,
                        96,
                        output
                    )
                    if (!ok) throw IOException("Kompresi gambar gagal")
                    output.flush()
                } ?: throw IOException("Tidak dapat membuka file tujuan Galeri")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val ready = ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }
                    if (resolver.update(uri, ready, null, null) != 1) {
                        throw IOException("Gambar dibuat tetapi gagal dipublikasikan ke Galeri")
                    }
                }
                Result.success(fileName)
            } catch (error: Exception) {
                resolver.delete(uri, null, null)
                throw error
            }
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
}
