
#include <jni.h>

#include "stacking_engine.h"

#include <cstdint>
#include <cstdio>
#include <fstream>
#include <limits>
#include <string>
#include <vector>

struct PpmStream {
    std::ifstream file;
    unsigned int width = 0;
    unsigned int height = 0;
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

static bool openPpm(
    const std::string& path,
    PpmStream& image
) {
    image.file.open(path, std::ios::binary);

    if (!image.file.is_open()) {
        return false;
    }

    std::string token;

    if (!readPpmToken(image.file, token) || token != "P6") {
        return false;
    }

    try {
        if (!readPpmToken(image.file, token)) {
            return false;
        }

        image.width = static_cast<unsigned int>(
            std::stoul(token)
        );

        if (!readPpmToken(image.file, token)) {
            return false;
        }

        image.height = static_cast<unsigned int>(
            std::stoul(token)
        );

        if (!readPpmToken(image.file, token) || token != "255") {
            return false;
        }
    } catch (...) {
        return false;
    }

    return image.width > 0 && image.height > 0;
}

static jstring makeResult(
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
        return makeResult(env, "ERROR|Invalid input");
    }

    const jsize frameCount = env->GetArrayLength(inputPaths);

    if (frameCount < 2) {
        return makeResult(env, "ERROR|At least two frames required");
    }

    if (method < 0 || method > 2) {
        return makeResult(env, "ERROR|Invalid stacking method");
    }

    const char* outputChars =
        env->GetStringUTFChars(outputPath, nullptr);

    if (outputChars == nullptr) {
        return makeResult(env, "ERROR|Cannot read output path");
    }

    const std::string outputFile(outputChars);
    env->ReleaseStringUTFChars(outputPath, outputChars);

    try {
        std::vector<PpmStream> images(
            static_cast<std::size_t>(frameCount)
        );

        for (jsize i = 0; i < frameCount; ++i) {
            auto pathObject = static_cast<jstring>(
                env->GetObjectArrayElement(inputPaths, i)
            );

            if (pathObject == nullptr) {
                return makeResult(env, "ERROR|Empty input path");
            }

            const char* pathChars =
                env->GetStringUTFChars(pathObject, nullptr);

            if (pathChars == nullptr) {
                env->DeleteLocalRef(pathObject);
                return makeResult(env, "ERROR|Cannot read input path");
            }

            const std::string path(pathChars);

            env->ReleaseStringUTFChars(pathObject, pathChars);
            env->DeleteLocalRef(pathObject);

            if (!openPpm(path, images[static_cast<std::size_t>(i)])) {
                return makeResult(
                    env,
                    "ERROR|Cannot open RGB frame " +
                    std::to_string(i + 1)
                );
            }

            if (i > 0 &&
                (images[i].width != images[0].width ||
                 images[i].height != images[0].height)) {
                return makeResult(
                    env,
                    "ERROR|RGB frame dimensions do not match"
                );
            }
        }

        const std::size_t width = images[0].width;
        const std::size_t height = images[0].height;

        if (width > std::numeric_limits<std::size_t>::max() / 3) {
            return makeResult(env, "ERROR|Image width too large");
        }

        const std::size_t rowBytes = width * 3;

        if (rowBytes >
            static_cast<std::size_t>(
                std::numeric_limits<std::streamsize>::max()
            )) {
            return makeResult(env, "ERROR|Image row too large");
        }

        // Allocate only one RGB row per frame.
        std::vector<std::vector<std::uint8_t>> rowBuffers(
            static_cast<std::size_t>(frameCount),
            std::vector<std::uint8_t>(rowBytes)
        );

        std::vector<const std::uint8_t*> rowPointers(
            static_cast<std::size_t>(frameCount)
        );

        std::vector<std::uint8_t> outputRow(rowBytes);

        std::ofstream output(
            outputFile,
            std::ios::binary | std::ios::trunc
        );

        if (!output.is_open()) {
            return makeResult(env, "ERROR|Cannot create output file");
        }

        output << "P6\n"
               << width << " "
               << height << "\n255\n";

        if (!output) {
            output.close();
            std::remove(outputFile.c_str());
            return makeResult(env, "ERROR|Cannot write output header");
        }

        const auto stackMethod =
            static_cast<starforge::StackMethod>(method);

        // Process one row at a time.
        for (std::size_t y = 0; y < height; ++y) {

            for (jsize i = 0; i < frameCount; ++i) {
                auto& buffer = rowBuffers[
                    static_cast<std::size_t>(i)
                ];

                images[static_cast<std::size_t>(i)].file.read(
                    reinterpret_cast<char*>(buffer.data()),
                    static_cast<std::streamsize>(rowBytes)
                );

                if (images[static_cast<std::size_t>(i)].file.gcount()
                    != static_cast<std::streamsize>(rowBytes)) {
                    output.close();
                    std::remove(outputFile.c_str());

                    return makeResult(
                        env,
                        "ERROR|Incomplete RGB data in frame " +
                        std::to_string(i + 1)
                    );
                }

                rowPointers[static_cast<std::size_t>(i)] =
                    buffer.data();
            }

            const bool success = starforge::stackRgbFrames(
                rowPointers,
                width,
                stackMethod,
                outputRow.data()
            );

            if (!success) {
                output.close();
                std::remove(outputFile.c_str());

                return makeResult(env, "ERROR|Stacking row failed");
            }

            output.write(
                reinterpret_cast<const char*>(outputRow.data()),
                static_cast<std::streamsize>(rowBytes)
            );

            if (!output) {
                output.close();
                std::remove(outputFile.c_str());

                return makeResult(env, "ERROR|Failed writing output row");
            }
        }

        output.close();

        if (!output) {
            std::remove(outputFile.c_str());
            return makeResult(env, "ERROR|Failed closing output file");
        }

        return makeResult(
            env,
            "OK|" + std::to_string(width) +
            "|" + std::to_string(height) +
            "|" + outputFile
        );

    } catch (...) {
        std::remove(outputFile.c_str());
        return makeResult(env, "ERROR|Unexpected streaming stacking failure");
    }
}
