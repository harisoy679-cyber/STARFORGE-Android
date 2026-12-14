#include "stacking_engine16.h"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <thread>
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

// Approximate linear-signal noise floor in the 16-bit integration domain.
// A non-zero floor is essential for quantized dark-sky data where MAD can be
// exactly zero. It prevents small registered-star fluctuations from being
// treated as mathematical outliers; extreme defects remain rejectable.
static double signalNoiseFloor16(double center) {
    return std::max(16.0, 2.5 * std::sqrt(std::max(0.0, center) + 1.0));
}

// DSS-style Kappa-Sigma clipping: iteratively reject samples outside kappa
// standard deviations from the current mean. Kept separate from MAD-based
// Sigma Clipping because the two methods behave differently on sparse data.
static double kappaSigma16(
    const std::vector<std::uint16_t>& values,
    std::vector<std::uint16_t>& work,
    std::vector<std::uint16_t>& filtered
) {
    if (values.empty()) return 0.0;
    if (values.size() < 3) return average16(values);
    work.assign(values.begin(), values.end());
    constexpr double kappa = 2.5;
    constexpr int maxIterations = 5;

    for (int iteration = 0; iteration < maxIterations; ++iteration) {
        if (work.size() < 3) break;
        const double mean = average16(work);
        double squared = 0.0;
        for (const auto value : work) {
            const double delta = static_cast<double>(value) - mean;
            squared += delta * delta;
        }
        const double sigma = std::sqrt(squared / static_cast<double>(work.size()));
        if (!std::isfinite(sigma) || sigma <= 0.0) break;

        const double limit = kappa * sigma;
        filtered.clear();
        for (const auto value : work) {
            if (std::abs(static_cast<double>(value) - mean) <= limit)
                filtered.push_back(value);
        }
        if (filtered.size() < 2 || filtered.size() == work.size()) break;
        work.assign(filtered.begin(), filtered.end());
    }
    return average16(work);
}

static double sigma16(
    const std::vector<std::uint16_t>& values,
    std::vector<std::uint16_t>& work,
    std::vector<std::uint32_t>& deviations,
    std::vector<std::uint16_t>& filtered
) {
    if (values.empty()) return 0.0;
    // With fewer than five samples there is insufficient redundancy to
    // distinguish a faint star present in one exposure from a transient.
    // Use integration rather than destructive rejection for these small sets.
    if (values.size() < 5) return average16(values);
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
        const double center = static_cast<double>(center2) * 0.5;
        const double threshold = std::max(
            3.7065 * static_cast<double>(mad4) * 0.5,
            signalNoiseFloor16(center));
        const double threshold2 = threshold * 2.0;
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

// Median Kappa-Sigma: use the median as the center and scaled MAD as a
// robust sigma estimate, then iteratively reject cosmic-ray/hot-pixel outliers.
static double medianKappaSigma16(
    const std::vector<std::uint16_t>& values,
    std::vector<std::uint16_t>& work,
    std::vector<std::uint32_t>& deviations,
    std::vector<std::uint16_t>& filtered
) {
    if (values.empty()) return 0.0;
    if (values.size() < 5) return average16(values);
    work.assign(values.begin(), values.end());
    constexpr double kappa = 2.5;
    constexpr int maxIterations = 5;
    for (int iteration = 0; iteration < maxIterations; ++iteration) {
        if (work.size() < 5) break;
        const double center = static_cast<double>(medianTwice(work)) * 0.5;
        deviations.clear();
        for (const auto value : work) {
            const double delta = std::abs(static_cast<double>(value) - center);
            deviations.push_back(static_cast<std::uint32_t>(std::llround(delta * 2.0)));
        }
        const double mad = static_cast<double>(medianTwice(deviations)) * 0.25;
        const double sigma = 1.4826 * mad;
        const double threshold = std::max(kappa * sigma, signalNoiseFloor16(center));
        filtered.clear();
        for (const auto value : work) {
            if (std::abs(static_cast<double>(value) - center) <= threshold)
                filtered.push_back(value);
        }
        if (filtered.size() < 2 || filtered.size() == work.size()) break;
        work.assign(filtered.begin(), filtered.end());
    }
    return average16(work);
}

// Split independent output pixels across a small number of workers. Each worker
// owns its scratch buffers, so the hot pixel loop has no locks or shared allocation.
template <typename Function>
static void parallelPixels(std::size_t pixelCount, Function&& function) {
    const unsigned int reported = std::thread::hardware_concurrency();
    const std::size_t workerCount = std::min<std::size_t>(
        pixelCount, std::max<std::size_t>(1, std::min<unsigned int>(reported ? reported : 2U, 4U)));
    if (workerCount <= 1 || pixelCount < 32768) {
        function(0, pixelCount);
        return;
    }
    std::vector<std::thread> workers;
    workers.reserve(workerCount);
    const std::size_t chunk = (pixelCount + workerCount - 1) / workerCount;
    for (std::size_t worker = 0; worker < workerCount; ++worker) {
        const std::size_t begin = worker * chunk;
        const std::size_t end = std::min(pixelCount, begin + chunk);
        if (begin >= end) break;
        workers.emplace_back([&, begin, end] { function(begin, end); });
    }
    for (auto& worker : workers) worker.join();
}

bool stackRgbFrames16(
    const std::vector<const std::uint16_t*>& frames,
    std::size_t pixelCount,
    int method,
    std::uint16_t* output
) {
    if (frames.size() < 2 || pixelCount == 0 || output == nullptr) return false;
    if (method < 0 || method > 4) return false;
    for (const auto* frame : frames) if (frame == nullptr) return false;

    parallelPixels(pixelCount, [&](std::size_t begin, std::size_t end) {
        std::vector<std::uint16_t> samples, work, filtered;
        std::vector<std::uint32_t> deviations;
        samples.reserve(frames.size());
        work.reserve(frames.size());
        filtered.reserve(frames.size());
        deviations.reserve(frames.size());

        for (std::size_t pixel = begin; pixel < end; ++pixel) {
            for (std::size_t channel = 0; channel < 3; ++channel) {
                const std::size_t offset = pixel * 3 + channel;
                if (method == 0) {
                    std::uint64_t sum = 0;
                    for (const auto* frame : frames) sum += frame[offset];
                    output[offset] = static_cast<std::uint16_t>(
                        (sum + frames.size() / 2) / frames.size());
                    continue;
                }

                samples.clear();
                for (const auto* frame : frames) samples.push_back(frame[offset]);
                if (method == 1) {
                    const std::size_t middle = samples.size() / 2;
                    std::nth_element(samples.begin(), samples.begin() + middle, samples.end());
                    std::uint32_t value = samples[middle];
                    if (samples.size() % 2 == 0) {
                        const auto lower = *std::max_element(samples.begin(), samples.begin() + middle);
                        value = (static_cast<std::uint32_t>(lower) + value + 1U) / 2U;
                    }
                    output[offset] = static_cast<std::uint16_t>(value);
                    continue;
                }

                const double result = std::clamp(
                    method == 2
                        ? sigma16(samples, work, deviations, filtered)
                        : (method == 3 ? kappaSigma16(samples, work, filtered) : medianKappaSigma16(samples, work, deviations, filtered)),
                    0.0, 65535.0);
                output[offset] = static_cast<std::uint16_t>(std::round(result));
            }
        }
    });
    return true;
}


bool stackRgbFrames16Masked(
    const std::vector<const std::uint16_t*>& frames,
    const std::vector<const std::uint8_t*>& masks,
    std::size_t pixelCount,
    int method,
    std::uint16_t* output
) {
    if (frames.size() < 2 || masks.size() != frames.size() ||
        pixelCount == 0 || output == nullptr || method < 0 || method > 4) return false;
    for (std::size_t i = 0; i < frames.size(); ++i)
        if (frames[i] == nullptr || masks[i] == nullptr) return false;

    parallelPixels(pixelCount, [&](std::size_t begin, std::size_t end) {
        std::vector<std::uint16_t> samples, work, filtered;
        std::vector<std::uint32_t> deviations;
        samples.reserve(frames.size());
        work.reserve(frames.size());
        filtered.reserve(frames.size());
        deviations.reserve(frames.size());
        for (std::size_t pixel = begin; pixel < end; ++pixel) {
            // Check coverage once. The previous code built a temporary vector
            // of dummy zeros, then cleared it, adding one allocation-capable
            // sample pass per pixel before the three real channel passes.
            bool hasValidSample = false;
            for (std::size_t frame = 0; frame < frames.size(); ++frame) {
                if (masks[frame][pixel] != 0) {
                    hasValidSample = true;
                    break;
                }
            }
            if (!hasValidSample) {
                output[pixel * 3] = output[pixel * 3 + 1] = output[pixel * 3 + 2] = 0;
                continue;
            }
            for (std::size_t channel = 0; channel < 3; ++channel) {
                samples.clear();
                for (std::size_t frame = 0; frame < frames.size(); ++frame)
                    if (masks[frame][pixel] != 0)
                        samples.push_back(frames[frame][pixel * 3 + channel]);
                double result = 0.0;
                if (method == 0) result = average16(samples);
                else if (method == 1) result = static_cast<double>(medianTwice(samples)) * 0.5;
                else if (method == 2) result = sigma16(samples, work, deviations, filtered);
                else if (method == 3) result = kappaSigma16(samples, work, filtered);
                else result = medianKappaSigma16(samples, work, deviations, filtered);
                output[pixel * 3 + channel] = static_cast<std::uint16_t>(
                    std::round(std::clamp(result, 0.0, 65535.0)));
            }
        }
    });
    return true;
}

} // namespace starforge
