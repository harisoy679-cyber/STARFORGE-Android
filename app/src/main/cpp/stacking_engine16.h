
#ifndef STARFORGE_STACKING_ENGINE16_H
#define STARFORGE_STACKING_ENGINE16_H

#include <cstddef>
#include <cstdint>
#include <vector>

namespace starforge {

bool stackRgbFrames16(
    const std::vector<const std::uint16_t*>& frames,
    std::size_t pixelCount,
    int method,
    std::uint16_t* output
);

// Mask-aware integration: each mask is one byte per RGB pixel (non-zero = valid).
// Invalid warp borders are excluded rather than treated as black sky.
bool stackRgbFrames16Masked(
    const std::vector<const std::uint16_t*>& frames,
    const std::vector<const std::uint8_t*>& masks,
    std::size_t pixelCount,
    int method,
    std::uint16_t* output
);

}

#endif
