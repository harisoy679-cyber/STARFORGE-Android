
#include <jni.h>
#include "calibration_math16.h"

#include "stacking_engine16.h"

#include <algorithm>
#include <array>
#include <cstdint>
#include <cstdio>
#include <fstream>
#include <limits>
#include <map>
#include <cmath>
#include <string>
#include <vector>

struct Ppm16Stream {
    std::ifstream file;
    unsigned int width = 0;
    unsigned int height = 0;
    std::streampos dataOffset = 0;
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

        // Size bands from a strict scratch-memory budget. The previous fixed
        // minimum of 16 rows could exceed 64 MiB by a large factor on sessions
        // with many frames (e.g. 195 lights), causing memory pressure and slow
        // garbage collection / paging on phones. Conversely, a 64-row ceiling
        // caused excessive worker creation for ordinary 10-30 frame sessions.
        // Use as many rows as fit, up to 256, but never force an oversized minimum.
        constexpr std::size_t scratchBudgetBytes = 64U * 1024U * 1024U;
        constexpr std::size_t maxBandRows = 256;
        const std::size_t frameTotal = static_cast<std::size_t>(frameCount);
        if (rowBytes > std::numeric_limits<std::size_t>::max() / 2U / frameTotal) {
            return makeResult16(env, "ERROR|Image band memory estimate overflow");
        }
        const std::size_t bytesPerBandRow = rowBytes * 2U * frameTotal;
        const std::size_t budgetRows = scratchBudgetBytes / bytesPerBandRow;
        const std::size_t bandRows = std::max<std::size_t>(
            1U, std::min(budgetRows, maxBandRows));
        if (rowBytes > std::numeric_limits<std::size_t>::max() / bandRows) {
            return makeResult16(env, "ERROR|Image band too large");
        }
        const std::size_t bandBytes = rowBytes * bandRows;
        const std::size_t bandSamples = samplesPerRow * bandRows;

        std::vector<std::vector<unsigned char>> byteBuffers(
            static_cast<std::size_t>(frameCount),
            std::vector<unsigned char>(bandBytes)
        );
        std::vector<std::vector<std::uint16_t>> bandBuffers(
            static_cast<std::size_t>(frameCount),
            std::vector<std::uint16_t>(bandSamples)
        );
        std::vector<const std::uint16_t*> bandPointers(
            static_cast<std::size_t>(frameCount)
        );
        std::vector<std::uint16_t> outputBand(bandSamples);
        std::vector<unsigned char> outputBytes(bandBytes);

        std::ofstream output(outputFile, std::ios::binary | std::ios::trunc);
        if (!output.is_open()) {
            return makeResult16(env, "ERROR|Cannot create output file");
        }
        output << "P6\n" << width << " " << height << "\n65535\n";
        if (!output) {
            output.close();
            std::remove(outputFile.c_str());
            return makeResult16(env, "ERROR|Cannot write output header");
        }

        for (std::size_t y = 0; y < height; y += bandRows) {
            const std::size_t rowsThisBand = std::min(bandRows, height - y);
            const std::size_t bytesThisBand = rowBytes * rowsThisBand;
            const std::size_t samplesThisBand = samplesPerRow * rowsThisBand;

            for (jsize i = 0; i < frameCount; ++i) {
                const std::size_t index = static_cast<std::size_t>(i);
                auto& bytes = byteBuffers[index];
                auto& samples = bandBuffers[index];
                images[index].file.read(
                    reinterpret_cast<char*>(bytes.data()),
                    static_cast<std::streamsize>(bytesThisBand)
                );
                if (images[index].file.gcount() !=
                    static_cast<std::streamsize>(bytesThisBand)) {
                    output.close();
                    std::remove(outputFile.c_str());
                    return makeResult16(
                        env,
                        "ERROR|Incomplete PPM16 data in frame " +
                        std::to_string(i + 1)
                    );
                }

                for (std::size_t sample = 0; sample < samplesThisBand; ++sample) {
                    const std::size_t offset = sample * 2;
                    samples[sample] = static_cast<std::uint16_t>(
                        (static_cast<unsigned int>(bytes[offset]) << 8) |
                        static_cast<unsigned int>(bytes[offset + 1])
                    );
                }
                bandPointers[index] = samples.data();
            }

            if (!starforge::stackRgbFrames16(
                    bandPointers,
                    width * rowsThisBand,
                    method,
                    outputBand.data())) {
                output.close();
                std::remove(outputFile.c_str());
                return makeResult16(env, "ERROR|16-bit stacking failed");
            }

            for (std::size_t sample = 0; sample < samplesThisBand; ++sample) {
                const std::uint16_t value = outputBand[sample];
                outputBytes[sample * 2] = static_cast<unsigned char>(value >> 8);
                outputBytes[sample * 2 + 1] = static_cast<unsigned char>(value & 0xFF);
            }
            output.write(
                reinterpret_cast<const char*>(outputBytes.data()),
                static_cast<std::streamsize>(bytesThisBand)
            );
            if (!output) {
                output.close();
                std::remove(outputFile.c_str());
                return makeResult16(env, "ERROR|Failed writing PPM16 band");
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
        if((hd&&!same(dark))||(hf&&!same(flat))||(hb&&!same(bias))||(hf&&!hb)) return JNI_FALSE;
        const std::size_t samples=(std::size_t)light.width*3, bytes=samples*2;
        std::vector<unsigned char> l(bytes),d(bytes),f(bytes),b(bytes),o(bytes);
        // Keep the three 65,536-bin histograms on the heap. This is about 1.5 MiB;
        // placing it on the native thread stack can overflow Android worker stacks.
        std::vector<std::array<std::uint64_t,65536>> flatHistograms(3);
        std::uint64_t flatCount=0;
        if(hf){
            for(std::size_t y=0;y<light.height;y++){
                if(!flat.file.read((char*)f.data(),(std::streamsize)bytes)||
                   !bias.file.read((char*)b.data(),(std::streamsize)bytes)) return JNI_FALSE;
                for(std::size_t i=0;i<samples;i++){
                    const std::size_t k=i*2;
                    const unsigned fv=((unsigned)f[k]<<8)|f[k+1];
                    const unsigned bv=((unsigned)b[k]<<8)|b[k+1];
                    const unsigned corrected=fv>bv?fv-bv:0u;
                    ++flatHistograms[i%3][corrected];
                }
                flatCount += samples/3;
            }
            if(flatCount==0) return JNI_FALSE;
            flat.file.close(); bias.file.close();
            if(!openPpm16(flatName,flat)||!openPpm16(biasName,bias)) return JNI_FALSE;
        }
        std::array<double,3> norm{1.0,1.0,1.0};
        if(hf) {
            for(std::size_t channel=0;channel<3;channel++) {
                if(!starforge::medianFromHistogram16(flatHistograms[channel],flatCount,norm[channel]) ||
                   !std::isfinite(norm[channel]) || norm[channel]<=0.0) return JNI_FALSE;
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
                    const double bv=(double)(((unsigned)b[k]<<8)|b[k+1]);
                    const double flatSignal=std::max(1.0,fv-bv);
                    // Per-channel normalization prevents a global RGB flat median
                    // from introducing a color cast; floor protects near-dead pixels.
                    value*=norm[i%3]/std::max(norm[i%3]*0.01,flatSignal);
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
        for (unsigned int y = 0; y < in.height; ++y) {
            if (!in.file.read((char*)row.data(), (std::streamsize)bytes)) {
                out.close(); std::remove(outName.c_str()); return JNI_FALSE;
            }
            if (y % (unsigned int)step != 0) continue;
            unsigned int ox = 0;
            for (unsigned int x = 0; x < in.width; x += (unsigned int)step) {
                const std::size_t p = (std::size_t)x * 6;
                const unsigned r = ((unsigned)row[p] << 8) | row[p + 1];
                const unsigned g = ((unsigned)row[p + 2] << 8) | row[p + 3];
                const unsigned b = ((unsigned)row[p + 4] << 8) | row[p + 5];
                const unsigned short lum = (unsigned short)std::clamp(
                    (int)std::lround(0.2126 * r + 0.7152 * g + 0.0722 * b), 0, 65535);
                gray[(std::size_t)ox * 2] = (unsigned char)(lum >> 8);
                gray[(std::size_t)ox * 2 + 1] = (unsigned char)(lum & 255);
                ++ox;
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
    if (inName.empty() || outName.empty() || outputWidth < 16 || outputHeight < 16 ||
        cropX < 0 || cropY < 0 || transform == nullptr) return JNI_FALSE;
    if (env->GetArrayLength(transform) < 6) return JNI_FALSE;
    jdouble t[6]; env->GetDoubleArrayRegion(transform, 0, 6, t);
    for (double v : t) if (!std::isfinite(v)) return JNI_FALSE;
    try {
        Ppm16Stream in;
        if (!openPpm16(inName, in)) return JNI_FALSE;
        const std::size_t rowSamples = (std::size_t)in.width * 3;
        const std::size_t rowBytes = rowSamples * 2;
        std::map<int, std::vector<std::uint16_t>> cache;
        auto getRow = [&](int y) -> const std::vector<std::uint16_t>* {
            if (y < 0 || y >= (int)in.height) return nullptr;
            auto found = cache.find(y);
            if (found != cache.end()) return &found->second;
            std::vector<unsigned char> raw(rowBytes);
            const std::streamoff offset = (std::streamoff)in.dataOffset +
                (std::streamoff)y * (std::streamoff)rowBytes;
            in.file.clear(); in.file.seekg(offset, std::ios::beg);
            if (!in.file.read((char*)raw.data(), (std::streamsize)rowBytes)) return nullptr;
            std::vector<std::uint16_t> decoded(rowSamples);
            for (std::size_t i = 0; i < rowSamples; ++i)
                decoded[i] = (std::uint16_t)(((unsigned)raw[i*2] << 8) | raw[i*2+1]);
            if (cache.size() >= 8) {
                auto victim = cache.begin();
                while (victim != cache.end() && (victim->first == y || victim->first == y + 1)) ++victim;
                if (victim != cache.end()) cache.erase(victim);
            }
            return &cache.emplace(y, std::move(decoded)).first->second;
        };
        std::ofstream out(outName, std::ios::binary | std::ios::trunc);
        if (!out) return JNI_FALSE;
        out << "P6\n" << outputWidth << " " << outputHeight << "\n65535\n";
        std::vector<unsigned char> output((std::size_t)outputWidth * 6);
        for (int y = 0; y < outputHeight; ++y) {
            for (int x = 0; x < outputWidth; ++x) {
                const double rx = (double)(cropX + x), ry = (double)(cropY + y);
                const double sx = t[0]*rx + t[1]*ry + t[2];
                const double sy = t[3]*rx + t[4]*ry + t[5];
                if (!(sx >= 0.0 && sy >= 0.0 && sx < (double)in.width-1.0 &&
                      sy < (double)in.height-1.0)) {
                    out.close(); std::remove(outName.c_str()); return JNI_FALSE;
                }
                const int x0 = (int)std::floor(sx), y0 = (int)std::floor(sy);
                const double fx = sx-x0, fy = sy-y0;
                const auto* r0 = getRow(y0); const auto* r1 = getRow(y0+1);
                if (!r0 || !r1) { out.close(); std::remove(outName.c_str()); return JNI_FALSE; }
                const std::size_t p0 = (std::size_t)x0*3, p1 = (std::size_t)(x0+1)*3;
                for (int c=0;c<3;c++) {
                    const double top = (*r0)[p0+c]*(1.0-fx)+(*r0)[p1+c]*fx;
                    const double bottom = (*r1)[p0+c]*(1.0-fx)+(*r1)[p1+c]*fx;
                    const unsigned short value = (unsigned short)std::clamp(
                        (int)std::lround(top*(1.0-fy)+bottom*fy),0,65535);
                    const std::size_t q=((std::size_t)x*3+(std::size_t)c)*2;
                    output[q]=(unsigned char)(value>>8); output[q+1]=(unsigned char)(value&255);
                }
            }
            out.write((char*)output.data(), (std::streamsize)output.size());
            if (!out) { out.close(); std::remove(outName.c_str()); return JNI_FALSE; }
        }
        out.close();
        if (!out) { std::remove(outName.c_str()); return JNI_FALSE; }
        return JNI_TRUE;
    } catch (...) { std::remove(outName.c_str()); return JNI_FALSE; }
}
