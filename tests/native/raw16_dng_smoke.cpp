#include <libraw/libraw.h>
#include <cstdint>
#include <iostream>
#include <limits>

int main(int argc, char** argv) {
    if (argc != 2) {
        std::cerr << "usage: raw16_dng_smoke <file.dng>\n";
        return 2;
    }

    LibRaw processor;
    int status = processor.open_file(argv[1]);
    if (status != LIBRAW_SUCCESS) {
        std::cerr << "open_file failed: " << status << "\n";
        return 1;
    }
    status = processor.unpack();
    if (status != LIBRAW_SUCCESS) {
        std::cerr << "unpack failed: " << status << "\n";
        return 1;
    }

    // Match STARFORGE's production RAW16 decode settings.
    processor.imgdata.params.output_bps = 16;
    processor.imgdata.params.output_color = 1;
    processor.imgdata.params.use_camera_wb = 1;
    processor.imgdata.params.use_auto_wb = 0;
    processor.imgdata.params.no_auto_bright = 1;
    processor.imgdata.params.user_qual = 3;
    processor.imgdata.params.gamm[0] = 1.0;
    processor.imgdata.params.gamm[1] = 1.0;
    processor.imgdata.params.bright = 1.0f;
    processor.imgdata.params.highlight = 0;
    processor.imgdata.params.adjust_maximum_thr = 0.0f;

    status = processor.dcraw_process();
    if (status != LIBRAW_SUCCESS) {
        std::cerr << "dcraw_process failed: " << status << "\n";
        return 1;
    }

    int memory_error = LIBRAW_SUCCESS;
    libraw_processed_image_t* image = processor.dcraw_make_mem_image(&memory_error);
    if (!image) {
        std::cerr << "dcraw_make_mem_image failed: " << memory_error << "\n";
        return 1;
    }

    const uint64_t pixels = static_cast<uint64_t>(image->width) * image->height;
    const uint64_t bytes = pixels * image->colors * sizeof(uint16_t);
    const bool valid = image->type == LIBRAW_IMAGE_BITMAP &&
        image->bits == 16 && image->colors >= 3 &&
        image->width > 0 && image->height > 0 &&
        pixels <= std::numeric_limits<uint32_t>::max() &&
        bytes <= image->data_size;

    if (valid) {
        std::cout << "DNG_DECODE_OK " << image->width << "x" << image->height
                  << " RGB16 colors=" << image->colors
                  << " bytes=" << image->data_size << "\n";
    } else {
        std::cerr << "DNG decode returned an invalid RGB16 bitmap\n";
    }

    LibRaw::dcraw_clear_mem(image);
    processor.recycle();
    return valid ? 0 : 1;
}
