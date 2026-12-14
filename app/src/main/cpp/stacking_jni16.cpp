
#include <jni.h>
#include "calibration_math16.h"

#include "stacking_engine16.h"
#include "streamutil16.h"
#include "warp_rgb16.h"

#include <algorithm>
#include <array>
#include <cstdint>
#include <cstdio>
#include <fstream>
#include <cstring>
#include <fcntl.h>
#include <sys/mman.h>
#include <unistd.h>
#include <utility>
#include <limits>
#include <map>
#include <mutex>
#include <new>
#include <sys/stat.h>
#include <cmath>
#include <string>
#include <vector>

struct Ppm16Stream {
    std::ifstream file;
    unsigned int width = 0;
    unsigned int height = 0;
    std::streampos dataOffset = 0;
};

struct MappedPpm16 {
    void* address = MAP_FAILED;
    std::size_t length = 0;

    MappedPpm16() = default;
    MappedPpm16(const MappedPpm16&) = delete;
    MappedPpm16& operator=(const MappedPpm16&) = delete;
    MappedPpm16(MappedPpm16&& other) noexcept
        : address(other.address), length(other.length) {
        other.address = MAP_FAILED;
        other.length = 0;
    }
    MappedPpm16& operator=(MappedPpm16&& other) noexcept {
        if (this != &other) {
            close();
            address = other.address;
            length = other.length;
            other.address = MAP_FAILED;
            other.length = 0;
        }
        return *this;
    }
    ~MappedPpm16() { close(); }

    void close() noexcept {
        if (address != MAP_FAILED) munmap(address, length);
        address = MAP_FAILED;
        length = 0;
    }

    bool openReadOnly(const std::string& path, std::size_t minimumBytes) {
        const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
        if (fd < 0) return false;
        struct stat st {};
        const bool valid = fstat(fd, &st) == 0 && st.st_size > 0 &&
            static_cast<std::uint64_t>(st.st_size) >= minimumBytes;
        if (valid) {
            length = static_cast<std::size_t>(st.st_size);
            address = mmap(nullptr, length, PROT_READ, MAP_PRIVATE, fd, 0);
        }
        ::close(fd);
        if (!valid || address == MAP_FAILED) {
            address = MAP_FAILED;
            length = 0;
            return false;
        }
        return true;
    }

    const unsigned char* bytes() const noexcept {
        return static_cast<const unsigned char*>(address);
    }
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
        image.dataOffset = image.file.tellg();
        return image.dataOffset >= 0;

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

    if (method < 0 || method > 4) {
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
        std::vector<std::string> inputFiles;
        inputFiles.reserve(static_cast<std::size_t>(frameCount));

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
            inputFiles.push_back(path);

            env->ReleaseStringUTFChars(pathObject, pathChars);
            env->DeleteLocalRef(pathObject);

            // Open only one frame at a time while validating headers.
            // Keeping every input descriptor open causes EMFILE on Android
            // when users stack hundreds or thousands of images.
            auto& metadata = images[static_cast<std::size_t>(i)];
            if (!openPpm16(path, metadata)) {
                return makeResult16(
                    env,
                    "ERROR|Cannot open PPM16 frame " +
                    std::to_string(i + 1)
                );
            }

            if (i > 0 &&
                (metadata.width != images[0].width ||
                 metadata.height != images[0].height)) {
                metadata.file.close();
                return makeResult16(
                    env,
                    "ERROR|PPM16 frame dimensions do not match"
                );
            }
            metadata.file.close();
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

        // Bound the complete scratch footprint for robust methods. Each input
        // row currently occupies both an encoded byte buffer and a uint16 buffer.
        // Account for BOTH allocations (4 bytes per source byte) so frame count
        // cannot silently multiply RAM beyond the 64 MiB working-set budget.
        constexpr std::size_t scratchBudgetBytes = 64U * 1024U * 1024U;
        constexpr std::size_t maxBandRows = 256;
        const std::size_t frameTotal = static_cast<std::size_t>(frameCount);
        if (rowBytes > std::numeric_limits<std::size_t>::max() / 8U) {
            return makeResult16(env, "ERROR|Image band memory estimate overflow");
        }
        const std::size_t averageRows = std::max<std::size_t>(1U,
            std::min(maxBandRows, scratchBudgetBytes / (rowBytes * 6U)));
        if (frameTotal > std::numeric_limits<std::size_t>::max() / 12U) {
            return makeResult16(env, "ERROR|Frame count memory estimate overflow");
        }
        // Only decoded uint16 samples are retained per frame (6 bytes/pixel).
        // Encoded PPM bytes are streamed through one shared scratch buffer.
        // Per tile pixel, each frame retains 6 bytes of decoded RGB16.
        // Three shared buffers (encoded input, uint16 output, encoded output)
        // add another 18 bytes/pixel. Include them in the budget; omitting these
        // buffers made the actual peak exceed the advertised 64 MiB on large stacks.
        const std::size_t robustBytesPerPixel = (frameTotal + 3U) * 6U;
        const std::size_t robustTilePixels = std::max<std::size_t>(
            1U, (scratchBudgetBytes * 3U / 4U) / robustBytesPerPixel);
        const std::size_t bandRows = averageRows;
        const std::size_t bandBytes = rowBytes * bandRows;
        const std::size_t bandSamples = samplesPerRow * bandRows;

        // Average integration is associative. Stream each source frame through
        // one reusable band buffer and 64-bit accumulators instead of retaining
        // two full band buffers per input. This keeps RAM nearly independent of
        // frame count and avoids holding hundreds of file descriptors open.
        if (method == 0) {
            for (auto& image : images) image.file.close();
            std::vector<unsigned char> frameBytes(bandBytes);
            std::vector<std::uint64_t> sums(bandSamples);
            std::vector<unsigned char> outputBytes(bandBytes);
            std::ofstream output(outputFile, std::ios::binary | std::ios::trunc);
            if (!output.is_open()) return makeResult16(env, "ERROR|Cannot create output file");
            output << "P6\n" << width << " " << height << "\n65535\n";
            // Calibration sets are normally small. Keep their input streams open
            // across bands to avoid reopening and seeking every DARK/FLAT/BIAS file
            // for each band. For very large LIGHT stacks retain the descriptor-safe
            // reopen path so Android's file-descriptor limit is never approached.
            constexpr std::size_t persistentStreamLimit = 48;
            std::vector<std::ifstream> persistentInputs;
            if (frameTotal <= persistentStreamLimit) {
                persistentInputs.reserve(frameTotal);
                for (std::size_t frame = 0; frame < frameTotal; ++frame) {
                    persistentInputs.emplace_back(inputFiles[frame], std::ios::binary);
                    if (!persistentInputs.back().is_open()) {
                        output.close(); std::remove(outputFile.c_str());
                        return makeResult16(env, "ERROR|Cannot open frame " + std::to_string(frame + 1));
                    }
                    persistentInputs.back().seekg(images[frame].dataOffset);
                    if (!persistentInputs.back()) {
                        output.close(); std::remove(outputFile.c_str());
                        return makeResult16(env, "ERROR|Cannot seek frame " + std::to_string(frame + 1));
                    }
                }
            }
            for (std::size_t y = 0; y < height; y += bandRows) {
                const std::size_t rowsThisBand = std::min(bandRows, height - y);
                const std::size_t bytesThisBand = rowBytes * rowsThisBand;
                const std::size_t samplesThisBand = samplesPerRow * rowsThisBand;
                std::fill(sums.begin(), sums.begin() + samplesThisBand, 0ULL);
                for (std::size_t frame = 0; frame < frameTotal; ++frame) {
                    std::ifstream reopened;
                    std::istream* input = nullptr;
                    if (!persistentInputs.empty()) {
                        input = &persistentInputs[frame];
                    } else {
                        reopened.open(inputFiles[frame], std::ios::binary);
                        if (!reopened.is_open()) {
                            output.close(); std::remove(outputFile.c_str());
                            return makeResult16(env, "ERROR|Cannot reopen frame " + std::to_string(frame + 1));
                        }
                        reopened.seekg(images[frame].dataOffset + static_cast<std::streamoff>(y * rowBytes));
                        input = &reopened;
                    }
                    if (!input->read(reinterpret_cast<char*>(frameBytes.data()),
                                     static_cast<std::streamsize>(bytesThisBand))) {
                        output.close(); std::remove(outputFile.c_str());
                        return makeResult16(env, "ERROR|Incomplete data in frame " + std::to_string(frame + 1));
                    }
                    for (std::size_t sample = 0; sample < samplesThisBand; ++sample) {
                        const std::size_t offset = sample * 2;
                        const std::uint16_t value = static_cast<std::uint16_t>(
                            (static_cast<unsigned int>(frameBytes[offset]) << 8) |
                            static_cast<unsigned int>(frameBytes[offset + 1]));
                        sums[sample] += value;
                    }
                }
                for (std::size_t sample = 0; sample < samplesThisBand; ++sample) {
                    const std::uint16_t value = static_cast<std::uint16_t>(
                        (sums[sample] + frameTotal / 2U) / frameTotal);
                    outputBytes[sample * 2] = static_cast<unsigned char>(value >> 8);
                    outputBytes[sample * 2 + 1] = static_cast<unsigned char>(value & 0xFF);
                }
                output.write(reinterpret_cast<const char*>(outputBytes.data()),
                             static_cast<std::streamsize>(bytesThisBand));
                if (!output) {
                    output.close(); std::remove(outputFile.c_str());
                    return makeResult16(env, "ERROR|Failed writing streamed average band");
                }
                // This band has consumed the corresponding range from every input.
                starforge::dropFileCaches(inputFiles);
            }
            output.close();
            starforge::dropFileCache(outputFile, true);
            starforge::releaseFreedMemory();
            if (!output) {
                std::remove(outputFile.c_str());
                return makeResult16(env, "ERROR|Failed closing streamed average output");
            }
            return makeResult16(env, "OK|" + std::to_string(width) + "|" +
                                std::to_string(height) + "|" + outputFile);
        }

        // Bounded 2D tiles keep robust-mode scratch memory under 64 MiB,
        // including cases where a single full-width row is too large.
        for (auto& image : images) image.file.close();
        std::vector<std::vector<std::uint16_t>> bandBuffers(frameTotal);
        std::vector<const std::uint16_t*> bandPointers(frameTotal);
        const std::size_t tileWidth = std::min(width, robustTilePixels);
        const std::size_t tileHeight = std::max<std::size_t>(
            1U, std::min(height, robustTilePixels / tileWidth));
        const std::size_t tileCapacity = tileWidth * tileHeight;
        const std::size_t tileSamplesCapacity = tileCapacity * 3U;
        const std::size_t tileBytesCapacity = tileSamplesCapacity * 2U;
        // Map each LIGHT file once for robust integration. This avoids reopening
        // every frame for every tiny row tile (which becomes millions of opens at
        // 2,000 full-resolution frames). mmap keeps file descriptors closed and
        // pages demand-loaded; if the device cannot map the complete set, fall back
        // to the bounded streaming reader below.
        std::vector<MappedPpm16> mappedFrames;
        mappedFrames.reserve(frameTotal);
        bool useMappedFrames = true;
        for (std::size_t i = 0; i < frameTotal; ++i) {
            const std::size_t frameDataOffset = static_cast<std::size_t>(
                static_cast<std::streamoff>(images[i].dataOffset));
            if (height > 0 && rowBytes >
                    (std::numeric_limits<std::size_t>::max() - frameDataOffset) / height) {
                return makeResult16(env, "ERROR|Image file size estimate overflow");
            }
            const std::size_t minimumFileBytes = frameDataOffset + rowBytes * height;
            MappedPpm16 mapped;
            if (!mapped.openReadOnly(inputFiles[i], minimumFileBytes)) {
                useMappedFrames = false;
                break;
            }
            mappedFrames.push_back(std::move(mapped));
        }
        if (!useMappedFrames) mappedFrames.clear();

        // One encoded input buffer is reused for every frame, rather than
        // allocating an additional full tile for each input frame.
        std::vector<unsigned char> frameBytes(tileBytesCapacity);
        for (std::size_t i=0;i<frameTotal;++i) {
            bandBuffers[i].resize(tileSamplesCapacity);
        }
        std::vector<std::uint16_t> outputBand(tileSamplesCapacity);
        std::vector<unsigned char> outputBytes(tileBytesCapacity);
        std::ofstream output(outputFile,std::ios::binary|std::ios::trunc);
        if(!output.is_open()) return makeResult16(env,"ERROR|Cannot create output file");
        output<<"P6\n"<<width<<" "<<height<<"\n65535\n";
        if(!output){output.close();std::remove(outputFile.c_str());return makeResult16(env,"ERROR|Cannot write output header");}
        const std::streampos pixelOffset=output.tellp();
        if(pixelOffset<0){output.close();std::remove(outputFile.c_str());return makeResult16(env,"ERROR|Cannot determine output offset");}

        for(std::size_t y=0;y<height;y+=tileHeight) {
            const std::size_t rows=std::min(tileHeight,height-y);
            for(std::size_t x=0;x<width;x+=tileWidth) {
                const std::size_t cols=std::min(tileWidth,width-x);
                const std::size_t pixels=cols*rows, samplesCount=pixels*3U;
                const std::size_t tileBytes=samplesCount*2U;
                for(std::size_t frame=0;frame<frameTotal;++frame) {
                    auto& bytes=frameBytes; auto& samples=bandBuffers[frame];
                    bool ok=true;
                    const std::size_t rowTileBytes=cols*6U;
                    if (useMappedFrames) {
                        const unsigned char* source = mappedFrames[frame].bytes();
                        if (x == 0 && cols == width) {
                            const std::size_t offset=static_cast<std::size_t>(
                                static_cast<std::streamoff>(images[frame].dataOffset))+y*rowBytes;
                            std::memcpy(bytes.data(),source+offset,tileBytes);
                        } else {
                            for(std::size_t row=0;row<rows;++row) {
                                const std::size_t offset=static_cast<std::size_t>(
                                    static_cast<std::streamoff>(images[frame].dataOffset))+
                                    (y+row)*rowBytes+x*6U;
                                std::memcpy(bytes.data()+row*rowTileBytes,source+offset,rowTileBytes);
                            }
                        }
                    } else {
                        std::ifstream input(inputFiles[frame],std::ios::binary);
                        if(!input.is_open()){output.close();std::remove(outputFile.c_str());return makeResult16(env,"ERROR|Cannot reopen frame "+std::to_string(frame+1));}
                        if (x == 0 && cols == width) {
                            const std::size_t offset=y*rowBytes;
                            input.seekg(images[frame].dataOffset+static_cast<std::streamoff>(offset));
                            ok=input.read(reinterpret_cast<char*>(bytes.data()),
                                          static_cast<std::streamsize>(tileBytes)).good();
                        } else {
                            for(std::size_t row=0;row<rows;++row) {
                                const std::size_t offset=(y+row)*rowBytes+x*6U;
                                input.seekg(images[frame].dataOffset+static_cast<std::streamoff>(offset));
                                if(!input.read(reinterpret_cast<char*>(bytes.data()+row*rowTileBytes),
                                               static_cast<std::streamsize>(rowTileBytes))){ok=false;break;}
                            }
                        }
                    }
                    if(!ok){output.close();std::remove(outputFile.c_str());return makeResult16(env,"ERROR|Incomplete PPM16 data in frame "+std::to_string(frame+1));}
                    for(std::size_t k=0;k<samplesCount;++k){const std::size_t q=k*2U;samples[k]=static_cast<std::uint16_t>((static_cast<unsigned>(bytes[q])<<8)|bytes[q+1]);}
                    bandPointers[frame]=samples.data();
                }
                if(!starforge::stackRgbFrames16(bandPointers,pixels,method,outputBand.data())){output.close();std::remove(outputFile.c_str());return makeResult16(env,"ERROR|16-bit tiled stacking failed");}
                for(std::size_t k=0;k<samplesCount;++k){const auto v=outputBand[k];outputBytes[k*2U]=static_cast<unsigned char>(v>>8);outputBytes[k*2U+1U]=static_cast<unsigned char>(v&255U);}
                const std::size_t rowTileBytes=cols*6U;
                for(std::size_t row=0;row<rows;++row) {
                    const std::size_t offset=(y+row)*rowBytes+x*6U;
                    output.seekp(pixelOffset+static_cast<std::streamoff>(offset));
                    output.write(reinterpret_cast<const char*>(outputBytes.data()+row*rowTileBytes),static_cast<std::streamsize>(rowTileBytes));
                    if(!output){output.close();std::remove(outputFile.c_str());return makeResult16(env,"ERROR|Failed writing PPM16 tile");}
                }
            }
            // All horizontal tiles for this row band have now consumed the input.
            starforge::dropFileCaches(inputFiles);
        }
        output.close();
        starforge::dropFileCache(outputFile, true);
        starforge::releaseFreedMemory();
        if(!output){std::remove(outputFile.c_str());return makeResult16(env,"ERROR|Failed closing PPM16 output");}
        return makeResult16(env,"OK|"+std::to_string(width)+"|"+std::to_string(height)+"|"+outputFile);

    } catch (const std::bad_alloc&) {
        std::remove(outputFile.c_str());
        return makeResult16(env, "ERROR|Memori native tidak cukup untuk tile stacking ini");
    } catch (const std::exception& error) {
        std::remove(outputFile.c_str());
        return makeResult16(env, std::string("ERROR|Native stacking: ") + error.what());
    } catch (...) {
        std::remove(outputFile.c_str());
        return makeResult16(env, "ERROR|Unexpected 16-bit stacking error");
    }
}


/* RGB P6 calibration: calibrated = max(0, light-dark) / normalized(max(1, flat-bias)). */
extern "C" JNIEXPORT jboolean JNICALL
Java_org_starforge_android_DssNativeBridge_calibrateRgbPpm16(
    JNIEnv* env, jobject, jstring lightPath, jstring darkPath,
    jstring flatPath, jstring biasPath, jstring outputPath
) {
    auto toString = [&](jstring value) -> std::string {
        if (!value) return {};
        const char* p = env->GetStringUTFChars(value, nullptr);
        if (!p) return {};
        std::string s(p); env->ReleaseStringUTFChars(value, p); return s;
    };
    const std::string lightName=toString(lightPath), outName=toString(outputPath);
    const std::string darkName=toString(darkPath), flatName=toString(flatPath), biasName=toString(biasPath);
    if(lightName.empty()||outName.empty()) return JNI_FALSE;
    try {
        Ppm16Stream light,dark,flat,bias;
        if(!openPpm16(lightName,light)) return JNI_FALSE;
        const bool hd=!darkName.empty(), hf=!flatName.empty(), hb=!biasName.empty();
        if(hd&&!openPpm16(darkName,dark)) return JNI_FALSE;
        if(hf&&!openPpm16(flatName,flat)) return JNI_FALSE;
        if(hb&&!openPpm16(biasName,bias)) return JNI_FALSE;
        auto same=[&](const Ppm16Stream& x){return x.width==light.width&&x.height==light.height;};
        if((hd&&!same(dark))||(hf&&!same(flat))||(hb&&!same(bias))) return JNI_FALSE;
        const std::size_t samples=(std::size_t)light.width*3, bytes=samples*2;
        std::vector<unsigned char> l(bytes),d(bytes),f(bytes),b(bytes),o(bytes);
        // Keep the three 65,536-bin histograms on the heap. This is about 1.5 MiB;
        // placing it on the native thread stack can overflow Android worker stacks.
        std::vector<std::array<std::uint64_t,65536>> flatHistograms(3);
        std::uint64_t flatCount=0;
        struct FlatNormCache {
            std::string flat, bias; long long fs=-1, fm=0, bs=-1, bm=0;
            std::array<double,3> norm{1.0,1.0,1.0}; bool valid=false;
        };
        static std::mutex flatCacheMutex;
        static FlatNormCache flatCache;
        std::array<double,3> norm{1.0,1.0,1.0};
        bool normFromCache=false;
        long long flatSize=-1, flatTime=0, biasSize=-1, biasTime=0;
        if(hf){
            struct stat fi{}, bi{};
            if(::stat(flatName.c_str(),&fi)==0 && (!hb || ::stat(biasName.c_str(),&bi)==0)){
                flatSize=(long long)fi.st_size;
                flatTime=(long long)fi.st_mtim.tv_sec * 1000000000LL + fi.st_mtim.tv_nsec;
                if(hb){ biasSize=(long long)bi.st_size;
                    biasTime=(long long)bi.st_mtim.tv_sec * 1000000000LL + bi.st_mtim.tv_nsec;
                } else { biasSize=0; biasTime=0; }
                std::lock_guard<std::mutex> lock(flatCacheMutex);
                if(flatCache.valid && flatCache.flat==flatName && flatCache.bias==biasName &&
                   flatCache.fs==flatSize && flatCache.fm==flatTime &&
                   flatCache.bs==biasSize && flatCache.bm==biasTime){
                    norm=flatCache.norm; normFromCache=true;
                }
            }
        }
        if(hf && !normFromCache){
            for(std::size_t y=0;y<light.height;y++){
                if(!flat.file.read((char*)f.data(),(std::streamsize)bytes)||
                   (hb && !bias.file.read((char*)b.data(),(std::streamsize)bytes))) return JNI_FALSE;
                for(std::size_t i=0;i<samples;i++){
                    const std::size_t k=i*2;
                    const unsigned fv=((unsigned)f[k]<<8)|f[k+1];
                    const unsigned bv=hb?(((unsigned)b[k]<<8)|b[k+1]):0u;
                    const unsigned corrected=fv>bv?fv-bv:0u;
                    ++flatHistograms[i%3][corrected];
                }
                flatCount += samples/3;
            }
            if(flatCount==0) return JNI_FALSE;
            flat.file.close(); if(hb) bias.file.close();
            if(!openPpm16(flatName,flat)||(hb&&!openPpm16(biasName,bias))) return JNI_FALSE;
        }
        if(hf && !normFromCache) {
            for(std::size_t channel=0;channel<3;channel++) {
                if(!starforge::medianFromHistogram16(flatHistograms[channel],flatCount,norm[channel]) ||
                   !std::isfinite(norm[channel]) || norm[channel]<=0.0) return JNI_FALSE;
            }
            if(flatSize>=0){
                std::lock_guard<std::mutex> lock(flatCacheMutex);
                flatCache={flatName,biasName,flatSize,flatTime,biasSize,biasTime,norm,true};
            }
        }
        std::ofstream out(outName,std::ios::binary|std::ios::trunc);
        if(!out) return JNI_FALSE;
        out<<"P6\n"<<light.width<<" "<<light.height<<"\n65535\n";
        for(std::size_t y=0;y<light.height;y++){
            if(!light.file.read((char*)l.data(),(std::streamsize)bytes)||
               (hd&&!dark.file.read((char*)d.data(),(std::streamsize)bytes))||
               (hf&&!flat.file.read((char*)f.data(),(std::streamsize)bytes))||
               (hb&&!bias.file.read((char*)b.data(),(std::streamsize)bytes))){
                out.close(); std::remove(outName.c_str()); return JNI_FALSE;
            }
            for(std::size_t i=0;i<samples;i++){
                std::size_t k=i*2;
                const double lightValue = (double)(((unsigned)l[k]<<8)|l[k+1]);
                const double subtractFrame = hd
                    ? (double)(((unsigned)d[k]<<8)|d[k+1])
                    : (hb ? (double)(((unsigned)b[k]<<8)|b[k+1]) : 0.0);
                // DARK normally includes bias; subtract BIAS separately only without DARK.
                double value=std::max(0.0, lightValue - subtractFrame);
                if(hf){
                    const double fv=(double)(((unsigned)f[k]<<8)|f[k+1]);
                    const double bv=hb?(double)(((unsigned)b[k]<<8)|b[k+1]):0.0;
                    const double flatSignal=std::max(0.0,fv-bv);
                    // Per-channel normalization prevents a global RGB flat median
                    // from introducing a color cast. Very dark/invalid flat pixels
                    // (for example outside a circular lens field) must not be divided:
                    // doing so amplifies sensor noise by up to 100x and creates the
                    // red/green speckling seen around the calibrated image.
                    const double channelNorm=norm[i%3];
                    const double minimumUsableFlat=channelNorm*0.10;
                    if (channelNorm > 0.0 && flatSignal >= minimumUsableFlat) {
                        // Cap correction gain at 4x in heavily vignetted but usable
                        // regions. Below 10% of the channel median the flat contains
                        // too little signal for a stable division; mask those pixels
                        // to black instead of leaking uncorrected colored sensor noise
                        // from outside the optical field into the calibrated LIGHT.
                        const double denominator=std::max(channelNorm*0.25,flatSignal);
                        value*=channelNorm/denominator;
                    } else if (hf) {
                        value=0.0;
                    }
                }
                unsigned short v=(unsigned short)std::clamp(std::round(value),0.0,65535.0);
                o[k]=(unsigned char)(v>>8); o[k+1]=(unsigned char)(v&255);
            }
            out.write((char*)o.data(),(std::streamsize)bytes);
            if(!out){out.close();std::remove(outName.c_str());return JNI_FALSE;}
        }
        out.close(); if(!out){std::remove(outName.c_str());return JNI_FALSE;}
        return JNI_TRUE;
    } catch(...) { std::remove(outName.c_str()); return JNI_FALSE; }
}


extern "C" JNIEXPORT jboolean JNICALL
Java_org_starforge_android_DssNativeBridge_createLuminancePgm16(
    JNIEnv* env, jobject, jstring inputPath, jstring outputPath, jint scale
) {
    auto str = [&](jstring value) -> std::string {
        if (!value) return {};
        const char* p = env->GetStringUTFChars(value, nullptr);
        if (!p) return {};
        std::string s(p); env->ReleaseStringUTFChars(value, p); return s;
    };
    const std::string inName = str(inputPath), outName = str(outputPath);
    const int step = std::clamp((int)scale, 1, 8);
    if (inName.empty() || outName.empty()) return JNI_FALSE;
    try {
        Ppm16Stream in;
        if (!openPpm16(inName, in)) return JNI_FALSE;
        const unsigned int ow = (in.width + step - 1) / step;
        const unsigned int oh = (in.height + step - 1) / step;
        const std::size_t bytes = (std::size_t)in.width * 6;
        std::vector<unsigned char> row(bytes);
        std::ofstream out(outName, std::ios::binary | std::ios::trunc);
        if (!out) return JNI_FALSE;
        out << "P5\n" << ow << " " << oh << "\n65535\n";
        std::vector<unsigned char> gray((std::size_t)ow * 2);
        // Average each bin instead of decimating; this reduces aliasing in star centroids.
        std::vector<double> sums((std::size_t)ow, 0.0);
        std::vector<unsigned int> counts((std::size_t)ow, 0U);
        for (unsigned int y = 0; y < in.height; ++y) {
            if (!in.file.read((char*)row.data(), (std::streamsize)bytes)) {
                out.close(); std::remove(outName.c_str()); return JNI_FALSE;
            }
            for (unsigned int x = 0; x < in.width; ++x) {
                const std::size_t p = (std::size_t)x * 6;
                const unsigned r = ((unsigned)row[p] << 8) | row[p + 1];
                const unsigned g = ((unsigned)row[p + 2] << 8) | row[p + 3];
                const unsigned b = ((unsigned)row[p + 4] << 8) | row[p + 5];
                const std::size_t ox = x / (unsigned int)step;
                sums[ox] += 0.2126 * r + 0.7152 * g + 0.0722 * b;
                ++counts[ox];
            }
            const bool blockEnd = ((y + 1) % (unsigned int)step == 0) || (y + 1 == in.height);
            if (!blockEnd) continue;
            for (unsigned int ox = 0; ox < ow; ++ox) {
                const double mean = counts[ox] ? sums[ox] / counts[ox] : 0.0;
                const unsigned short lum = (unsigned short)std::clamp((int)std::lround(mean), 0, 65535);
                gray[(std::size_t)ox * 2] = (unsigned char)(lum >> 8);
                gray[(std::size_t)ox * 2 + 1] = (unsigned char)(lum & 255);
                sums[ox] = 0.0; counts[ox] = 0U;
            }
            out.write((char*)gray.data(), (std::streamsize)gray.size());
            if (!out) { out.close(); std::remove(outName.c_str()); return JNI_FALSE; }
        }
        out.close();
        if (!out) { std::remove(outName.c_str()); return JNI_FALSE; }
        return JNI_TRUE;
    } catch (...) { std::remove(outName.c_str()); return JNI_FALSE; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_starforge_android_DssNativeBridge_warpRgbPpm16(
    JNIEnv* env, jobject, jstring inputPath, jstring outputPath,
    jdoubleArray transform, jint cropX, jint cropY, jint outputWidth, jint outputHeight
) {
    auto str = [&](jstring value) -> std::string {
        if (!value) return {};
        const char* p = env->GetStringUTFChars(value, nullptr);
        if (!p) return {};
        std::string s(p); env->ReleaseStringUTFChars(value, p); return s;
    };
    const std::string inName = str(inputPath), outName = str(outputPath);
    if (inName.empty() || outName.empty() || transform == nullptr) return JNI_FALSE;
    if (env->GetArrayLength(transform) < 6) return JNI_FALSE;
    jdouble t[6]; env->GetDoubleArrayRegion(transform, 0, 6, t);
    try {
        return starforge::warpRgbPpm16File(inName, outName, t, cropX, cropY, outputWidth, outputHeight)
            ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        std::remove(outName.c_str());
        return JNI_FALSE;
    }
}
