
package org.starforge.android

import java.io.File

object RgbStacking16Manager {

    fun stack(
        inputFiles: List<File>,
        outputFile: File,
        method: Int
    ): String {

        if (inputFiles.size < 2) {
            return "ERROR|Minimal dua foto diperlukan"
        }

        if (method !in RgbStackingManager.METHOD_AVERAGE..RgbStackingManager.METHOD_MEDIAN_KAPPA_SIGMA_CLIPPING) {
            return "ERROR|Metode stacking tidak valid"
        }

        val canonicalPaths = try {
            inputFiles.mapIndexed { index, file ->
                if (!file.exists() || !file.isFile || file.length() <= 0L) {
                    return "ERROR|File RGB16 ke-${index + 1} tidak tersedia: ${file.absolutePath}"
                }
                file.canonicalPath
            }
        } catch (error: Exception) {
            return "ERROR|Tidak dapat memeriksa file RGB16: ${error.message}"
        }
        if (canonicalPaths.toSet().size != canonicalPaths.size) {
            return "ERROR|Ada frame RGB16 duplikat yang menunjuk file sementara sama"
        }

        return try {
            val parent = outputFile.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                return "ERROR|Tidak dapat membuat folder output native: ${parent.absolutePath}"
            }

            val paths = canonicalPaths.toTypedArray()

            val result = NativeBridge.stackRgbPpm16Files(
                paths,
                outputFile.absolutePath,
                method
            )

            if (!result.startsWith("OK|")) {
                outputFile.delete()
                return result
            }

            if (!outputFile.exists() || outputFile.length() <= 0L) {
                outputFile.delete()
                return "ERROR|File hasil stacking 16-bit tidak ditemukan"
            }

            "$result|${outputFile.length()}"

        } catch (error: UnsatisfiedLinkError) {
            "ERROR|Native 16-bit stacking engine tidak tersedia"
        } catch (error: Exception) {
            "ERROR|${error.message ?: "Kesalahan stacking 16-bit"}"
        }
    }
}
