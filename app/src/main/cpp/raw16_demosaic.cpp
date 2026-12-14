
#include <jni.h>
#include <libraw/libraw.h>
#include "streamutil16.h"
#include "hot_pixel_correction.h"

#include <cstdint>
#include <fstream>
#include <string>
#include <limits>
#include <vector>

extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_demosaicRawToPpm16(
        JNIEnv* env,
        jobject,
        jstring inputPath,
        jstring outputPath) {

    auto result = [&](const std::string& message) -> jstring {
        return env->NewStringUTF(message.c_str());
    };

    if (!inputPath || !outputPath) {
        return result("ERROR|Invalid file path");
    }

    const char* inputChars =
        env->GetStringUTFChars(inputPath, nullptr);
    if (!inputChars) return result("ERROR|Cannot read input path");

    std::string input(inputChars);
    env->ReleaseStringUTFChars(inputPath, inputChars);

    const char* outputChars =
        env->GetStringUTFChars(outputPath, nullptr);
    if (!outputChars) return result("ERROR|Cannot read output path");

    std::string output(outputChars);
    env->ReleaseStringUTFChars(outputPath, outputChars);

    try {
        LibRaw processor;

        int status = processor.open_file(input.c_str());
        if (status != LIBRAW_SUCCESS) {
            return result("ERROR|Open failed: " + std::to_string(status));
        }

        status = processor.unpack();
        if (status != LIBRAW_SUCCESS) {
            return result("ERROR|Unpack failed: " + std::to_string(status));
        }

        // Correct isolated hot photosites in the Bayer sensor domain before
        // demosaic and registration. Linear DNGs without raw_image are skipped.
        if (processor.imgdata.rawdata.raw_image != nullptr) {
            const std::size_t rawWidth = processor.imgdata.sizes.raw_width;
            const std::size_t rawHeight = processor.imgdata.sizes.raw_height;
            if (rawWidth >= 5 && rawHeight >= 5) {
                starforge::correctIsolatedBayerHotPixels(
                    processor.imgdata.rawdata.raw_image, rawWidth, rawHeight);
            }
        }

        processor.imgdata.params.output_bps = 16;
        processor.imgdata.params.output_color = 1;
        processor.imgdata.params.use_camera_wb = 1;
        processor.imgdata.params.use_auto_wb = 0;
        processor.imgdata.params.no_auto_bright = 1;
        processor.imgdata.params.user_qual = 3;
        // Preserve linear sensor values for calibration and stacking.
        processor.imgdata.params.gamm[0] = 1.0;
        processor.imgdata.params.gamm[1] = 1.0;
        processor.imgdata.params.bright = 1.0f;
        processor.imgdata.params.highlight = 0;
        processor.imgdata.params.adjust_maximum_thr = 0.0f;

        status = processor.dcraw_process();
        if (status != LIBRAW_SUCCESS) {
            return result("ERROR|Demosaic failed: " + std::to_string(status));
        }

        int memoryError = LIBRAW_SUCCESS;
        libraw_processed_image_t* image =
            processor.dcraw_make_mem_image(&memoryError);

        if (!image) {
            return result("ERROR|Image allocation failed: " +
                          std::to_string(memoryError));
        }

        if (image->type != LIBRAW_IMAGE_BITMAP ||
            image->bits != 16 ||
            image->colors < 3 ||
            image->width == 0 ||
            image->height == 0) {
            LibRaw::dcraw_clear_mem(image);
            return result("ERROR|Invalid 16-bit RGB image");
        }

        const uint64_t pixelCount =
            static_cast<uint64_t>(image->width) * image->height;

        const uint64_t requiredBytes =
            pixelCount * image->colors * sizeof(uint16_t);

        if (requiredBytes > image->data_size ||
            pixelCount > std::numeric_limits<uint32_t>::max()) {
            LibRaw::dcraw_clear_mem(image);
            return result("ERROR|Invalid image data size");
        }

        std::ofstream file(output, std::ios::binary | std::ios::trunc);
        if (!file) {
            LibRaw::dcraw_clear_mem(image);
            return result("ERROR|Cannot create output file");
        }

        file << "P6\n" << image->width << " "
             << image->height << "\n65535\n";

        const auto* source =
            reinterpret_cast<const uint16_t*>(image->data);

        // Buffer one RGB16 row and write it in one operation. This avoids
        // issuing three tiny writes for every pixel on large RAW frames.
        if (static_cast<uint64_t>(image->width) >
            std::numeric_limits<std::size_t>::max() / 6U) {
            LibRaw::dcraw_clear_mem(image);
            return result("ERROR|RAW row is too large");
        }
        std::vector<unsigned char> rowBytes(
            static_cast<std::size_t>(image->width) * 6U);
        for (uint64_t y = 0; y < image->height && file; ++y) {
            const uint64_t rowStart = y * image->width * image->colors;
            for (uint64_t x = 0; x < image->width; ++x) {
                const uint64_t offset = rowStart + x * image->colors;
                for (unsigned int channel = 0; channel < 3; ++channel) {
                    const uint16_t value = source[offset + channel];
                    const std::size_t at = static_cast<std::size_t>(x) * 6U + channel * 2U;
                    rowBytes[at] = static_cast<unsigned char>(value >> 8);
                    rowBytes[at + 1] = static_cast<unsigned char>(value & 0xff);
                }
            }
            file.write(reinterpret_cast<const char*>(rowBytes.data()),
                       static_cast<std::streamsize>(rowBytes.size()));
        }

        file.close();
        starforge::dropFileCache(output, true);
        starforge::dropFileCache(input);

        const unsigned int width = image->width;
        const unsigned int height = image->height;

        LibRaw::dcraw_clear_mem(image);
        processor.recycle();
        starforge::releaseFreedMemory();

        if (!file) {
            return result("ERROR|Failed writing PPM16");
        }

        return result(
            "OK|" + std::to_string(width) + "|" +
            std::to_string(height) + "|" + output
        );

    } catch (...) {
        return result("ERROR|Unexpected RAW16 error");
    }
}
