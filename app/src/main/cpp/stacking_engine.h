#ifndef STARFORGE_STACKING_ENGINE_H
#define STARFORGE_STACKING_ENGINE_H

#include <cstddef>
#include <cstdint>
#include <vector>

namespace starforge {

enum class StackMethod {
    Average = 0,
    Median = 1,
    SigmaClipping = 2
};

bool stackRgbFrames(
    const std::vector<const std::uint8_t*>& frames,
    std::size_t pixelCount,
    StackMethod method,
    std::uint8_t* output
);

}

#endif