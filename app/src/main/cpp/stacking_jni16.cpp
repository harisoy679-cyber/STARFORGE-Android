
#include <jni.h>

#include "stacking_engine16.h"

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <fstream>
#include <limits>
#include <string>
#include <vector>

struct Ppm16Stream {
    std::ifstream file;
    unsigned int width = 0;
    unsigned int height = 0;
};

static bool readToken16(
    std::istream& stream,
    std::string& token
) {
    token.clear();
    char ch;

    while (stream.get(ch)) {
        if (ch == '#') {
            stream.ignore(
                std::numeric_limits<std::streamsize>::max(),
                '\n'
            );
            continue;
        }

        if (ch == ' ' || ch == '\n' ||
            ch == '\r' || ch == '\t') {
            continue;
        }

        token.push_back(ch);
        break;
    }

    while (stream.get(ch)) {
        if (ch == ' ' || ch == '\n' ||
            ch == '\r' || ch == '\t') {
            if (ch == '\r' && stream.peek() == '\n') {
                stream.get();
            }
            return true;
        }

        if (ch == '#') {
            stream.ignore(
                std::numeric_limits<std::streamsize>::max(),
                '\n'
            );
            return true;
        }

        token.push_back(ch);
    }

    return !token.empty();
}

static bool openPpm16(
    const std::string& path,
    Ppm16Stream& image
) {
    image.file.open(path, std::ios::binary);

    if (!image.file.is_open()) return false;

    std::string token;

    try {
        if (!readToken16(image.file, token) || token != "P6") {
            return false;
        }

        if (!readToken16(image.file, token)) return false;
        const unsigned long width = std::stoul(token);

        if (!readToken16(image.file, token)) return false;
        const unsigned long height = std::stoul(token);

        if (!readToken16(image.file, token) || token != "65535") {
            return false;
        }

        if (width == 0 || height == 0 ||
            width > std::numeric_limits<unsigned int>::max() ||
            height > std::numeric_limits<unsigned int>::max()) {
            return false;
        }

        image.width = static_cast<unsigned int>(width);
        image.height = static_cast<unsigned int>(height);

        return true;

    } catch (...) {
        return false;
    }
}

static jstring makeResult16(
    JNIEnv* env,
    const std::string& message
) {
    return env->NewStringUTF(message.c_str());
}

extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_stackRgbPpm16Files(
    JNIEnv* env,
    jobject,
    jobjectArray inputPaths,
    jstring outputPath,
    jint method
) {
    if (inputPaths == nullptr || outputPath == nullptr) {
        return makeResult16(env, "ERROR|Invalid input");
    }

    const jsize frameCount = env->GetArrayLength(inputPaths);

    if (frameCount < 2) {
        return makeResult16(env, "ERROR|At least two frames required");
    }

    if (method < 0 || method > 2) {
        return makeResult16(env, "ERROR|Invalid stacking method");
    }

    const char* outputChars =
        env->GetStringUTFChars(outputPath, nullptr);

    if (outputChars == nullptr) {
        return makeResult16(env, "ERROR|Cannot read output path");
    }

    const std::string outputFile(outputChars);
    env->ReleaseStringUTFChars(outputPath, outputChars);

    try {
        std::vector<Ppm16Stream> images(
            static_cast<std::size_t>(frameCount)
        );

        for (jsize i = 0; i < frameCount; ++i) {
            auto pathObject = static_cast<jstring>(
                env->GetObjectArrayElement(inputPaths, i)
            );

            if (pathObject == nullptr) {
                return makeResult16(env, "ERROR|Empty input path");
            }

            const char* pathChars =
                env->GetStringUTFChars(pathObject, nullptr);

            if (pathChars == nullptr) {
                env->DeleteLocalRef(pathObject);
                return makeResult16(env, "ERROR|Cannot read input path");
            }

            const std::string path(pathChars);

            env->ReleaseStringUTFChars(pathObject, pathChars);
            env->DeleteLocalRef(pathObject);

            if (!openPpm16(path, images[static_cast<std::size_t>(i)])) {
                return makeResult16(
                    env,
                    "ERROR|Cannot open PPM16 frame " +
                    std::to_string(i + 1)
                );
            }

            if (i > 0 &&
                (images[i].width != images[0].width ||
                 images[i].height != images[0].height)) {
                return makeResult16(
                    env,
                    "ERROR|PPM16 frame dimensions do not match"
                );
            }
        }

        const std::size_t width = images[0].width;
        const std::size_t height = images[0].height;

        if (width > std::numeric_limits<std::size_t>::max() / 3) {
            return makeResult16(env, "ERROR|Image width too large");
        }

        const std::size_t samplesPerRow = width * 3;

        if (samplesPerRow >
            std::numeric_limits<std::size_t>::max() / 2) {
            return makeResult16(env, "ERROR|Image row too large");
        }

        const std::size_t rowBytes = samplesPerRow * 2;

        if (rowBytes > static_cast<std::size_t>(
                std::numeric_limits<std::streamsize>::max())) {
            return makeResult16(env, "ERROR|Image row too large");
        }

        std::vector<std::vector<unsigned char>> byteBuffers(
            static_cast<std::size_t>(frameCount),
            std::vector<unsigned char>(rowBytes)
        );

        std::vector<std::vector<std::uint16_t>> rowBuffers(
            static_cast<std::size_t>(frameCount),
            std::vector<std::uint16_t>(samplesPerRow)
        );

        std::vector<const std::uint16_t*> rowPointers(
            static_cast<std::size_t>(frameCount)
        );

        std::vector<std::uint16_t> outputRow(samplesPerRow);
        std::vector<unsigned char> outputBytes(rowBytes);

        std::ofstream output(
            outputFile,
            std::ios::binary | std::ios::trunc
        );

        if (!output.is_open()) {
            return makeResult16(env, "ERROR|Cannot create output file");
        }

        output << "P6\n"
               << width << " "
               << height << "\n65535\n";

        if (!output) {
            output.close();
            std::remove(outputFile.c_str());
            return makeResult16(env, "ERROR|Cannot write output header");
        }

        for (std::size_t y = 0; y < height; ++y) {
            for (jsize i = 0; i < frameCount; ++i) {
                const std::size_t index = static_cast<std::size_t>(i);

                auto& bytes = byteBuffers[index];
                auto& samples = rowBuffers[index];

                images[index].file.read(
                    reinterpret_cast<char*>(bytes.data()),
                    static_cast<std::streamsize>(rowBytes)
                );

                if (images[index].file.gcount() !=
                    static_cast<std::streamsize>(rowBytes)) {
                    output.close();
                    std::remove(outputFile.c_str());

                    return makeResult16(
                        env,
                        "ERROR|Incomplete PPM16 data in frame " +
                        std::to_string(i + 1)
                    );
                }

                for (std::size_t sample = 0;
                     sample < samplesPerRow; ++sample) {
                    const std::size_t offset = sample * 2;

                    samples[sample] =
                        static_cast<std::uint16_t>(
                            (static_cast<unsigned int>(bytes[offset]) << 8) |
                            static_cast<unsigned int>(bytes[offset + 1])
                        );
                }

                rowPointers[index] = samples.data();
            }

            if (!starforge::stackRgbFrames16(
                    rowPointers,
                    width,
                    method,
                    outputRow.data())) {
                output.close();
                std::remove(outputFile.c_str());

                return makeResult16(env, "ERROR|16-bit stacking failed");
            }

            for (std::size_t sample = 0;
                 sample < samplesPerRow; ++sample) {
                const std::uint16_t value = outputRow[sample];

                outputBytes[sample * 2] =
                    static_cast<unsigned char>(value >> 8);

                outputBytes[sample * 2 + 1] =
                    static_cast<unsigned char>(value & 0xFF);
            }

            output.write(
                reinterpret_cast<const char*>(outputBytes.data()),
                static_cast<std::streamsize>(rowBytes)
            );

            if (!output) {
                output.close();
                std::remove(outputFile.c_str());

                return makeResult16(env, "ERROR|Failed writing PPM16 row");
            }
        }

        output.close();

        if (!output) {
            std::remove(outputFile.c_str());
            return makeResult16(env, "ERROR|Failed closing PPM16 output");
        }

        return makeResult16(
            env,
            "OK|" + std::to_string(width) +
            "|" + std::to_string(height) +
            "|" + outputFile
        );

    } catch (...) {
        std::remove(outputFile.c_str());
        return makeResult16(env, "ERROR|Unexpected 16-bit stacking error");
    }
}
