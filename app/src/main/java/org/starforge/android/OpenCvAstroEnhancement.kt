package org.starforge.android

import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.CLAHE
import org.opencv.imgproc.Imgproc
import java.io.File

/**
 * Full-resolution 16-bit post-stack enhancement.
 *
 * 1) Edge-preserving bilateral denoise on normalized linear RGB.
 * 2) 16-bit luminance CLAHE for restrained local nebula contrast.
 * 3) Apply luminance gain equally to all RGB channels to avoid color shifts.
 *
 * Input/output are 16-bit P6 PPM files. A failed stage never overwrites input.
 */
object OpenCvAstroEnhancement {
    @Volatile private var ready = false

    @Synchronized
    private fun initialize(): Boolean {
        if (ready) return true
        ready = try { OpenCVLoader.initLocal() } catch (_: Throwable) { false }
        return ready
    }

    fun process(
        input: File,
        output: File,
        denoise: Double = 0.18,
        localContrast: Double = 0.35
    ): Boolean {
        if (!input.isFile || input.length() <= 0L ||
            denoise !in 0.0..0.6 || localContrast !in 0.0..0.8 ||
            !initialize()
        ) return false

        val source = Imgcodecs.imread(input.absolutePath, Imgcodecs.IMREAD_UNCHANGED)
        if (source.empty() || source.depth() != CvType.CV_16U || source.channels() != 3) {
            source.release()
            return false
        }

        val linear = Mat()
        val denoised = Mat()
        val gray16 = Mat()
        val gray32 = Mat()
        val enhancedGray16 = Mat()
        val enhancedGray32 = Mat()
        val gain = Mat()
        val channels = ArrayList<Mat>(3)
        val result32 = Mat()
        val result16 = Mat()
        var clahe: CLAHE? = null

        return try {
            source.convertTo(linear, CvType.CV_32FC3, 1.0 / 65535.0)
            if (denoise > 0.0) {
                // Mild bilateral filtering suppresses chroma/luminance speckle
                // while retaining point stars and nebula boundaries.
                Imgproc.bilateralFilter(linear, denoised, 7, denoise, 3.5)
            } else {
                linear.copyTo(denoised)
            }

            denoised.convertTo(result16, CvType.CV_16UC3, 65535.0)
            Imgproc.cvtColor(result16, gray16, Imgproc.COLOR_BGR2GRAY)
            clahe = Imgproc.createCLAHE(2.0, Size(8.0, 8.0))
            clahe!!.apply(gray16, enhancedGray16)
            gray16.convertTo(gray32, CvType.CV_32F)
            enhancedGray16.convertTo(enhancedGray32, CvType.CV_32F)
            // Avoid undefined gain in black pixels; keep the noise floor stable.
            Core.max(gray32, org.opencv.core.Scalar(64.0), gray32)
            Core.divide(enhancedGray32, gray32, gain)
            // Clamp gain to prevent the local contrast stage from amplifying
            // near-black noise or clipping bright stellar cores.
            Core.max(gain, org.opencv.core.Scalar(0.75), gain)
            Core.min(gain, org.opencv.core.Scalar(1.35), gain)
            Core.addWeighted(gain, localContrast, org.opencv.core.Mat.ones(gain.size(), gain.type()), 1.0 - localContrast, 0.0, gain)

            Core.split(denoised, channels)
            for (channel in channels) Core.multiply(channel, gain, channel)
            Core.merge(channels, result32)
            result32.convertTo(result16, CvType.CV_16UC3, 65535.0)

            output.parentFile?.mkdirs()
            Imgcodecs.imwrite(output.absolutePath, result16) &&
                output.isFile && output.length() > 32L
        } catch (_: Throwable) {
            output.delete()
            false
        } finally {
            clahe?.collectGarbage()
            channels.forEach { it.release() }
            source.release(); linear.release(); denoised.release()
            gray16.release(); gray32.release(); enhancedGray16.release()
            enhancedGray32.release(); gain.release(); result32.release(); result16.release()
        }
    }
}
