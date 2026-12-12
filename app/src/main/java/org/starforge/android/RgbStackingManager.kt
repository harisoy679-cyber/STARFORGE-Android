
package org.starforge.android

import java.io.File

object RgbStackingManager {

    const val METHOD_AVERAGE = 0
    const val METHOD_MEDIAN = 1
    const val METHOD_SIGMA_CLIPPING = 2
    const val METHOD_KAPPA_SIGMA_CLIPPING = 3
    const val METHOD_MEDIAN_KAPPA_SIGMA_CLIPPING = 4

    /**
     * Stack multiple RGB PPM files.
     *
     * @param inputFiles RGB PPM files with matching dimensions.
     * @param outputFile destination PPM file.
     * @param method stacking method.
     */
    fun stack(
        inputFiles: List<File>,
        outputFile: File,
        method: Int
    ): String {

        if (inputFiles.size < 2) {
            return "ERROR|Minimal dua foto diperlukan"
        }

        if (method !in METHOD_AVERAGE..METHOD_MEDIAN_KAPPA_SIGMA_CLIPPING) {
            return "ERROR|Metode stacking tidak valid"
        }

        for ((index, file) in inputFiles.withIndex()) {
            if (!file.exists() || !file.isFile || file.length() <= 0L) {
                return "ERROR|File RGB ke-${index + 1} tidak ditemukan"
            }
        }

        return try {
            outputFile.parentFile?.mkdirs()

            val paths = inputFiles.map {
                it.absolutePath
            }.toTypedArray()

            val result = NativeBridge.stackRgbPpmFiles(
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
                return "ERROR|File hasil stacking tidak ditemukan"
            }

            "$result|${outputFile.length()}"

        } catch (error: UnsatisfiedLinkError) {
            "ERROR|Native stacking engine tidak tersedia"
        } catch (error: Exception) {
            "ERROR|${error.message ?: "Kesalahan stacking"}"
        }
    }
}
