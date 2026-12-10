
package org.starforge.android

import android.content.Context
import android.net.Uri
import java.io.File

object RawMosaicDecoder {

    private fun copyRawFile(
        context: Context,
        uri: Uri
    ): File {
        val inputFile = File.createTempFile(
            "starforge_input_",
            ".dng",
            context.cacheDir
        )

        context.contentResolver.openInputStream(uri)?.use { input ->
            inputFile.outputStream().use { output ->
                input.copyTo(output)
            }
        } ?: throw Exception("Cannot open selected RAW file")

        if (inputFile.length() == 0L) {
            inputFile.delete()
            throw Exception("Selected RAW file is empty")
        }

        return inputFile
    }

    fun decode(context: Context, uri: Uri): String {
        var inputFile: File? = null

        try {
            inputFile = copyRawFile(context, uri)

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
                return "ERROR|Mosaic output is missing"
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

    fun demosaic(context: Context, uri: Uri): String {
        var inputFile: File? = null

        try {
            inputFile = copyRawFile(context, uri)

            val outputFile = File(
                context.cacheDir,
                "starforge_rgb_${System.currentTimeMillis()}.ppm"
            )

            val result = NativeBridge.demosaicRawToPpm(
                inputFile.absolutePath,
                outputFile.absolutePath
            )

            if (!result.startsWith("OK|")) {
                outputFile.delete()
                return result
            }

            if (!outputFile.exists() || outputFile.length() <= 0L) {
                return "ERROR|RGB output is missing"
            }

            return "$result|${outputFile.length()}|${outputFile.absolutePath}"

        } catch (error: UnsatisfiedLinkError) {
            return "ERROR|Native demosaicing is not available"
        } catch (error: Exception) {
            return "ERROR|${error.message ?: "Unknown demosaicing error"}"
        } finally {
            inputFile?.delete()
        }
    }
}
