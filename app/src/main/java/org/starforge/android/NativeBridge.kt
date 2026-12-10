
package org.starforge.android

/**
 * JNI interface for the STARFORGE native engine.
 */
object NativeBridge {

    init {
        System.loadLibrary("starforge_native")
    }

    // Check native engine status
    external fun engineStatus(): String

    // Decode RAW DNG into a 16-bit grayscale PGM mosaic
    external fun decodeRawMosaic(
        inputPath: String,
        outputPath: String
    ): String

    // Convert RAW DNG into an 8-bit RGB PPM image
    external fun demosaicRawToPpm(
        inputPath: String,
        outputPath: String
    ): String

    // Stack multiple RGB PPM images
    // method: 0 = Average, 1 = Median, 2 = Sigma Clipping
    external fun stackRgbPpmFiles(
        inputPaths: Array<String>,
        outputPath: String,
        method: Int
    ): String
}
