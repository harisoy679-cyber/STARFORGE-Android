
package org.starforge.android

import android.content.Context
import android.net.Uri
import java.io.File

object Raw16DemosaicManager {

    fun convert(context: Context, uri: Uri): Result<File> {
        var inputFile: File? = null
        var outputFile: File? = null

        return try {
            inputFile = File.createTempFile(
                "starforge_raw16_input_",
                ".dng",
                context.cacheDir
            )

            context.contentResolver.openInputStream(uri)?.use { input ->
                inputFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: throw Exception("Tidak dapat membuka file DNG")

            if (inputFile.length() <= 0L) {
                throw Exception("File DNG kosong")
            }

            // createTempFile guarantees a unique path even when many DNGs are
            // converted in the same millisecond. Timestamp-only names could collide;
            // deleting a rejected frame could then remove another LIGHT's file.
            outputFile = File.createTempFile(
                "starforge_rgb16_",
                ".ppm",
                context.cacheDir
            )

            val response = NativeBridge.demosaicRawToPpm16(
                inputFile.absolutePath,
                outputFile.absolutePath
            )

            if (!response.startsWith("OK|")) {
                throw Exception(response)
            }

            if (!outputFile.exists() || outputFile.length() <= 0L) {
                throw Exception("File PPM16 tidak ditemukan")
            }

            Result.success(outputFile)

        } catch (error: Exception) {
            outputFile?.delete()
            Result.failure(error)
        } catch (error: UnsatisfiedLinkError) {
            outputFile?.delete()
            Result.failure(Exception("Native RAW16 tidak tersedia"))
        } finally {
            inputFile?.delete()
        }
    }
}
