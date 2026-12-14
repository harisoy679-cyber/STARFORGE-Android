#ifndef STARFORGE_CORE_H
#define STARFORGE_CORE_H
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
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
// Native control for the active out-of-core stack. Cancellation is observed between safe tile/frame boundaries.
void sf_prepare_stack_rgb16(void);
void sf_cancel_stack_rgb16(void);
float sf_stack_rgb16_progress(void);
void sf_set_stack_rgb16_memory_budget_mb(int32_t megabytes);
const char* sf_core_version(void);
#ifdef __cplusplus
}
#endif
#endif
