#include "stacking_engine16.h"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace starforge {

template <typename T>
static std::uint64_t medianTwice(std::vector<T>& values) {
    if (values.empty()) return 0;
    const std::size_t middle = values.size() / 2;
    std::nth_element(values.begin(), values.begin() + middle, values.end());
    const std::uint64_t upper = values[middle];
    if (values.size() % 2 != 0) return upper * 2U;
    const std::uint64_t lower = *std::max_element(values.begin(), values.begin() + middle);
    return lower + upper;
}

static double average16(const std::vector<std::uint16_t>& values) {
    if (values.empty()) return 0.0;
    std::uint64_t sum = 0;
    for (const std::uint16_t value : values) sum += value;
    return static_cast<double>(sum) / static_cast<double>(values.size());
}

static double sigma16(
    const std::vector<std::uint16_t>& values,
    std::vector<std::uint16_t>& work,
    std::vector<std::uint32_t>& deviations,
    std::vector<std::uint16_t>& filtered
) {
    if (values.empty()) return 0.0;
    if (values.size() < 3) return average16(values);
    work.assign(values.begin(), values.end());

    for (int iteration = 0; iteration < 3; ++iteration) {
        if (work.size() < 3) break;
        const std::uint64_t center2 = medianTwice(work);
        deviations.clear();
        for (const std::uint16_t value : work) {
            const std::uint64_t value2 = static_cast<std::uint64_t>(value) * 2U;
            deviations.push_back(static_cast<std::uint32_t>(
                value2 > center2 ? value2 - center2 : center2 - value2));
        }

        const std::uint64_t mad4 = medianTwice(deviations);
        filtered.clear();
        if (mad4 == 0) {
            // Integer-quantized 16-bit data can have MAD=0 even when several
            // legitimate samples differ from the mode by one or two DN.
            // Preserve that small signal variation while still rejecting
            // isolated hot pixels and cosmic-ray spikes.
            constexpr std::uint64_t zeroMadTolerance2 = 4U; // 2 DN in doubled units
            for (const std::uint16_t value : work) {
                const std::uint64_t value2 = static_cast<std::uint64_t>(value) * 2U;
                const std::uint64_t deviation2 = value2 > center2
                    ? value2 - center2 : center2 - value2;
                if (deviation2 <= zeroMadTolerance2) filtered.push_back(value);
            }
            if (filtered.empty()) return static_cast<double>(center2) * 0.5;
            work.assign(filtered.begin(), filtered.end());
            break;
        }

        // Work in doubled-integer units: mad4 is 2*MAD and deviation2 is
        // 2*abs(x-median). 2.5 sigma therefore becomes 2.5*1.4826*mad4.
        // The previous 1.5-sigma cutoff clipped legitimate faint-signal variation.
        const double threshold2 = 3.7065 * static_cast<double>(mad4);
        for (const std::uint16_t value : work) {
            const std::uint64_t value2 = static_cast<std::uint64_t>(value) * 2U;
            const std::uint64_t deviation2 = value2 > center2
                ? value2 - center2 : center2 - value2;
            if (static_cast<double>(deviation2) <= threshold2) filtered.push_back(value);
        }
        if (filtered.empty()) return static_cast<double>(center2) * 0.5;
        if (filtered.size() == work.size()) break;
        work.assign(filtered.begin(), filtered.end());
    }
    return average16(work);
}

bool stackRgbFrames16(
    const std::vector<const std::uint16_t*>& frames,
    std::size_t pixelCount,
    int method,
    std::uint16_t* output
) {
    if (frames.size() < 2 || pixelCount == 0 || output == nullptr) return false;
    if (method < 0 || method > 2) return false;
    for (const auto* frame : frames) if (frame == nullptr) return false;

    if (method == 0) {
        for (std::size_t pixel = 0; pixel < pixelCount; ++pixel) {
            for (std::size_t channel = 0; channel < 3; ++channel) {
                const std::size_t offset = pixel * 3 + channel;
                std::uint64_t sum = 0;
                for (const auto* frame : frames) sum += frame[offset];
                output[offset] = static_cast<std::uint16_t>(
                    (sum + frames.size() / 2) / frames.size());
            }
        }
        return true;
    }

    if (method == 1) {
        std::vector<std::uint16_t> samples;
        samples.reserve(frames.size());
        for (std::size_t pixel = 0; pixel < pixelCount; ++pixel) {
            for (std::size_t channel = 0; channel < 3; ++channel) {
                samples.clear();
                const std::size_t offset = pixel * 3 + channel;
                for (const auto* frame : frames) samples.push_back(frame[offset]);
                const std::size_t middle = samples.size() / 2;
                std::nth_element(samples.begin(), samples.begin() + middle, samples.end());
                std::uint32_t value = samples[middle];
                if (samples.size() % 2 == 0) {
                    const auto lower = *std::max_element(samples.begin(), samples.begin() + middle);
                    value = (static_cast<std::uint32_t>(lower) + value + 1U) / 2U;
                }
                output[offset] = static_cast<std::uint16_t>(value);
            }
        }
        return true;
    }

    std::vector<std::uint16_t> samples, work, filtered;
    std::vector<std::uint32_t> deviations;
    samples.reserve(frames.size());
    work.reserve(frames.size());
    deviations.reserve(frames.size());
    filtered.reserve(frames.size());
    for (std::size_t pixel = 0; pixel < pixelCount; ++pixel) {
        for (std::size_t channel = 0; channel < 3; ++channel) {
            samples.clear();
            const std::size_t offset = pixel * 3 + channel;
            for (const auto* frame : frames) samples.push_back(frame[offset]);
            const double result = std::clamp(
                sigma16(samples, work, deviations, filtered), 0.0, 65535.0);
            output[offset] = static_cast<std::uint16_t>(std::round(result));
        }
    }
    return true;
}

} // namespace starforge
