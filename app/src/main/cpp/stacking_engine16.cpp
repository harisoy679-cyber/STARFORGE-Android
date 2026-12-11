
#include "stacking_engine16.h"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <utility>
#include <vector>

namespace starforge {

static double average16(const std::vector<double>& values) {
    if (values.empty()) return 0.0;

    double sum = 0.0;

    for (double value : values) {
        sum += value;
    }

    return sum / static_cast<double>(values.size());
}

static double median16(std::vector<double> values) {
    if (values.empty()) return 0.0;

    std::sort(values.begin(), values.end());

    const std::size_t middle = values.size() / 2;

    if (values.size() % 2 == 0) {
        return (values[middle - 1] + values[middle]) / 2.0;
    }

    return values[middle];
}

// Robust Sigma Clipping menggunakan median dan MAD.
static double sigma16(const std::vector<double>& values) {
    if (values.empty()) return 0.0;

    if (values.size() < 3) {
        return average16(values);
    }

    std::vector<double> samples = values;

    for (int iteration = 0; iteration < 3; ++iteration) {
        if (samples.size() < 3) break;

        const double center = median16(samples);

        std::vector<double> deviations;
        deviations.reserve(samples.size());

        for (double value : samples) {
            deviations.push_back(std::abs(value - center));
        }

        const double mad = median16(deviations);

        // Jika MAD hampir nol, pertahankan nilai yang
        // sama dengan median untuk membuang pencilan ekstrem.
        if (mad < 0.000001) {
            std::vector<double> filtered;

            for (double value : samples) {
                if (std::abs(value - center) < 0.000001) {
                    filtered.push_back(value);
                }
            }

            if (filtered.empty()) {
                return center;
            }

            samples = std::move(filtered);
            break;
        }

        // Estimasi standar deviasi yang lebih tahan outlier.
        const double robustSigma = 1.4826 * mad;
        const double threshold = 3.0 * robustSigma;

        std::vector<double> filtered;
        filtered.reserve(samples.size());

        for (double value : samples) {
            if (std::abs(value - center) <= threshold) {
                filtered.push_back(value);
            }
        }

        if (filtered.empty()) {
            return center;
        }

        if (filtered.size() == samples.size()) {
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

    if (method < 0 || method > 2) {
        return false;
    }

    for (const auto* frame : frames) {
        if (frame == nullptr) {
            return false;
        }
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
