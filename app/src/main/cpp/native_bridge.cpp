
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
        if (inputChars) env->ReleaseStringUTFChars(inputPath, inputChars);
        if (outputChars) env->ReleaseStringUTFChars(outputPath, outputChars);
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
            return makeResult(env, "ERROR|LibRaw open failed: " +
                                   std::to_string(result));
        }

        result = processor.unpack();

        if (result != LIBRAW_SUCCESS) {
            return makeResult(env, "ERROR|LibRaw unpack failed: " +
                                   std::to_string(result));
        }

        const unsigned int width =
            processor.imgdata.sizes.raw_width;
        const unsigned int height =
            processor.imgdata.sizes.raw_height;

        const auto* pixels =
            processor.imgdata.rawdata.raw_image;

        if (!pixels || width == 0 || height == 0) {
            return makeResult(env, "ERROR|RAW mosaic unavailable");
        }

        std::ofstream file(output, std::ios::binary | std::ios::trunc);

        if (!file.is_open()) {
            return makeResult(env, "ERROR|Cannot create PGM file");
        }

        file << "P5\n" << width << " " << height << "\n65535\n";

        for (unsigned int y = 0; y < height; ++y) {
            for (unsigned int x = 0; x < width; ++x) {
                const std::uint16_t value =
                    pixels[static_cast<std::size_t>(y) * width + x];

                const unsigned char bytes[2] = {
                    static_cast<unsigned char>((value >> 8) & 0xff),
                    static_cast<unsigned char>(value & 0xff)
                };

                file.write(reinterpret_cast<const char*>(bytes), 2);
            }
        }

        file.close();

        if (!file) {
            return makeResult(env, "ERROR|Failed writing PGM data");
        }

        return makeResult(
            env,
            "OK|" + std::to_string(width) +
            "|" + std::to_string(height) +
            "|" + std::to_string(processor.imgdata.idata.filters) +
            "|" + output
        );

    } catch (...) {
        return makeResult(env, "ERROR|Unexpected RAW decoding failure");
    }
}

extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_demosaicRawToPpm(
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
        if (inputChars) env->ReleaseStringUTFChars(inputPath, inputChars);
        if (outputChars) env->ReleaseStringUTFChars(outputPath, outputChars);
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
            return makeResult(env, "ERROR|LibRaw open failed: " +
                                   std::to_string(result));
        }

        result = processor.unpack();

        if (result != LIBRAW_SUCCESS) {
            return makeResult(env, "ERROR|LibRaw unpack failed: " +
                                   std::to_string(result));
        }

        // Configure RAW-to-RGB demosaicing.
        processor.imgdata.params.output_bps = 8;
        processor.imgdata.params.output_color = 1;
        processor.imgdata.params.use_camera_wb = 1;
        processor.imgdata.params.use_auto_wb = 0;
        processor.imgdata.params.no_auto_bright = 1;
        processor.imgdata.params.user_qual = 3;

        result = processor.dcraw_process();

        if (result != LIBRAW_SUCCESS) {
            return makeResult(env, "ERROR|Demosaicing failed: " +
                                   std::to_string(result));
        }

        int memoryError = LIBRAW_SUCCESS;

        libraw_processed_image_t* image =
            processor.dcraw_make_mem_image(&memoryError);

        if (image == nullptr) {
            return makeResult(env, "ERROR|Cannot create RGB image: " +
                                   std::to_string(memoryError));
        }

        if (image->type != LIBRAW_IMAGE_BITMAP ||
            image->bits != 8 ||
            image->colors < 3 ||
            image->width == 0 ||
            image->height == 0) {

            LibRaw::dcraw_clear_mem(image);
            return makeResult(env, "ERROR|Unexpected RGB image format");
        }

        std::ofstream file(output, std::ios::binary | std::ios::trunc);

        if (!file.is_open()) {
            LibRaw::dcraw_clear_mem(image);
            return makeResult(env, "ERROR|Cannot create PPM file");
        }

        // PPM P6: RGB image, 8 bits per channel.
        file << "P6\n"
             << image->width << " " << image->height
             << "\n255\n";

        const unsigned int channels = image->colors;
        const unsigned char* source = image->data;

        for (unsigned int y = 0; y < image->height; ++y) {
            for (unsigned int x = 0; x < image->width; ++x) {
                const std::size_t offset =
                    (static_cast<std::size_t>(y) * image->width + x)
                    * channels;

                file.write(
                    reinterpret_cast<const char*>(source + offset),
                    3
                );
            }
        }

        file.close();

        const unsigned int width = image->width;
        const unsigned int height = image->height;

        LibRaw::dcraw_clear_mem(image);

        if (!file) {
            return makeResult(env, "ERROR|Failed writing RGB image");
        }

        return makeResult(
            env,
            "OK|" + std::to_string(width) +
            "|" + std::to_string(height) +
            "|" + output
        );

    } catch (...) {
        return makeResult(env, "ERROR|Unexpected demosaicing failure");
    }
}
