
#include <jni.h>
#include <libraw/libraw.h>

#include <cstdint>
#include <fstream>
#include <filesystem>
#include <cstdio>
#include <vector>
#include <algorithm>
#include <limits>
#include <string>
#include <cmath>

extern "C" int32_t sf_composite_layers(const float*, const float*, float, float*, size_t);
extern "C" int32_t sf_extract_star_layer_tiled(const float*, const float*, float*, size_t, size_t);
extern "C" int32_t sf_composite_layers_tiled(const float*, const float*, float, float*, size_t, size_t);

static jstring makeResult(JNIEnv* env, const std::string& value) {
    return env->NewStringUTF(value.c_str());
}

extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_rustCoreSelfTest(JNIEnv* env, jobject) {
    const float base[3] = {0.1f, 0.2f, 0.3f};
    const float stars[3] = {0.4f, -0.2f, 0.1f};
    float output[3] = {};
    const int status = sf_composite_layers(base, stars, 0.5f, output, 3);
    if (status != 0 || std::fabs(output[0] - 0.3f) > 1.0e-6f ||
        std::fabs(output[1] - 0.1f) > 1.0e-6f ||
        std::fabs(output[2] - 0.35f) > 1.0e-6f) {
        return makeResult(env, "RUST_CORE_TEST_FAILED|status=" + std::to_string(status));
    }
    return makeResult(env, "RUST_CORE_OK|RGB32F compositor linked and verified");
}

extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_rustTileSelfTest(JNIEnv* env, jobject) {
    // Three RGB pixels, processed in two bounded tiles (6 samples + 3 samples).
    const float original[9] = {0.2f, 0.4f, 0.8f, 0.05f, 0.01f, 0.3f, 0.7f, 0.6f, 0.2f};
    const float starless[9] = {0.1f, 0.35f, 0.7f, 0.08f, 0.02f, 0.1f, 0.5f, 0.5f, 0.1f};
    float stars[9] = {};
    float output[9] = {};
    const int extractStatus = sf_extract_star_layer_tiled(original, starless, stars, 9, 6);
    const int compositeStatus = sf_composite_layers_tiled(starless, stars, 1.0f, output, 9, 6);
    if (extractStatus != 0 || compositeStatus != 0) {
        return makeResult(env, "RUST_TILE_TEST_FAILED|extract=" + std::to_string(extractStatus) +
            "|composite=" + std::to_string(compositeStatus));
    }
    for (size_t i = 0; i < 9; ++i) {
        if (std::fabs(output[i] - original[i]) > 1.0e-6f) {
            return makeResult(env, "RUST_TILE_TEST_FAILED|reconstruction");
        }
    }
    return makeResult(env, "RUST_TILE_OK|bounded tile extraction and recomposition verified");
}


/// Streaming file bridge for the Stars / Starless layer workflow.
/// Inputs and output are raw interleaved RGB32F linear-light samples.
/// mode 0: output signed residual (original - starless).
/// mode 1: output recomposed image (starless + opacity * stars).
extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_processStarLayerFiles(
        JNIEnv* env, jobject, jstring firstPath, jstring secondPath,
        jstring outputPath, jint width, jint height, jint tilePixels,
        jint mode, jfloat opacity) {
    if (!firstPath || !secondPath || !outputPath || width <= 0 || height <= 0 ||
        tilePixels <= 0 || (mode != 0 && mode != 1) ||
        !std::isfinite(opacity) || opacity < 0.0f || opacity > 1.0f) {
        return makeResult(env, "ERROR|Invalid layer processing arguments");
    }
    const char* firstUtf = env->GetStringUTFChars(firstPath, nullptr);
    const char* secondUtf = env->GetStringUTFChars(secondPath, nullptr);
    const char* outputUtf = env->GetStringUTFChars(outputPath, nullptr);
    if (!firstUtf || !secondUtf || !outputUtf) {
        if (firstUtf) env->ReleaseStringUTFChars(firstPath, firstUtf);
        if (secondUtf) env->ReleaseStringUTFChars(secondPath, secondUtf);
        if (outputUtf) env->ReleaseStringUTFChars(outputPath, outputUtf);
        return makeResult(env, "ERROR|Unable to read layer file paths");
    }
    const std::string first(firstUtf), second(secondUtf), output(outputUtf);
    env->ReleaseStringUTFChars(firstPath, firstUtf);
    env->ReleaseStringUTFChars(secondPath, secondUtf);
    env->ReleaseStringUTFChars(outputPath, outputUtf);

    const std::uint64_t pixels = static_cast<std::uint64_t>(width) * static_cast<std::uint64_t>(height);
    if (pixels == 0 || pixels > (static_cast<std::uint64_t>(SIZE_MAX) / (3U * sizeof(float)))) {
        return makeResult(env, "ERROR|Image dimensions overflow");
    }
    const std::size_t samples = static_cast<std::size_t>(pixels * 3U);
    const std::uint64_t expectedBytes = static_cast<std::uint64_t>(samples) * sizeof(float);
    std::error_code ec;
    if (std::filesystem::file_size(first, ec) != expectedBytes || ec ||
        std::filesystem::file_size(second, ec) != expectedBytes || ec) {
        return makeResult(env, "ERROR|RGB32F input size does not match dimensions");
    }
    if (output == first || output == second || first == second) {
        return makeResult(env, "ERROR|Layer input and output paths must be distinct");
    }

    const std::string temporary = output + ".part";
    std::ifstream inputA(first, std::ios::binary);
    std::ifstream inputB(second, std::ios::binary);
    std::ofstream destination(temporary, std::ios::binary | std::ios::trunc);
    if (!inputA || !inputB || !destination) {
        return makeResult(env, "ERROR|Cannot open layer input or output file");
    }

    const std::size_t tileSamples = std::max<std::size_t>(3U,
        std::min<std::size_t>(static_cast<std::size_t>(tilePixels) * 3U, samples) / 3U * 3U);
    std::vector<float> bufferA(tileSamples), bufferB(tileSamples), result(tileSamples);
    std::size_t processed = 0;
    while (processed < samples) {
        const std::size_t count = std::min(tileSamples, samples - processed);
        const std::size_t bytes = count * sizeof(float);
        inputA.read(reinterpret_cast<char*>(bufferA.data()), static_cast<std::streamsize>(bytes));
        inputB.read(reinterpret_cast<char*>(bufferB.data()), static_cast<std::streamsize>(bytes));
        if (!inputA || !inputB) {
            destination.close();
            std::remove(temporary.c_str());
            return makeResult(env, "ERROR|Unexpected end of layer input");
        }
        const int status = mode == 0
            ? sf_extract_star_layer_tiled(bufferA.data(), bufferB.data(), result.data(), count, count)
            : sf_composite_layers_tiled(bufferA.data(), bufferB.data(), opacity, result.data(), count, count);
        if (status != 0) {
            destination.close();
            std::remove(temporary.c_str());
            return makeResult(env, "ERROR|Rust layer kernel rejected tile: " + std::to_string(status));
        }
        destination.write(reinterpret_cast<const char*>(result.data()), static_cast<std::streamsize>(bytes));
        if (!destination) {
            destination.close();
            std::remove(temporary.c_str());
            return makeResult(env, "ERROR|Failed writing layer output");
        }
        processed += count;
    }
    destination.close();
    if (!destination) {
        std::remove(temporary.c_str());
        return makeResult(env, "ERROR|Failed finalizing layer output");
    }
    std::remove(output.c_str());
    if (std::rename(temporary.c_str(), output.c_str()) != 0) {
        std::remove(temporary.c_str());
        return makeResult(env, "ERROR|Cannot publish layer output");
    }
    return makeResult(env, "OK|processed_samples=" + std::to_string(processed) +
        "|tile_samples=" + std::to_string(tileSamples) + "|" + output);
}

extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_engineStatus(
        JNIEnv* env, jobject) {
    const char* version = LibRaw::version();
    std::string status = "STARFORGE native core loaded. LibRaw ";
    status += version ? version : "version unavailable";
    status += " connected.";
    return makeResult(env, status);
}

extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_decodeRawMosaic(
        JNIEnv* env, jobject, jstring inputPath, jstring outputPath) {
    if (!inputPath || !outputPath)
        return makeResult(env, "ERROR|Invalid file path");

    const char* in = env->GetStringUTFChars(inputPath, nullptr);
    const char* out = env->GetStringUTFChars(outputPath, nullptr);
    if (!in || !out) {
        if (in) env->ReleaseStringUTFChars(inputPath, in);
        if (out) env->ReleaseStringUTFChars(outputPath, out);
        return makeResult(env, "ERROR|Unable to read file path");
    }

    std::string input(in), output(out);
    env->ReleaseStringUTFChars(inputPath, in);
    env->ReleaseStringUTFChars(outputPath, out);

    try {
        LibRaw processor;
        int result = processor.open_file(input.c_str());
        if (result != LIBRAW_SUCCESS)
            return makeResult(env, "ERROR|LibRaw open failed: " + std::to_string(result));

        result = processor.unpack();
        if (result != LIBRAW_SUCCESS)
            return makeResult(env, "ERROR|LibRaw unpack failed: " + std::to_string(result));

        unsigned int width = processor.imgdata.sizes.raw_width;
        unsigned int height = processor.imgdata.sizes.raw_height;
        const auto* pixels = processor.imgdata.rawdata.raw_image;

        if (!pixels || !width || !height)
            return makeResult(env, "ERROR|RAW mosaic unavailable");

        std::ofstream file(output, std::ios::binary | std::ios::trunc);
        if (!file)
            return makeResult(env, "ERROR|Cannot create PGM file");

        file << "P5\n" << width << " " << height << "\n65535\n";

        for (unsigned int y = 0; y < height; ++y) {
            for (unsigned int x = 0; x < width; ++x) {
                uint16_t value = pixels[static_cast<size_t>(y) * width + x];
                unsigned char bytes[2] = {
                    static_cast<unsigned char>(value >> 8),
                    static_cast<unsigned char>(value & 0xff)
                };
                file.write(reinterpret_cast<const char*>(bytes), 2);
            }
        }

        file.close();
        if (!file)
            return makeResult(env, "ERROR|Failed writing PGM data");

        return makeResult(env, "OK|" + std::to_string(width) + "|" +
            std::to_string(height) + "|" +
            std::to_string(processor.imgdata.idata.filters) + "|" + output);
    } catch (...) {
        return makeResult(env, "ERROR|Unexpected RAW decoding failure");
    }
}

extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_demosaicRawToPpm(
        JNIEnv* env, jobject, jstring inputPath, jstring outputPath) {
    if (!inputPath || !outputPath)
        return makeResult(env, "ERROR|Invalid file path");

    const char* in = env->GetStringUTFChars(inputPath, nullptr);
    const char* out = env->GetStringUTFChars(outputPath, nullptr);
    if (!in || !out) {
        if (in) env->ReleaseStringUTFChars(inputPath, in);
        if (out) env->ReleaseStringUTFChars(outputPath, out);
        return makeResult(env, "ERROR|Unable to read file path");
    }

    std::string input(in), output(out);
    env->ReleaseStringUTFChars(inputPath, in);
    env->ReleaseStringUTFChars(outputPath, out);

    try {
        LibRaw processor;
        int result = processor.open_file(input.c_str());
        if (result != LIBRAW_SUCCESS)
            return makeResult(env, "ERROR|LibRaw open failed: " + std::to_string(result));

        result = processor.unpack();
        if (result != LIBRAW_SUCCESS)
            return makeResult(env, "ERROR|LibRaw unpack failed: " + std::to_string(result));

        processor.imgdata.params.output_bps = 8;
        processor.imgdata.params.output_color = 1;
        processor.imgdata.params.use_camera_wb = 1;
        processor.imgdata.params.use_auto_wb = 0;
        processor.imgdata.params.no_auto_bright = 1;
        processor.imgdata.params.user_qual = 3;

        result = processor.dcraw_process();
        if (result != LIBRAW_SUCCESS)
            return makeResult(env, "ERROR|Demosaicing failed: " + std::to_string(result));

        int memoryError = LIBRAW_SUCCESS;
        libraw_processed_image_t* image =
            processor.dcraw_make_mem_image(&memoryError);

        if (!image)
            return makeResult(env, "ERROR|Cannot create RGB image: " + std::to_string(memoryError));

        if (image->type != LIBRAW_IMAGE_BITMAP || image->bits != 8 ||
            image->colors < 3 || !image->width || !image->height) {
            LibRaw::dcraw_clear_mem(image);
            return makeResult(env, "ERROR|Unexpected RGB image format");
        }

        std::ofstream file(output, std::ios::binary | std::ios::trunc);
        if (!file) {
            LibRaw::dcraw_clear_mem(image);
            return makeResult(env, "ERROR|Cannot create PPM file");
        }

        file << "P6\n" << image->width << " " << image->height << "\n255\n";

        const unsigned int channels = image->colors;
        const unsigned char* source = image->data;

        for (unsigned int y = 0; y < image->height; ++y) {
            for (unsigned int x = 0; x < image->width; ++x) {
                size_t offset =
                    (static_cast<size_t>(y) * image->width + x) * channels;
                file.write(reinterpret_cast<const char*>(source + offset), 3);
            }
        }

        file.close();
        unsigned int width = image->width;
        unsigned int height = image->height;
        LibRaw::dcraw_clear_mem(image);

        if (!file)
            return makeResult(env, "ERROR|Failed writing RGB image");

        return makeResult(env, "OK|" + std::to_string(width) + "|" +
            std::to_string(height) + "|" + output);
    } catch (...) {
        return makeResult(env, "ERROR|Unexpected demosaicing failure");
    }
}
