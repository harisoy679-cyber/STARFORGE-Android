
#include <jni.h>

#include "stacking_engine.h"

#include <cstdint>
#include <fstream>
#include <string>
#include <vector>
#include <limits>

struct PpmImage {
    unsigned int width = 0;
    unsigned int height = 0;
    std::vector<std::uint8_t> pixels;
};

static bool readPpmToken(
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

static bool loadPpm(
    const std::string& path,
    PpmImage& image
) {
    std::ifstream file(path, std::ios::binary);

    if (!file.is_open()) {
        return false;
    }

    std::string token;

    if (!readPpmToken(file, token) || token != "P6") {
        return false;
    }

    if (!readPpmToken(file, token)) {
        return false;
    }

    try {
        image.width = static_cast<unsigned int>(
            std::stoul(token)
        );

        if (!readPpmToken(file, token)) {
            return false;
        }

        image.height = static_cast<unsigned int>(
            std::stoul(token)
        );

        if (!readPpmToken(file, token) || token != "255") {
            return false;
        }
    } catch (...) {
        return false;
    }

    if (image.width == 0 || image.height == 0) {
        return false;
    }

    const std::uint64_t byteCount =
        static_cast<std::uint64_t>(image.width) *
        image.height * 3;

    if (byteCount > std::numeric_limits<std::size_t>::max()) {
        return false;
    }

    image.pixels.resize(static_cast<std::size_t>(byteCount));

    file.read(
        reinterpret_cast<char*>(image.pixels.data()),
        static_cast<std::streamsize>(byteCount)
    );

    return file.good() ||
           file.gcount() == static_cast<std::streamsize>(byteCount);
}

static jstring makeStackResult(
    JNIEnv* env,
    const std::string& message
) {
    return env->NewStringUTF(message.c_str());
}

extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_stackRgbPpmFiles(
    JNIEnv* env,
    jobject,
    jobjectArray inputPaths,
    jstring outputPath,
    jint method
) {
    if (inputPaths == nullptr || outputPath == nullptr) {
        return makeStackResult(env, "ERROR|Invalid input");
    }

    const jsize frameCount = env->GetArrayLength(inputPaths);

    if (frameCount < 2) {
        return makeStackResult(
            env,
            "ERROR|At least two RGB frames are required"
        );
    }

    if (method < 0 || method > 2) {
        return makeStackResult(env, "ERROR|Invalid stacking method");
    }

    const char* outputChars =
        env->GetStringUTFChars(outputPath, nullptr);

    if (outputChars == nullptr) {
        return makeStackResult(env, "ERROR|Cannot read output path");
    }

    const std::string outputFile(outputChars);

    env->ReleaseStringUTFChars(outputPath, outputChars);

    try {
        std::vector<PpmImage> images;
        images.reserve(static_cast<std::size_t>(frameCount));

        for (jsize i = 0; i < frameCount; ++i) {
            auto pathObject = static_cast<jstring>(
                env->GetObjectArrayElement(inputPaths, i)
            );

            if (pathObject == nullptr) {
                return makeStackResult(env, "ERROR|Empty input path");
            }

            const char* pathChars =
                env->GetStringUTFChars(pathObject, nullptr);

            if (pathChars == nullptr) {
                env->DeleteLocalRef(pathObject);
                return makeStackResult(env, "ERROR|Cannot read input path");
            }

            const std::string path(pathChars);

            env->ReleaseStringUTFChars(pathObject, pathChars);
            env->DeleteLocalRef(pathObject);

            PpmImage image;

            if (!loadPpm(path, image)) {
                return makeStackResult(
                    env,
                    "ERROR|Cannot read RGB PPM frame " +
                    std::to_string(i + 1)
                );
            }

            if (!images.empty() &&
                (image.width != images[0].width ||
                 image.height != images[0].height)) {
                return makeStackResult(
                    env,
                    "ERROR|RGB frame dimensions do not match"
                );
            }

            images.push_back(std::move(image));
        }

        std::vector<const std::uint8_t*> framePointers;
        framePointers.reserve(images.size());

        for (const auto& image : images) {
            framePointers.push_back(image.pixels.data());
        }

        const std::size_t pixelCount =
            static_cast<std::size_t>(images[0].width) *
            images[0].height;

        std::vector<std::uint8_t> output(
            pixelCount * 3
        );

        starforge::StackMethod stackMethod =
            static_cast<starforge::StackMethod>(method);

        const bool success = starforge::stackRgbFrames(
            framePointers,
            pixelCount,
            stackMethod,
            output.data()
        );

        if (!success) {
            return makeStackResult(env, "ERROR|Stacking engine failed");
        }

        std::ofstream file(
            outputFile,
            std::ios::binary | std::ios::trunc
        );

        if (!file.is_open()) {
            return makeStackResult(env, "ERROR|Cannot create output PPM");
        }

        file << "P6\n"
             << images[0].width << " "
             << images[0].height << "\n255\n";

        file.write(
            reinterpret_cast<const char*>(output.data()),
            static_cast<std::streamsize>(output.size())
        );

        file.close();

        if (!file) {
            return makeStackResult(env, "ERROR|Failed writing stacked image");
        }

        return makeStackResult(
            env,
            "OK|" + std::to_string(images[0].width) +
            "|" + std::to_string(images[0].height) +
            "|" + outputFile
        );

    } catch (...) {
        return makeStackResult(
            env,
            "ERROR|Unexpected stacking failure"
        );
    }
}
