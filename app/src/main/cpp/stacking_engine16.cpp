// C++ compatibility shim. The 16-bit RGB integration kernels execute in Rust.
#include "stacking_engine16.h"
#include "starforge_core.h"

namespace starforge {
bool stackRgbFrames16(const std::vector<const std::uint16_t*>& frames,
                      std::size_t pixelCount, int method, std::uint16_t* output) {
    if (frames.size() < 2 || pixelCount == 0 || output == nullptr) return false;
    return sf_stack_rgb16(frames.data(), nullptr, frames.size(), pixelCount, method, output);
}
bool stackRgbFrames16Masked(const std::vector<const std::uint16_t*>& frames,
                            const std::vector<const std::uint8_t*>& masks,
                            std::size_t pixelCount, int method, std::uint16_t* output) {
    if (frames.size() < 2 || masks.size() != frames.size() ||
        pixelCount == 0 || output == nullptr) return false;
    return sf_stack_rgb16(frames.data(), masks.data(), frames.size(), pixelCount, method, output);
}
} // namespace starforge
