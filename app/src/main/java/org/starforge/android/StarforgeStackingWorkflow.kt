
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

        if (lightFrames.size > 2) {
            return "ERROR|Pengujian awal dibatasi dua frame untuk menjaga RAM"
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

            val outputFile = File(
                context.getExternalFilesDir(null),
                "STARFORGE_Stacked_${System.currentTimeMillis()}.ppm"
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

            "$result|${outputFile.length()}"

        } catch (error: Exception) {
            "ERROR|${error.message ?: "Stacking gagal"}"
        } finally {
            rgbFiles.forEach { it.delete() }
        }
    }
}
