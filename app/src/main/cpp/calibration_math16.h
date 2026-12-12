#ifndef STARFORGE_CALIBRATION_MATH16_H
#define STARFORGE_CALIBRATION_MATH16_H

#include <array>
#include <cstddef>
#include <cstdint>
#include <limits>

namespace starforge {

// Exact median of a 16-bit histogram. Even-sized populations retain the
// half-integer result so callers do not introduce normalization bias.
inline bool medianFromHistogram16(
    const std::array<std::uint64_t, 65536>& histogram,
    std::uint64_t total,
    double& result
) {
    if (total == 0) return false;

    // Validate the complete histogram before locating the median. The
    // cumulative count at the median is normally smaller than total, so it
    // must not be used as a check that all histogram bins were counted.
    std::uint64_t histogramTotal = 0;
    for (const std::uint64_t count : histogram) {
        if (count > std::numeric_limits<std::uint64_t>::max() - histogramTotal) {
            return false;
        }
        histogramTotal += count;
    }
    if (histogramTotal != total) return false;

    const std::uint64_t lowerTarget = (total - 1) / 2;
    const std::uint64_t upperTarget = total / 2;
    std::uint64_t cumulative = 0;
    std::uint16_t lower = 0, upper = 0;
    bool haveLower = false, haveUpper = false;
    for (std::size_t value = 0; value < histogram.size(); ++value) {
        cumulative += histogram[value];
        if (!haveLower && cumulative > lowerTarget) {
            lower = static_cast<std::uint16_t>(value);
            haveLower = true;
        }
        if (cumulative > upperTarget) {
            upper = static_cast<std::uint16_t>(value);
            haveUpper = true;
            break;
        }
    }
    if (!haveLower || !haveUpper) return false;
    result = (static_cast<double>(lower) + static_cast<double>(upper)) * 0.5;
    return true;
}

} // namespace starforge

#endif
