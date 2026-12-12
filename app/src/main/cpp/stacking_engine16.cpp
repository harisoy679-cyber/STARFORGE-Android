
#include "stacking_engine16.h"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace starforge {

static double average16(const std::vector<double>& values) {
    if (values.empty()) return 0.0;

    double sum = 0.0;
    for (double value : values) sum += value;

    return sum / static_cast<double>(values.size());
}

// Median cepat menggunakan nth_element.
static double median16(std::vector<double>& values) {
    if (values.empty()) return 0.0;

    const std::size_t middle = values.size() / 2;

    std::nth_element(
        values.begin(),
        values.begin() + middle,
        values.end()
    );

    const double upper = values[middle];

    if (values.size() % 2 == 0) {
        const double lower = *std::max_element(
            values.begin(),
            values.begin() + middle
        );

        return (lower + upper) / 2.0;
    }

    return upper;
}

// Buffer digunakan kembali untuk mengurangi alokasi memori.
static double sigma16(
    const std::vector<double>& values,
    std::vector<double>& work,
    std::vector<double>& deviations,
    std::vector<double>& filtered
) {
    if (values.empty()) return 0.0;
    if (values.size() < 3) return average16(values);

    work.assign(values.begin(), values.end());

    for (int iteration = 0; iteration < 3; ++iteration) {
        if (work.size() < 3) break;

        const double center = median16(work);

        deviations.clear();

        for (double value : work) {
            deviations.push_back(std::abs(value - center));
        }

        const double mad = median16(deviations);

        filtered.clear();

        if (mad < 0.000001) {
            for (double value : work) {
                if (std::abs(value - center) < 0.000001) {
                    filtered.push_back(value);
                }
            }

            if (filtered.empty()) return center;

            work.assign(filtered.begin(), filtered.end());
            break;
        }

        const double threshold = 3.0 * 1.4826 * mad;

        for (double value : work) {
            if (std::abs(value - center) <= threshold) {
                filtered.push_back(value);
            }
        }

        if (filtered.empty()) return center;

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
    if (frames.size() < 2 || pixelCount == 0 || output == nullptr) {
        return false;
    }

    if (method < 0 || method > 2) return false;

    for (const auto* frame : frames) {
        if (frame == nullptr) return false;
    }

    // Fast paths avoid floating-point vectors and repeated allocations.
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
    std::vector<double> samples, work, deviations, filtered;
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

}
