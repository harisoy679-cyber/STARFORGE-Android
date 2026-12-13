package org.starforge.android

/**
 * Native post-stack astrophotography tools operating on linear RGB 16-bit PPM.
 * Background extraction estimates a robust low-percentile sky model per tile,
 * interpolates it smoothly, and removes only the spatially varying component.
 */
object AstroPostProcessing {
    init { System.loadLibrary("starforge_native") }

    /**
     * Removes broad sky gradients while preserving the median sky level.
     * gridSize controls model resolution in pixels; strength is normally 0.65-1.0.
     */
    external fun removeBackgroundGradient16(
        inputPath: String,
        outputPath: String,
        gridSize: Int = 64,
        strength: Double = 0.85
    ): Boolean

    /** Edge-aware 16-bit chroma denoise with a small luminance correction.
     * Uses three scanlines of memory, preserving the integrated linear master.
     */
    external fun denoiseChroma16(inputPath: String, outputPath: String, strength: Double = 0.55): Boolean
}
