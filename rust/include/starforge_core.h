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
const char* sf_core_version(void);
#ifdef __cplusplus
}
#endif
#endif
