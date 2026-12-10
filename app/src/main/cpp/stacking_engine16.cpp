
#include "stacking_engine16.h"

#include <algorithm>
#include <cmath>
#include <vector>

namespace starforge {

static double average16(const std::vector<double>& values) {
    double sum = 0.0;
    for (double value : values) sum += value;
    return sum / static_cast<double>(values.size());
}

static double median16(std::vector<double> values) {
    std::sort(values.begin(), values.end());

    const std::size_t middle = values.size() / 2;

    if (values.size() % 2 == 0) {
        return (values[middle - 1] + values[middle]) / 2.0;
    }

    return values[middle];
}

static double sigma16(const std::vector<double>& values) {
    if (values.size() < 3) return average16(values);

    std::vector<double> samples = values;

    for (int iteration = 0; iteration < 3; ++iteration) {
        const double mean = average16(samples);
        double variance = 0.0;

        for (double value : samples) {
            const double difference = value - mean;
            variance += difference * difference;
        }

        variance /= static_cast<double>(samples.size());
        const double deviation = std::sqrt(variance);

        if (deviation < 0.000001) break;

        std::vector<double> filtered;

        for (double value : samples) {
            if (std::abs(value - mean) <= 2.5 * deviation) {
                filtered.push_back(value);
            }
        }

        if (filtered.empty() || filtered.size() == samples.size()) {
            break;
        }

        samples = std::move(filtered);
    }

    return average16(samples);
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

    std::vector<double> samples;
    samples.reserve(frames.size());

    for (std::size_t pixel = 0; pixel < pixelCount; ++pixel) {
        for (std::size_t channel = 0; channel < 3; ++channel) {
            samples.clear();

            const std::size_t offset = pixel * 3 + channel;

            for (const auto* frame : frames) {
                samples.push_back(
                    static_cast<double>(frame[offset])
                );
            }

            double result = 0.0;

            if (method == 0) {
                result = average16(samples);
            } else if (method == 1) {
                result = median16(samples);
            } else {
                result = sigma16(samples);
            }

            result = std::clamp(result, 0.0, 65535.0);

            output[offset] = static_cast<std::uint16_t>(
                std::round(result)
            );
        }
    }

    return true;
}

}
