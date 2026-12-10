
package org.starforge.android

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import java.io.IOException

object ImageExportManager {

    enum class Format {
        PNG,
        JPEG
    }

    fun saveToGallery(
        context: Context,
        bitmap: Bitmap,
        format: Format
    ): Result<String> {
        return try {
            val isPng = format == Format.PNG

            val extension = if (isPng) "png" else "jpg"
            val mimeType = if (isPng) {
                "image/png"
            } else {
                "image/jpeg"
            }

            val fileName =
                "STARFORGE_${System.currentTimeMillis()}.$extension"

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        "Pictures/STARFORGE"
                    )
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }

            val uri = context.contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values
            ) ?: throw IOException("Cannot create gallery image.")

            try {
                context.contentResolver.openOutputStream(uri)?.use {
                    val success = bitmap.compress(
                        if (isPng) {
                            Bitmap.CompressFormat.PNG
                        } else {
                            Bitmap.CompressFormat.JPEG
                        },
                        95,
                        it
                    )

                    if (!success) {
                        throw IOException("Image compression failed.")
                    }
                } ?: throw IOException("Cannot open output stream.")

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val completed = ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }

                    context.contentResolver.update(
                        uri,
                        completed,
                        null,
                        null
                    )
                }

                Result.success(fileName)

            } catch (error: Exception) {
                context.contentResolver.delete(uri, null, null)
                throw error
            }

        } catch (error: Exception) {
            Result.failure(error)
        }
    }
}
