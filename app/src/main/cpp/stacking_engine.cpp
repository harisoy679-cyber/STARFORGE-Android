
#include "stacking_engine.h"

#include <algorithm>
#include <cmath>
#include <limits>

namespace starforge {

static double calculateAverage(
    const std::vector<double>& values
) {
    double sum = 0.0;

    for (double value : values) {
        sum += value;
    }

    return sum / static_cast<double>(values.size());
}

static double calculateMedian(
    std::vector<double>& values
) {
    std::sort(values.begin(), values.end());

    const std::size_t middle = values.size() / 2;

    if (values.size() % 2 == 0) {
        return (
            values[middle - 1] + values[middle]
        ) / 2.0;
    }

    return values[middle];
}

static double sigmaClipping(
    const std::vector<double>& values
) {
    if (values.size() < 3) {
        return calculateAverage(values);
    }

    std::vector<double> samples = values;

    for (int iteration = 0; iteration < 3; ++iteration) {
        const double mean = calculateAverage(samples);

        double variance = 0.0;

        for (double value : samples) {
            const double difference = value - mean;
            variance += difference * difference;
        }

        variance /= static_cast<double>(samples.size());

        const double deviation = std::sqrt(variance);

        if (deviation < 0.000001) {
            break;
        }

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

    return calculateAverage(samples);
}

bool stackRgbFrames(
    const std::vector<const std::uint8_t*>& frames,
    std::size_t pixelCount,
    StackMethod method,
    std::uint8_t* output
) {
    if (frames.empty() || pixelCount == 0 || output == nullptr) {
        return false;
    }

    for (const auto* frame : frames) {
        if (frame == nullptr) {
            return false;
        }
    }

    if (method != StackMethod::Average &&
        method != StackMethod::Median &&
        method != StackMethod::SigmaClipping) {
        return false;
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

            switch (method) {
                case StackMethod::Average:
                    result = calculateAverage(samples);
                    break;

                case StackMethod::Median:
                    result = calculateMedian(samples);
                    break;

                case StackMethod::SigmaClipping:
                    result = sigmaClipping(samples);
                    break;
            }

            result = std::clamp(result, 0.0, 255.0);

            output[offset] = static_cast<std::uint8_t>(
                std::round(result)
            );
        }
    }

    return true;
}

}
