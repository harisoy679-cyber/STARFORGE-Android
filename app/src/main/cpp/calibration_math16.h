#ifndef STARFORGE_CALIBRATION_MATH16_H
#define STARFORGE_CALIBRATION_MATH16_H

#include <array>
#include <cstddef>
#include <cstdint>

namespace starforge {

// Exact median of a 16-bit histogram. Even-sized populations retain the
// half-integer result so callers do not introduce normalization bias.
inline bool medianFromHistogram16(
    const std::array<std::uint64_t, 65536>& histogram,
    std::uint64_t total,
    double& result
) {
    if (total == 0) return false;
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
    if (!haveLower || !haveUpper || cumulative < total) return false;
    result = (static_cast<double>(lower) + static_cast<double>(upper)) * 0.5;
    return true;
}

} // namespace starforge

#endif
