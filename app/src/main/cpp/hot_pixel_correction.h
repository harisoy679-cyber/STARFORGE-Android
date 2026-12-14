#ifndef STARFORGE_HOT_PIXEL_CORRECTION_H
#define STARFORGE_HOT_PIXEL_CORRECTION_H

#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>
#include <utility>
#include <vector>

namespace starforge {

// Repair isolated sensor defects in a Bayer mosaic. Neighbours are sampled
// two photosites apart so they belong to the same CFA colour. A star normally
// illuminates a small neighbourhood; an isolated impulse is a defect candidate.
inline std::size_t correctIsolatedBayerHotPixels(
    std::uint16_t* raw, std::size_t width, std::size_t height,
    std::uint16_t absoluteThreshold = 96,
    double relativeThreshold = 4.0
) {
    if (!raw || width < 5 || height < 5 || absoluteThreshold == 0 ||
        relativeThreshold <= 1.0) return 0;

    std::vector<std::pair<std::size_t, std::uint16_t>> repairs;
    repairs.reserve((width * height) / 10000U);
    std::array<std::uint16_t, 8> neighbours{};

    for (std::size_t y = 2; y + 2 < height; ++y) {
        for (std::size_t x = 2; x + 2 < width; ++x) {
            const std::size_t at = y * width + x;
            std::size_t n = 0;
            for (int dy : {-2, 0, 2}) {
                for (int dx : {-2, 0, 2}) {
                    if (dx == 0 && dy == 0) continue;
                    neighbours[n++] = raw[
                        static_cast<std::size_t>(static_cast<std::ptrdiff_t>(y) + dy) * width +
                        static_cast<std::size_t>(static_cast<std::ptrdiff_t>(x) + dx)];
                }
            }
            auto sorted = neighbours;
            std::nth_element(sorted.begin(), sorted.begin() + 4, sorted.end());
            const std::uint16_t localMedian = sorted[4];
            const double threshold = std::max(
                static_cast<double>(absoluteThreshold),
                static_cast<double>(localMedian) * relativeThreshold);
            const double supportLimit = static_cast<double>(localMedian) + threshold / 3.0;
            unsigned int supported = 0;
            for (const auto value : neighbours)
                if (static_cast<double>(value) > supportLimit) ++supported;

            if (static_cast<double>(raw[at]) >
                    static_cast<double>(localMedian) + threshold && supported < 2)
                repairs.emplace_back(at, localMedian);
        }
    }

    for (const auto& repair : repairs) raw[repair.first] = repair.second;
    return repairs.size();
}

} // namespace starforge
#endif
