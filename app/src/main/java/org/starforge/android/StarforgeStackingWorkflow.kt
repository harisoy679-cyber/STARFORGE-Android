
package org.starforge.android

import android.content.Context
import android.net.Uri
import java.io.File

object StarforgeStackingWorkflow {

    fun process(
        context: Context,
        lightFrames: List<Uri>,
        method: Int
    ): String {

        if (lightFrames.size < 2) {
            return "ERROR|Minimal dua frame LIGHT diperlukan"
        }

        if (method !in 0..2) {
            return "ERROR|Metode stacking tidak valid"
        }

        var rgbFiles: List<File> = emptyList()

        return try {
            val conversion = DngFrameBatchProcessor.convert(
                context,
                lightFrames
            )

            if (conversion.isFailure) {
                return "ERROR|${conversion.exceptionOrNull()?.message}"
            }

            rgbFiles = conversion.getOrThrow()

            // Keep the intermediate master in cache; the UI publishes the
            // JPEG to Pictures/STARFORGE after the preview is opened.
            val outputFile = File.createTempFile(
                "starforge_legacy_stack_",
                ".ppm",
                context.cacheDir
            )

            val result = RgbStackingManager.stack(
                inputFiles = rgbFiles,
                outputFile = outputFile,
                method = method
            )

            if (!result.startsWith("OK|")) {
                outputFile.delete()
                return result
            }

            if (!outputFile.isFile || outputFile.length() <= 0L) {
                outputFile.delete()
                return "ERROR|Hasil stacking legacy kosong atau tidak valid"
            }
            "OK|OUTPUT:${outputFile.absolutePath}|SIZE:${outputFile.length()}"

        } catch (error: Exception) {
            "ERROR|${error.message ?: "Stacking gagal"}"
        } finally {
            rgbFiles.forEach { it.delete() }
        }
    }
}
