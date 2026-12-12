package org.starforge.android

/**
 * Android-facing entry points for the portable STARFORGE/DSS processing layer.
 * PGM input is monochrome 16-bit big-endian. Affine result is [a,b,tx,c,d,ty,inliers,matches].
 */
object DssNativeBridge {
    init { System.loadLibrary("starforge_native") }

    external fun detectStars(path: String, threshold: Double = 1200.0, maxStars: Int = 5000): DoubleArray

    /** Returns [starCount, medianFwhm, medianEllipticity, qualityScore] from a luminance frame. */
    external fun measureFrameQuality(path: String, threshold: Double = 1200.0, maxStars: Int = 4000): DoubleArray

    /** Legacy translation estimate retained for compatibility. */
    external fun registerTranslation(referencePath: String, targetPath: String,
                                     threshold: Double = 1200.0, maxStars: Int = 5000): DoubleArray

    /** Estimates target coordinates from reference coordinates using a six-parameter affine transform. */
    external fun registerAffine(referencePath: String, targetPath: String,
                                threshold: Double = 1200.0, maxStars: Int = 2500,
                                inlierTolerance: Double = 2.5): DoubleArray

    external fun calibratePgm(lightPath: String, darkPath: String, flatPath: String,
                              biasPath: String, outputPath: String): Boolean

    /** Creates a downsampled 16-bit luminance PGM from an RGB PPM. */
    external fun createLuminancePgm16(inputPath: String, outputPath: String, scale: Int = 4): Boolean

    /** Warps a calibrated RGB frame into reference coordinates and crops to the common valid area. */
    external fun warpRgbPpm16(inputPath: String, outputPath: String, transform: DoubleArray,
                              cropX: Int, cropY: Int, outputWidth: Int, outputHeight: Int): Boolean

    /** Applies master-frame calibration to a 16-bit RGB P6 image. */
    external fun calibrateRgbPpm16(lightPath: String, darkPath: String?, flatPath: String?,
                                   biasPath: String?, outputPath: String): Boolean
}
