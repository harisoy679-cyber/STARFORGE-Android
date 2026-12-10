
package org.starforge.android

import android.content.Context
import android.net.Uri
import java.io.File

object RawMosaicDecoder {

    fun decode(context: Context, uri: Uri): String {
        var inputFile: File? = null

        try {
            inputFile = File.createTempFile(
                "starforge_input_",
                ".dng",
                context.cacheDir
            )

            context.contentResolver.openInputStream(uri)?.use { input ->
                inputFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: return "ERROR|Cannot open selected RAW file"

            if (inputFile.length() == 0L) {
                return "ERROR|Selected RAW file is empty"
            }

            val outputFile = File(
                context.cacheDir,
                "starforge_mosaic_${System.currentTimeMillis()}.pgm"
            )

            val result = NativeBridge.decodeRawMosaic(
                inputFile.absolutePath,
                outputFile.absolutePath
            )

            if (!result.startsWith("OK|")) {
                outputFile.delete()
                return result
            }

            if (!outputFile.exists() || outputFile.length() <= 0L) {
                return "ERROR|Decoder returned success but output is missing"
            }

            return "$result|${outputFile.length()}"

        } catch (error: UnsatisfiedLinkError) {
            return "ERROR|Native decoder is not available"
        } catch (error: Exception) {
            return "ERROR|${error.message ?: "Unknown decoding error"}"
        } finally {
            inputFile?.delete()
        }
    }
}
