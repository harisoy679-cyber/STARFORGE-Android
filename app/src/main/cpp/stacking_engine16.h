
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

}

#endif
