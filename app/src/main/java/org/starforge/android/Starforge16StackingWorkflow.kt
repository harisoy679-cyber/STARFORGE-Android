
package org.starforge.android

import android.content.Context
import android.net.Uri
import java.io.File

object Starforge16StackingWorkflow {

    fun process(
        context: Context,
        lightFrames: List<Uri>,
        method: Int
    ): String {

        if (lightFrames.size < 2) {
            return "ERROR|Minimal dua frame LIGHT diperlukan"
        }

        if (lightFrames.size > 2) {
            return "ERROR|Pengujian awal dibatasi dua frame"
        }

        if (method !in 0..2) {
            return "ERROR|Metode stacking tidak valid"
        }

        val rgb16Files = mutableListOf<File>()

        return try {
            for ((index, uri) in lightFrames.withIndex()) {
                val conversion = Raw16DemosaicManager.convert(
                    context,
                    uri
                )

                if (conversion.isFailure) {
                    return "ERROR|Gagal konversi frame ${index + 1}: ${
                        conversion.exceptionOrNull()?.message
                    }"
                }

                rgb16Files.add(conversion.getOrThrow())
            }

            val outputFile = File(
                context.getExternalFilesDir(null),
                "STARFORGE_Stacked16_${System.currentTimeMillis()}.ppm"
            )

            val result = RgbStacking16Manager.stack(
                inputFiles = rgb16Files,
                outputFile = outputFile,
                method = method
            )

            if (!result.startsWith("OK|")) {
                outputFile.delete()
                return result
            }

            result

        } catch (error: Exception) {
            "ERROR|${error.message ?: "Stacking 16-bit gagal"}"
        } finally {
            rgb16Files.forEach { it.delete() }
        }
    }
}
