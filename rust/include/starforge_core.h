#ifndef STARFORGE_CORE_H
#define STARFORGE_CORE_H
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
int32_t sf_denoise_chroma_row16(const uint8_t* prev, const uint8_t* current, const uint8_t* next, size_t width, double strength, uint8_t* output);
// 0 Average, 1 Median, 2 MAD Sigma, 3 Kappa-Sigma, 4 Median Kappa-Sigma.
// masks may be NULL; otherwise one byte per RGB pixel per frame.
bool sf_stack_rgb16(const uint16_t* const* frames, const uint8_t* const* masks,
                    size_t frame_count, size_t pixel_count, int32_t method,
                    uint16_t* output);
// Out-of-core PPM16 file stacking. Paths are UTF-8 C strings.
// Status: 0 success, 1 invalid input, 2 input error, 3 output error,
// 4 stacking kernel error, 5 atomic publish error, 6 cancelled, 7 memory budget error.
int32_t sf_stack_rgb16_ppm_files(const char* const* input_paths,
                                 size_t frame_count, const char* output_path,
                                 int32_t method);
// Call prepare once before each stack. Cancellation is observed between safe tile/frame boundaries.
void sf_prepare_stack_rgb16(void);
void sf_cancel_stack_rgb16(void);
float sf_stack_rgb16_progress(void);
void sf_set_stack_rgb16_memory_budget_mb(int32_t megabytes);
// Apply one RGB16 calibration row. Flags: bit0 DARK, bit1 FLAT, bit2 BIAS.
// Exact median for a 65,536-bin u16 histogram; returns 0 on success.
int32_t sf_accumulate_flat_histograms16(const uint16_t* flat, const uint16_t* bias,
                                             size_t sample_count, uint64_t* red,
                                             uint64_t* green, uint64_t* blue);
int32_t sf_median_from_histogram16(const uint64_t* histogram, uint64_t total,
                                   double* output);
int32_t sf_calibrate_rgb16(const uint16_t* light, const uint16_t* dark,
                           const uint16_t* flat, const uint16_t* bias,
                           const double* channel_norm, size_t sample_count,
                           uint32_t flags, uint16_t* output);
const char* sf_core_version(void);
#ifdef __cplusplus
}
#endif
#endif
