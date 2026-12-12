package org.starforge.android

/**
 * Experimental 16-bit monochrome processing adapter.
 * Input/output files use binary PGM (P5); 16-bit samples are big-endian.
 */
object DssNativeBridge {
    init { System.loadLibrary("starforge_native") }

    /** Returns [x,y,flux] triples for detected local maxima. */
    external fun detectStars(path: String, threshold: Double = 1200.0, maxStars: Int = 5000): DoubleArray

    /** Returns [dx,dy,matchedCount]; translation only, not full DSS registration. */
    external fun registerTranslation(referencePath: String, targetPath: String,
                                     threshold: Double = 1200.0, maxStars: Int = 5000): DoubleArray

    /** Applies (light-dark) * median(flat-bias)/(flat-bias) to matching PGM frames. */
    external fun calibratePgm(lightPath: String, darkPath: String, flatPath: String,
                              biasPath: String, outputPath: String): Boolean
}
