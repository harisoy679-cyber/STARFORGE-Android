package org.starforge.android

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException

/**
 * Publishes lossless scientific exports into the public Pictures/STARFORGE folder.
 * The stacking pipeline keeps its working files private; this is the explicit
 * hand-off that makes the generated FITS/TIFF accessible to other apps.
 */
object StarforgeOutputPublisher {
    /** Create the exported file inside a user-selected SAF folder. */
    @Throws(IOException::class)
    fun publishToTree(context: Context, source: File, mimeType: String, treeUri: Uri): Uri {
        require(source.isFile && source.length() > 0L) { "File hasil tidak ditemukan atau kosong" }
        val resolver = context.contentResolver
        val rootId = try { DocumentsContract.getTreeDocumentId(treeUri) }
            catch (e: Exception) { throw IOException("Folder output tidak valid", e) }
        val root = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
        val created = DocumentsContract.createDocument(resolver, root, mimeType, source.name)
            ?: throw IOException("Tidak dapat membuat file pada folder output yang dipilih")
        try {
            resolver.openOutputStream(created, "w")?.use { output ->
                source.inputStream().buffered().use { input -> input.copyTo(output, 1024 * 1024) }
            } ?: throw IOException("Tidak dapat membuka file tujuan")
            return created
        } catch (error: Exception) {
            try { DocumentsContract.deleteDocument(resolver, created) } catch (_: Exception) {}
            if (error is IOException) throw error
            throw IOException("Gagal menyalin hasil: ${error.message ?: "kesalahan I/O"}", error)
        }
    }

    @Throws(IOException::class)
    fun publish(context: Context, source: File, mimeType: String): Uri {
        require(source.isFile && source.length() > 0L) { "File hasil tidak ditemukan atau kosong" }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw IOException("Penyimpanan publik otomatis memerlukan Android 10 atau lebih baru")
        }

        val extension = source.extension.lowercase()
        val displayName = source.name
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/STARFORGE")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val destination = resolver.insert(collection, values)
            ?: throw IOException("Tidak dapat membuat file di folder Pictures/STARFORGE")

        try {
            resolver.openOutputStream(destination, "w")?.use { output ->
                source.inputStream().buffered().use { input -> input.copyTo(output, 1024 * 1024) }
            } ?: throw IOException("Tidak dapat membuka file tujuan")
            val ready = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            val updated = resolver.update(destination, ready, null, null)
            if (updated != 1) {
                throw IOException("File tersalin tetapi gagal dipublikasikan ke folder Pictures/STARFORGE")
            }
            val verification = resolver.query(
                destination,
                arrayOf(MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.IS_PENDING),
                null,
                null,
                null
            )?.use { cursor ->
                if (!cursor.moveToFirst()) null else {
                    val sizeIndex = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    val pendingIndex = cursor.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
                    Pair(
                        if (sizeIndex >= 0) cursor.getLong(sizeIndex) else -1L,
                        if (pendingIndex >= 0) cursor.getInt(pendingIndex) else 1
                    )
                }
            }
            if (verification == null || verification.first != source.length() || verification.second != 0) {
                throw IOException("Verifikasi hasil gagal: ukuran atau status publikasi tidak sesuai")
            }
            return destination
        } catch (error: Exception) {
            resolver.delete(destination, null, null)
            if (error is IOException) throw error
            throw IOException("Gagal menyalin hasil: ${error.message ?: "kesalahan I/O"}", error)
        }
    }
}
