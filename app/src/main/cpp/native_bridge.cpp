
#include <jni.h>
#include <libraw/libraw.h>

#include <cstdint>
#include <fstream>
#include <string>

static jstring makeResult(JNIEnv* env, const std::string& value) {
    return env->NewStringUTF(value.c_str());
}

extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_engineStatus(
        JNIEnv* env,
        jobject) {

    const char* version = LibRaw::version();

    std::string status =
        "STARFORGE native core loaded. LibRaw ";

    status += version ? version : "version unavailable";

    status += " connected.";

    return makeResult(env, status);
}

extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_decodeRawMosaic(
        JNIEnv* env,
        jobject,
        jstring inputPath,
        jstring outputPath) {

    if (inputPath == nullptr || outputPath == nullptr) {
        return makeResult(env, "ERROR|Invalid file path");
    }

    const char* inputChars =
        env->GetStringUTFChars(inputPath, nullptr);

    const char* outputChars =
        env->GetStringUTFChars(outputPath, nullptr);

    if (inputChars == nullptr || outputChars == nullptr) {
        if (inputChars != nullptr) {
            env->ReleaseStringUTFChars(inputPath, inputChars);
        }

        if (outputChars != nullptr) {
            env->ReleaseStringUTFChars(outputPath, outputChars);
        }

        return makeResult(env, "ERROR|Unable to read file path");
    }

    std::string input(inputChars);
    std::string output(outputChars);

    env->ReleaseStringUTFChars(inputPath, inputChars);
    env->ReleaseStringUTFChars(outputPath, outputChars);

    try {
        LibRaw processor;

        int result = processor.open_file(input.c_str());

        if (result != LIBRAW_SUCCESS) {
            return makeResult(
                env,
                "ERROR|LibRaw open_file failed: " +
                std::to_string(result)
            );
        }

        result = processor.unpack();

        if (result != LIBRAW_SUCCESS) {
            return makeResult(
                env,
                "ERROR|LibRaw unpack failed: " +
                std::to_string(result)
            );
        }

        const auto width =
            processor.imgdata.sizes.raw_width;

        const auto height =
            processor.imgdata.sizes.raw_height;

        const auto* pixels =
            processor.imgdata.rawdata.raw_image;

        if (pixels == nullptr || width == 0 || height == 0) {
            return makeResult(
                env,
                "ERROR|RAW mosaic pixel buffer unavailable"
            );
        }

        std::ofstream file(
            output,
            std::ios::binary | std::ios::trunc
        );

        if (!file.is_open()) {
            return makeResult(
                env,
                "ERROR|Cannot create output file"
            );
        }

        // 16-bit PGM stores samples in big-endian order.
        file << "P5\n"
             << width << " " << height << "\n"
             << "65535\n";

        for (unsigned int y = 0; y < height; ++y) {
            for (unsigned int x = 0; x < width; ++x) {
                const std::uint16_t value =
                    pixels[
                        static_cast<std::size_t>(y) * width + x
                    ];

                const unsigned char bytes[2] = {
                    static_cast<unsigned char>((value >> 8) & 0xff),
                    static_cast<unsigned char>(value & 0xff)
                };

                file.write(
                    reinterpret_cast<const char*>(bytes),
                    2
                );
            }
        }

        file.close();

        if (!file) {
            return makeResult(
                env,
                "ERROR|Failed while writing pixel data"
            );
        }

        const unsigned int cfa =
            processor.imgdata.idata.filters;

        return makeResult(
            env,
            "OK|" + std::to_string(width) +
            "|" + std::to_string(height) +
            "|" + std::to_string(cfa) +
            "|" + output
        );

    } catch (...) {
        return makeResult(
            env,
            "ERROR|Unexpected native decoding failure"
        );
    }
}
