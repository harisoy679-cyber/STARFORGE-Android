
#include <jni.h>
#include "calibration_math16.h"

#include "stacking_engine16.h"
#include "streamutil16.h"
#include "warp_rgb16.h"
#include "starforge_core.h"

#include <algorithm>
#include <array>
#include <cstdint>
#include <cstdio>
#include <fstream>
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
    JNIEnv* env, jobject, jobjectArray inputPaths, jstring outputPath, jint method
) {
    if (inputPaths == nullptr || outputPath == nullptr) return makeResult16(env, "ERROR|Invalid input");
    const jsize count = env->GetArrayLength(inputPaths);
    if (count < 2) return makeResult16(env, "ERROR|At least two frames required");
    if (method < 0 || method > 4) return makeResult16(env, "ERROR|Invalid stacking method");
    const char* outChars = env->GetStringUTFChars(outputPath, nullptr);
    if (!outChars) return makeResult16(env, "ERROR|Cannot read output path");
    const std::string output(outChars);
    env->ReleaseStringUTFChars(outputPath, outChars);
    try {
        std::vector<std::string> ownedPaths;
        ownedPaths.reserve(static_cast<std::size_t>(count));
        for (jsize i = 0; i < count; ++i) {
            auto item = static_cast<jstring>(env->GetObjectArrayElement(inputPaths, i));
            if (!item) return makeResult16(env, "ERROR|Empty input path");
            const char* chars = env->GetStringUTFChars(item, nullptr);
            if (!chars) { env->DeleteLocalRef(item); return makeResult16(env, "ERROR|Cannot read input path"); }
            ownedPaths.emplace_back(chars);
            env->ReleaseStringUTFChars(item, chars);
            env->DeleteLocalRef(item);
        }
        Ppm16Stream first;
        if (!openPpm16(ownedPaths.front(), first)) return makeResult16(env, "ERROR|Cannot open first PPM16 frame");
        const auto width = first.width;
        const auto height = first.height;
        first.file.close();
        std::vector<const char*> pathPointers;
        pathPointers.reserve(ownedPaths.size());
        for (const auto& p : ownedPaths) pathPointers.push_back(p.c_str());
        const int status = sf_stack_rgb16_ppm_files(pathPointers.data(), pathPointers.size(), output.c_str(), method);
        if (status != 0) {
            const char* reason = "Unknown Rust streaming error";
            switch (status) {
                case 1: reason = "Invalid streaming stack arguments"; break;
                case 2: reason = "Input PPM16 is unreadable, invalid, or dimensions differ"; break;
                case 3: reason = "Cannot create or write PPM16 output"; break;
                case 4: reason = "Rust 16-bit stacking kernel failed"; break;
                case 5: reason = "Cannot atomically publish completed output"; break;
                case 6: return makeResult16(env, "CANCELLED|Proses stacking dibatalkan");
                case 7: reason = "Batas memori terlalu kecil untuk jumlah frame"; break;
            }
            return makeResult16(env, std::string("ERROR|") + reason);
        }
        return makeResult16(env, "OK|" + std::to_string(width) + "|" +
            std::to_string(height) + "|" + output);
    } catch (const std::bad_alloc&) {
        std::remove((output + ".part").c_str());
        return makeResult16(env, "ERROR|Memori tidak cukup untuk streaming stack");
    } catch (const std::exception& e) {
        std::remove((output + ".part").c_str());
        return makeResult16(env, std::string("ERROR|Rust streaming bridge: ") + e.what());
    } catch (...) {
        std::remove((output + ".part").c_str());
        return makeResult16(env, "ERROR|Unexpected Rust streaming bridge failure");
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_starforge_android_NativeBridge_prepareStacking16(JNIEnv*, jobject) {
    sf_prepare_stack_rgb16();
}

extern "C" JNIEXPORT void JNICALL
Java_org_starforge_android_NativeBridge_cancelStacking16(JNIEnv*, jobject) {
    sf_cancel_stack_rgb16();
}

extern "C" JNIEXPORT jfloat JNICALL
Java_org_starforge_android_NativeBridge_stackingProgress16(JNIEnv*, jobject) {
    return sf_stack_rgb16_progress();
}

extern "C" JNIEXPORT void JNICALL
Java_org_starforge_android_NativeBridge_setStackMemoryBudgetMb(JNIEnv*, jobject, jint megabytes) {
    sf_set_stack_rgb16_memory_budget_mb(megabytes);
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
