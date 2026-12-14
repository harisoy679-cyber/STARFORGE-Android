#include <jni.h>
#include "calibration_math16.h"
#include <algorithm>
#include <array>
#include <cctype>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <limits>
#include <string>
#include <vector>

namespace {
struct Pgm16 { int w=0, h=0; std::vector<uint16_t> p; };

bool token(std::istream& in, std::string& s) {
    s.clear();
    while (in >> s) {
        if (!s.empty() && s[0] == '#') { std::string rest; std::getline(in, rest); continue; }
        return true;
    }
    return false;
}
bool readPgm(const std::string& path, Pgm16& im) {
    std::ifstream f(path, std::ios::binary); if (!f) return false;
    std::string t; if (!token(f,t) || t!="P5") return false;
    if (!token(f,t)) return false; try { im.w=std::stoi(t); } catch (...) { return false; }
    if (!token(f,t)) return false; try { im.h=std::stoi(t); } catch (...) { return false; }
    if (!token(f,t) || im.w<=0 || im.h<=0 || im.w>30000 || im.h>30000) return false;
    int maxv=0; try { maxv=std::stoi(t); } catch (...) { return false; }
    if (maxv<=0 || maxv>65535) return false;
    char separator=0; if(!f.get(separator)||!std::isspace((unsigned char)separator)) return false;
    if(separator=='\r' && f.peek()=='\n') f.get();
    const size_t n=(size_t)im.w*(size_t)im.h;
    if (n>200000000) return false;
    im.p.resize(n);
    if (maxv<256) {
        std::vector<unsigned char> b(n); if (!f.read((char*)b.data(), (std::streamsize)n)) return false;
        for(size_t i=0;i<n;i++) im.p[i]=(uint16_t)(b[i]*65535u/(unsigned)maxv);
    } else {
        std::vector<unsigned char> b(n*2); if (!f.read((char*)b.data(), (std::streamsize)b.size())) return false;
        for(size_t i=0;i<n;i++) { unsigned v=((unsigned)b[2*i]<<8)|b[2*i+1]; im.p[i]=(uint16_t)(v*65535u/(unsigned)maxv); }
    }
    return true;
}
bool writePgm(const std::string& path,const Pgm16& im) {
    std::ofstream f(path,std::ios::binary); if(!f) return false;
    f<<"P5\n"<<im.w<<" "<<im.h<<"\n65535\n";
    for(uint16_t v:im.p){ unsigned char b[2]={(unsigned char)(v>>8),(unsigned char)(v&255)}; f.write((char*)b,2); }
    return (bool)f;
}
std::string jstr(JNIEnv* e,jstring s) {
    if(!s) return {}; const char* c=e->GetStringUTFChars(s,nullptr); if(!c) return {};
    std::string out(c); e->ReleaseStringUTFChars(s,c); return out;
}
struct Star { double x,y,flux; };
double median(std::vector<double> v) { if(v.empty()) return 0.0; std::sort(v.begin(),v.end()); const size_t n=v.size(); return n%2 ? v[n/2] : (v[n/2-1]+v[n/2])*0.5; }
std::vector<Star> detect(const Pgm16& im, double threshold, int limit) {
    std::vector<Star> out;
    if (im.w < 7 || im.h < 7 || im.p.empty()) return out;

    // Estimate the image background from a deterministic sparse sample.
    // This keeps star detection usable when the sky pedestal changes between frames.
    std::vector<uint16_t> background;
    background.reserve(im.p.size() / 16 + 1);
    for (size_t i = 0; i < im.p.size(); i += 16) background.push_back(im.p[i]);
    auto middle = background.begin() + background.size() / 2;
    std::nth_element(background.begin(), middle, background.end());
    const double cut = std::max(threshold, static_cast<double>(*middle) + threshold * 0.35);

    for (int y = 3; y < im.h - 3; ++y) {
        for (int x = 3; x < im.w - 3; ++x) {
            const size_t center = static_cast<size_t>(y) * im.w + x;
            const uint16_t value = im.p[center];
            if (value < cut) continue;

            // 8-neighbour peak test with deterministic tie-breaking prevents
            // flat-topped noise peaks from being counted as several stars.
            bool peak = true;
            for (int yy = -1; yy <= 1 && peak; ++yy) {
                for (int xx = -1; xx <= 1; ++xx) {
                    if (xx == 0 && yy == 0) continue;
                    const size_t neighbor = static_cast<size_t>(y + yy) * im.w + (x + xx);
                    const uint16_t other = im.p[neighbor];
                    if (other > value || (other == value && neighbor < center)) {
                        peak = false;
                        break;
                    }
                }
            }
            if (!peak) continue;

            double sx = 0.0, sy = 0.0, weight = 0.0;
            for (int yy = -2; yy <= 2; ++yy) {
                for (int xx = -2; xx <= 2; ++xx) {
                    const double q = std::max(
                        0.0,
                        static_cast<double>(im.p[static_cast<size_t>(y + yy) * im.w + (x + xx)]) - cut * 0.5
                    );
                    sx += (x + xx) * q;
                    sy += (y + yy) * q;
                    weight += q;
                }
            }
            if (weight > 0.0) out.push_back({sx / weight, sy / weight, weight});
        }
    }
    std::sort(out.begin(), out.end(), [](const Star& a, const Star& b) {
        return a.flux > b.flux;
    });
    if (static_cast<int>(out.size()) > limit) out.resize(static_cast<size_t>(limit));
    return out;
}
}
extern "C" JNIEXPORT jdoubleArray JNICALL
Java_org_starforge_android_DssNativeBridge_detectStars(JNIEnv* e,jobject,jstring path,jdouble threshold,jint maxStars) {
    Pgm16 im; if(!readPgm(jstr(e,path),im)) return e->NewDoubleArray(0);
    auto stars=detect(im,threshold,std::clamp((int)maxStars,1,20000));
    std::vector<jdouble> a; a.reserve(stars.size()*3);
    for(auto&s:stars){a.push_back(s.x);a.push_back(s.y);a.push_back(s.flux);}
    auto r=e->NewDoubleArray((jsize)a.size()); if(r&&!a.empty())e->SetDoubleArrayRegion(r,0,(jsize)a.size(),a.data()); return r;
}
extern "C" JNIEXPORT jdoubleArray JNICALL
Java_org_starforge_android_DssNativeBridge_measureFrameQuality(
    JNIEnv* e, jobject, jstring path, jdouble threshold, jint maxStars
) {
    Pgm16 im;
    if (!readPgm(jstr(e, path), im)) return e->NewDoubleArray(0);
    const auto stars = detect(im, threshold, std::clamp((int)maxStars, 1, 20000));
    if (stars.empty()) {
        jdouble empty[4] = {0.0, 0.0, 1.0, 0.0};
        auto result = e->NewDoubleArray(4);
        if (result) e->SetDoubleArrayRegion(result, 0, 4, empty);
        return result;
    }

    // Measure the PSF over a wider 7x7 aperture and estimate its local sky
    // from the surrounding 8-pixel square annulus. A single image-wide median
    // biases FWHM in gradients/vignetting, while a 5x5 aperture truncates broad
    // stars and makes their measured FWHM look artificially sharp.
    std::vector<double> widths, ellipticities;
    widths.reserve(stars.size());
    ellipticities.reserve(stars.size());

    for (const auto& star : stars) {
        const int cx = (int)std::lround(star.x);
        const int cy = (int)std::lround(star.y);
        if (cx < 4 || cy < 4 || cx >= im.w - 4 || cy >= im.h - 4) continue;

        std::vector<double> annulus;
        annulus.reserve(32);
        for (int dy=-4; dy<=4; ++dy) for (int dx=-4; dx<=4; ++dx) {
            if (std::max(std::abs(dx), std::abs(dy)) != 4) continue;
            annulus.push_back(static_cast<double>(im.p[(size_t)(cy+dy)*im.w+(cx+dx)]));
        }
        const double localBackground = median(annulus);
        double sum=0.0, xx=0.0, yy=0.0, xy=0.0;
        bool saturated=false;
        for (int dy=-3; dy<=3; ++dy) for (int dx=-3; dx<=3; ++dx) {
            const double pixel=static_cast<double>(im.p[(size_t)(cy+dy)*im.w+(cx+dx)]);
            if (pixel >= 65530.0) saturated=true;
            const double weight=std::max(0.0, pixel-localBackground);
            sum+=weight; xx+=weight*dx*dx; yy+=weight*dy*dy; xy+=weight*dx*dy;
        }
        // Clipped PSFs cannot provide a reliable FWHM or ellipticity estimate.
        if (saturated || sum<=0.0) continue;
        const double a=xx/sum, b=xy/sum, d=yy/sum;
        const double trace=a+d;
        const double disc=std::sqrt(std::max(0.0,(a-d)*(a-d)+4.0*b*b));
        const double major=std::max(1e-6,(trace+disc)*0.5);
        const double minor=std::max(1e-6,(trace-disc)*0.5);
        const double fwhm=2.354820045*std::sqrt((major+minor)*0.5);
        if (!std::isfinite(fwhm) || fwhm<=0.0) continue;
        widths.push_back(fwhm);
        ellipticities.push_back(std::sqrt(major/minor));
    }
    auto med = [](std::vector<double>& v) {
        if (v.empty()) return 0.0;
        const size_t m=v.size()/2;
        std::nth_element(v.begin(),v.begin()+m,v.end());
        const double hi=v[m];
        if (v.size()%2) return hi;
        const double lo=*std::max_element(v.begin(),v.begin()+m);
        return (lo+hi)*0.5;
    };
    const double fwhm=med(widths);
    const double ellipticity=med(ellipticities);
    // Only unsaturated, in-bounds PSFs with valid FWHM contribute to the
    // sharpness score. Raw detections remain in values[0] for registration
    // diagnostics, but clipped/edge detections cannot inflate reference rank.
    const double score=widths.empty() || !std::isfinite(fwhm) || !std::isfinite(ellipticity)
        ? 0.0
        : std::log1p((double)widths.size()) /
            std::max(0.25, fwhm*fwhm*ellipticity);
    jdouble values[4]={(double)stars.size(),fwhm,ellipticity,score};
    auto result=e->NewDoubleArray(4);
    if(result)e->SetDoubleArrayRegion(result,0,4,values);
    return result;
}

extern "C" JNIEXPORT jdoubleArray JNICALL
Java_org_starforge_android_DssNativeBridge_registerTranslation(JNIEnv* e,jobject,jstring refPath,jstring targetPath,jdouble threshold,jint maxStars) {
    Pgm16 a,b; if(!readPgm(jstr(e,refPath),a)||!readPgm(jstr(e,targetPath),b)||a.w!=b.w||a.h!=b.h)return e->NewDoubleArray(0);
    auto sa=detect(a,threshold,std::clamp((int)maxStars,1,20000));
    auto sb=detect(b,threshold,std::clamp((int)maxStars,1,20000));
    std::vector<double> dx,dy;
    for(const auto& x:sa){
        double best=1e30; const Star* match=nullptr;
        for(const auto& y:sb){double d=std::hypot(y.x-x.x,y.y-x.y); if(d<best){best=d;match=&y;}}
        if(match&&best<30.0){dx.push_back(match->x-x.x);dy.push_back(match->y-x.y);}
    }
    jdouble out[3]={median(dx),median(dy),(double)dx.size()};
    auto r=e->NewDoubleArray(3); if(r)e->SetDoubleArrayRegion(r,0,3,out); return r;
}
extern "C" JNIEXPORT jboolean JNICALL
Java_org_starforge_android_DssNativeBridge_calibratePgm(JNIEnv* e,jobject,jstring lightPath,jstring darkPath,jstring flatPath,jstring biasPath,jstring outputPath) {
    Pgm16 l,d,f,b; if(!readPgm(jstr(e,lightPath),l)||!readPgm(jstr(e,darkPath),d)||
       !readPgm(jstr(e,flatPath),f)||!readPgm(jstr(e,biasPath),b)) return JNI_FALSE;
    if(l.w!=d.w||l.h!=d.h||l.w!=f.w||l.h!=f.h||l.w!=b.w||l.h!=b.h)return JNI_FALSE;
    std::array<uint64_t,65536> histogram{};
    for(size_t i=0;i<f.p.size();i++) { const uint16_t v=f.p[i]>b.p[i] ? (uint16_t)(f.p[i]-b.p[i]) : 0; ++histogram[v]; }
    const uint64_t total=(uint64_t)f.p.size(); double norm=0.0;
    if(!starforge::medianFromHistogram16(histogram,total,norm)||norm<=0.0)return JNI_FALSE;
    Pgm16 o{l.w,l.h,std::vector<uint16_t>(l.p.size())};
    for(size_t i=0;i<o.p.size();i++){
        double denom=std::max(1.0,(double)f.p[i]-b.p[i]);
        double v=std::max(0.0,(double)l.p[i]-d.p[i])*norm/denom;
        o.p[i]=(uint16_t)std::clamp(v,0.0,65535.0);
    }
    return writePgm(jstr(e,outputPath),o)?JNI_TRUE:JNI_FALSE;
}
