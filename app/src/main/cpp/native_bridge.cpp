
extern "C"
JNIEXPORT jstring JNICALL
Java_org_starforge_android_NativeBridge_demosaicRawToPpm16(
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

        // Configure 16-bit RAW demosaicing.
        processor.imgdata.params.output_bps = 16;
        processor.imgdata.params.output_color = 1;
        processor.imgdata.params.use_camera_wb = 1;
        processor.imgdata.params.use_auto_wb = 0;
        processor.imgdata.params.no_auto_bright = 1;
        processor.imgdata.params.user_qual = 3;

        result = processor.dcraw_process();
        if (result != LIBRAW_SUCCESS) {
            return makeResult(env, "ERROR|16-bit demosaicing failed: " +
                                   std::to_string(result));
        }

        int memoryError = LIBRAW_SUCCESS;
        libraw_processed_image_t* image =
            processor.dcraw_make_mem_image(&memoryError);

        if (image == nullptr) {
            return makeResult(env, "ERROR|Cannot create 16-bit image: " +
                                   std::to_string(memoryError));
        }

        if (image->type != LIBRAW_IMAGE_BITMAP ||
            image->bits != 16 ||
            image->colors < 3 ||
            image->width == 0 ||
            image->height == 0) {

            LibRaw::dcraw_clear_mem(image);
            return makeResult(env, "ERROR|Unexpected 16-bit image format");
        }

        std::ofstream file(output, std::ios::binary | std::ios::trunc);

        if (!file.is_open()) {
            LibRaw::dcraw_clear_mem(image);
            return makeResult(env, "ERROR|Cannot create 16-bit PPM file");
        }

        // PPM P6 with 16 bits per RGB channel.
        file << "P6\n"
             << image->width << " " << image->height
             << "\n65535\n";

        const unsigned int channels = image->colors;
        const std::uint16_t* source =
            reinterpret_cast<const std::uint16_t*>(image->data);

        for (unsigned int y = 0; y < image->height; ++y) {
            for (unsigned int x = 0; x < image->width; ++x) {
                const std::size_t offset =
                    (static_cast<std::size_t>(y) * image->width + x)
                    * channels;

                for (unsigned int c = 0; c < 3; ++c) {
                    const std::uint16_t value = source[offset + c];

                    // PPM 16-bit requires big-endian byte order.
                    const unsigned char bytes[2] = {
                        static_cast<unsigned char>((value >> 8) & 0xff),
                        static_cast<unsigned char>(value & 0xff)
                    };

                    file.write(
                        reinterpret_cast<const char*>(bytes), 2
                    );
                }
            }
        }

        file.close();

        const unsigned int width = image->width;
        const unsigned int height = image->height;

        LibRaw::dcraw_clear_mem(image);

        if (!file) {
            return makeResult(env, "ERROR|Failed writing 16-bit PPM");
        }

        return makeResult(
            env,
            "OK|" + std::to_string(width) +
            "|" + std::to_string(height) +
            "|" + output
        );

    } catch (...) {
        return makeResult(env, "ERROR|Unexpected 16-bit demosaicing failure");
    }
}
