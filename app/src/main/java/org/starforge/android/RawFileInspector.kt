
package org.starforge.android

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.util.Locale

object RawFileInspector {

    data class InspectionResult(
        val fileName: String,
        val format: String,
        val mimeType: String,
        val fileSize: Long,
        val readable: Boolean,
        val signatureValid: Boolean,
        val message: String
    )

    fun inspect(
        resolver: ContentResolver,
        uri: Uri
    ): InspectionResult {

        val fileName = getFileName(resolver, uri)
        val mimeType = resolver.getType(uri) ?: "unknown"
        val fileSize = getFileSize(resolver, uri)

        val extension = fileName
            .substringAfterLast('.', "")
            .lowercase(Locale.ROOT)

        var readable = false
        var signatureValid = false
        var format = "UNKNOWN"
        var message = "Unsupported or unknown image format"

        try {
            resolver.openInputStream(uri)?.use { input ->

                val header = ByteArray(16)
                val count = input.read(header)

                if (count > 0) {
                    readable = true

                    val bytes = header.copyOf(count)

                    when {
                        isJpeg(bytes) -> {
                            format = "JPEG"
                            signatureValid = true
                            message = "JPEG signature detected"
                        }

                        isPng(bytes) -> {
                            format = "PNG"
                            signatureValid = true
                            message = "PNG signature detected"
                        }

                        isTiff(bytes) -> {
                            format = if (
                                extension == "dng" ||
                                mimeType.contains("dng", true)
                            ) {
                                "DNG"
                            } else {
                                "TIFF"
                            }

                            signatureValid = true

                            message = if (format == "DNG") {
                                "TIFF-based DNG candidate detected"
                            } else {
                                "TIFF signature detected"
                            }
                        }

                        else -> {
                            format = detectByExtension(extension)
                            message = "File is readable, but signature is not recognized"
                        }
                    }
                }
            } ?: run {
                message = "Unable to open file"
            }

        } catch (e: Exception) {
            readable = false
            message = "File read error: ${e.message ?: "Unknown error"}"
        }

        return InspectionResult(
            fileName = fileName,
            format = format,
            mimeType = mimeType,
            fileSize = fileSize,
            readable = readable,
            signatureValid = signatureValid,
            message = message
        )
    }

    private fun getFileName(
        resolver: ContentResolver,
        uri: Uri
    ): String {
        return try {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0) ?: "Unknown file"
                } else {
                    "Unknown file"
                }
            } ?: "Unknown file"
        } catch (_: Exception) {
            uri.lastPathSegment ?: "Unknown file"
        }
    }

    private fun getFileSize(
        resolver: ContentResolver,
        uri: Uri
    ): Long {
        return try {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    cursor.getLong(0)
                } else {
                    -1L
                }
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    private fun isJpeg(bytes: ByteArray): Boolean {
        return bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
    }

    private fun isPng(bytes: ByteArray): Boolean {
        val signature = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47,
            0x0D, 0x0A, 0x1A, 0x0A
        )

        return bytes.size >= signature.size &&
            signature.indices.all { bytes[it] == signature[it] }
    }

    private fun isTiff(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false

        val littleEndian =
            bytes[0] == 0x49.toByte() &&
            bytes[1] == 0x49.toByte() &&
            bytes[2] == 0x2A.toByte() &&
            bytes[3] == 0x00.toByte()

        val bigEndian =
            bytes[0] == 0x4D.toByte() &&
            bytes[1] == 0x4D.toByte() &&
            bytes[2] == 0x00.toByte() &&
            bytes[3] == 0x2A.toByte()

        return littleEndian || bigEndian
    }

    private fun detectByExtension(extension: String): String {
        return when (extension) {
            "dng" -> "DNG candidate"
            "tif", "tiff" -> "TIFF candidate"
            "jpg", "jpeg" -> "JPEG candidate"
            "png" -> "PNG candidate"
            "cr2" -> "Canon RAW candidate"
            "nef" -> "Nikon RAW candidate"
            "arw" -> "Sony RAW candidate"
            "raf" -> "Fujifilm RAW candidate"
            "orf" -> "Olympus RAW candidate"
            "rw2" -> "Panasonic RAW candidate"
            else -> "UNKNOWN"
        }
    }
}
