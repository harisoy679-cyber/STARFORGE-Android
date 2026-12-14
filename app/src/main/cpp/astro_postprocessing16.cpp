#include <jni.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <cctype>
#include <cstdint>
#include <cstdio>
#include <fstream>
#include <limits>
#include <string>
#include <vector>

namespace {
struct Ppm16 {
    std::ifstream file;
    std::uint32_t width=0, height=0;
    std::streampos pixels=0;
};
bool token(std::istream& in, std::string& out) {
    out.clear(); char c=0;
    while (in.get(c)) {
        if (c=='#') { in.ignore(std::numeric_limits<std::streamsize>::max(),'\n'); continue; }
        if (!std::isspace(static_cast<unsigned char>(c))) break;
    }
    if (!in) return false;
    out.push_back(c);
    while (in.get(c)) {
        if (std::isspace(static_cast<unsigned char>(c))) {
            if(c=='\r' && in.peek()=='\n') in.get();
            return true;
        }
        out.push_back(c);
    }
    return true;
}
bool openPpm(const std::string& path, Ppm16& p) {
    p.file.open(path,std::ios::binary); if(!p.file) return false;
    std::string t;
    try {
        if(!token(p.file,t)||t!="P6"||!token(p.file,t)) return false;
        auto w=std::stoul(t); if(!token(p.file,t)) return false;
        auto h=std::stoul(t); if(!token(p.file,t)||t!="65535") return false;
        if(!w||!h||w>100000||h>100000) return false;
        p.width=static_cast<std::uint32_t>(w); p.height=static_cast<std::uint32_t>(h);
        p.pixels=p.file.tellg();
        return p.pixels>=0;
    } catch(...) { return false; }
}
std::uint16_t read16(const unsigned char* p) { return static_cast<std::uint16_t>((p[0]<<8)|p[1]); }
void write16(unsigned char* p,std::uint16_t v) { p[0]=static_cast<unsigned char>(v>>8); p[1]=static_cast<unsigned char>(v); }
std::uint16_t percentile(std::vector<std::uint16_t>& v, double q) {
    if(v.empty()) return 0;
    const auto k=static_cast<std::size_t>(q*static_cast<double>(v.size()-1));
    std::nth_element(v.begin(),v.begin()+k,v.end()); return v[k];
}
}
extern "C" JNIEXPORT jboolean JNICALL
Java_org_starforge_android_AstroPostProcessing_removeBackgroundGradient16(
    JNIEnv* env,jobject,jstring inputPath,jstring outputPath,jint gridSize,jdouble strength) {
    if(!inputPath||!outputPath||gridSize<8||gridSize>256||
       !std::isfinite(strength)||strength<0.0||strength>1.5) return JNI_FALSE;
    const char* inChars=env->GetStringUTFChars(inputPath,nullptr);
    const char* outChars=env->GetStringUTFChars(outputPath,nullptr);
    if(!inChars||!outChars) {
        if(inChars) env->ReleaseStringUTFChars(inputPath,inChars);
        if(outChars) env->ReleaseStringUTFChars(outputPath,outChars);
        return JNI_FALSE;
    }
    const std::string inPath(inChars),outPath(outChars);
    env->ReleaseStringUTFChars(inputPath,inChars); env->ReleaseStringUTFChars(outputPath,outChars);
    Ppm16 src;
    if(!openPpm(inPath,src)) return JNI_FALSE;
    const std::size_t w=src.width,h=src.height;
    if(w>std::numeric_limits<std::size_t>::max()/6 || w*6>static_cast<std::size_t>(std::numeric_limits<std::streamsize>::max())) return JNI_FALSE;
    const std::size_t cell=static_cast<std::size_t>(gridSize);
    const std::size_t cols=(w+cell-1)/cell, rows=(h+cell-1)/cell;
    if(cols*rows>200000) return JNI_FALSE;
    std::array<std::vector<std::uint16_t>,3> model;
    for(auto& c:model) c.resize(cols*rows);
    std::vector<unsigned char> row(w*6);
    // Estimate each grid row in one sequential image pass. The previous
    // cell-by-cell loop repeatedly sought and reread the same scanline for every
    // horizontal cell; this keeps only one grid row of samples in memory while
    // reducing random seeks by approximately the number of grid columns.
    for(std::size_t gy=0;gy<rows;++gy) {
        std::vector<std::array<std::vector<std::uint16_t>,3>> samples(cols);
        const std::size_t y0=gy*cell,y1=std::min(h,y0+cell);
        for(std::size_t y=y0;y<y1;y+=4) {
            src.file.clear();
            src.file.seekg(src.pixels+static_cast<std::streamoff>(y*w*6));
            if(!src.file.read(reinterpret_cast<char*>(row.data()),static_cast<std::streamsize>(row.size()))) return JNI_FALSE;
            for(std::size_t x=0;x<w;x+=4) {
                auto& cellSamples=samples[x/cell];
                const std::size_t offset=x*6;
                for(int channel=0;channel<3;++channel)
                    cellSamples[channel].push_back(read16(row.data()+offset+channel*2));
            }
        }
        for(std::size_t gx=0;gx<cols;++gx) {
            const std::size_t idx=gy*cols+gx;
            for(int channel=0;channel<3;++channel)
                model[channel][idx]=percentile(samples[gx][channel],0.30);
        }
    }
    std::array<std::uint16_t,3> global{};
    for(int c=0;c<3;++c) {
        auto copy=model[c]; global[c]=percentile(copy,0.50);
    }
    std::ofstream out(outPath,std::ios::binary|std::ios::trunc);
    if(!out) return JNI_FALSE;
    out<<"P6\n"<<w<<" "<<h<<"\n65535\n";
    std::vector<unsigned char> output(w*6);
    for(std::size_t y=0;y<h;++y) {
        src.file.clear(); src.file.seekg(src.pixels+static_cast<std::streamoff>(y*w*6));
        if(!src.file.read(reinterpret_cast<char*>(row.data()),static_cast<std::streamsize>(row.size()))) return JNI_FALSE;
        const double gy=(static_cast<double>(y)/cell)-0.5;
        const auto y0=static_cast<std::size_t>(std::max(0.0,std::floor(gy)));
        const auto y1=std::min(rows-1,y0+1); const double fy=std::clamp(gy-std::floor(gy),0.0,1.0);
        for(std::size_t x=0;x<w;++x) {
            const double gx=(static_cast<double>(x)/cell)-0.5;
            const auto x0=static_cast<std::size_t>(std::max(0.0,std::floor(gx)));
            const auto x1=std::min(cols-1,x0+1); const double fx=std::clamp(gx-std::floor(gx),0.0,1.0);
            for(int c=0;c<3;++c) {
                auto at=[&](std::size_t xx,std::size_t yy){return static_cast<double>(model[c][yy*cols+xx]);};
                const double top=at(std::min(x0,cols-1),y0)*(1-fx)+at(x1,y0)*fx;
                const double bottom=at(std::min(x0,cols-1),y1)*(1-fx)+at(x1,y1)*fx;
                const double background=top*(1-fy)+bottom*fy;
                const double correction=(background-static_cast<double>(global[c]))*strength;
                const double value=std::clamp(static_cast<double>(read16(row.data()+x*6+c*2))-correction,0.0,65535.0);
                write16(output.data()+x*6+c*2,static_cast<std::uint16_t>(std::lround(value)));
            }
        }
        out.write(reinterpret_cast<const char*>(output.data()),static_cast<std::streamsize>(output.size()));
        if(!out) return JNI_FALSE;
    }
    out.flush(); return out?JNI_TRUE:JNI_FALSE;
}


extern "C" JNIEXPORT jboolean JNICALL
Java_org_starforge_android_AstroPostProcessing_denoiseChroma16(
    JNIEnv* env,jobject,jstring inputPath,jstring outputPath,jdouble strength) {
    if(!inputPath||!outputPath||!std::isfinite(strength)||strength<0.0||strength>1.0) return JNI_FALSE;
    const char* inChars=env->GetStringUTFChars(inputPath,nullptr);
    const char* outChars=env->GetStringUTFChars(outputPath,nullptr);
    if(!inChars||!outChars) {
        if(inChars) env->ReleaseStringUTFChars(inputPath,inChars);
        if(outChars) env->ReleaseStringUTFChars(outputPath,outChars);
        return JNI_FALSE;
    }
    const std::string inPath(inChars),outPath(outChars);
    env->ReleaseStringUTFChars(inputPath,inChars); env->ReleaseStringUTFChars(outputPath,outChars);
    Ppm16 src;
    if(!openPpm(inPath,src)||strength<=0.0) return JNI_FALSE;
    const std::size_t w=src.width,h=src.height;
    if(w>std::numeric_limits<std::size_t>::max()/6U) return JNI_FALSE;
    const std::size_t rowBytes=w*6U;
    if(rowBytes>static_cast<std::size_t>(std::numeric_limits<std::streamsize>::max())) return JNI_FALSE;
    try {
        std::array<std::vector<unsigned char>,3> rows;
        for(auto& row:rows) row.resize(rowBytes);
        std::vector<unsigned char> outRow(rowBytes);
        auto readRow=[&](std::size_t y,std::vector<unsigned char>& row)->bool {
            src.file.clear();
            src.file.seekg(src.pixels+static_cast<std::streamoff>(y*rowBytes));
            return src.file.read(reinterpret_cast<char*>(row.data()),static_cast<std::streamsize>(rowBytes)).good();
        };
        std::ofstream out(outPath,std::ios::binary|std::ios::trunc);
        if(!out) return JNI_FALSE;
        out<<"P6\n"<<w<<" "<<h<<"\n65535\n";
        constexpr double kr=0.2126, kg=0.7152, kb=0.0722;
        constexpr double invSigma2=1.0/(2.0*0.018*0.018*65535.0*65535.0);
        const double chromaBlend=0.72*strength;
        const double lumaBlend=0.10*strength;
        if(!readRow(0,rows[0]) ||
           !readRow(std::min<std::size_t>(1,h-1),rows[1]) ||
           !readRow(std::min<std::size_t>(2,h-1),rows[2])) {
            out.close(); std::remove(outPath.c_str()); return JNI_FALSE;
        }
        for(std::size_t y=0;y<h;++y) {
            for(std::size_t x=0;x<w;++x) {
                const std::size_t center=x*6U;
                const double cr0=read16(rows[1].data()+center);
                const double cg0=read16(rows[1].data()+center+2);
                const double cb0=read16(rows[1].data()+center+4);
                const double centerY=kr*cr0+kg*cg0+kb*cb0;
                const double centerCr=cr0-centerY, centerCb=cb0-centerY;
                double sumW=0,sumY=0,sumCr=0,sumCb=0;
                for(int dy=-1;dy<=1;++dy) {
                    const auto& row=(dy<0?rows[0]:(dy>0?rows[2]:rows[1]));
                    for(int dx=-1;dx<=1;++dx) {
                        const std::size_t xx=static_cast<std::size_t>(std::clamp<long long>(
                            static_cast<long long>(x)+dx,0,static_cast<long long>(w-1)));
                        const std::size_t k=xx*6U;
                        const double rr=read16(row.data()+k),gg=read16(row.data()+k+2),bb=read16(row.data()+k+4);
                        const double sampleY=kr*rr+kg*gg+kb*bb;
                        const double d=sampleY-centerY;
                        const double spatial=(dx==0&&dy==0)?1.0:((dx==0||dy==0)?0.60653066:0.36787944);
                        const double weight=spatial*std::exp(-(d*d)*invSigma2);
                        sumW+=weight; sumY+=weight*sampleY; sumCr+=weight*(rr-sampleY); sumCb+=weight*(bb-sampleY);
                    }
                }
                const double filteredY=sumY/std::max(sumW,1e-12);
                const double filteredCr=sumCr/std::max(sumW,1e-12);
                const double filteredCb=sumCb/std::max(sumW,1e-12);
                const double yyv=centerY+(filteredY-centerY)*lumaBlend;
                const double cr=centerCr+(filteredCr-centerCr)*chromaBlend;
                const double cb=centerCb+(filteredCb-centerCb)*chromaBlend;
                const double rr=std::clamp(yyv+cr,0.0,65535.0);
                const double bb=std::clamp(yyv+cb,0.0,65535.0);
                const double gg=std::clamp((yyv-kr*rr-kb*bb)/kg,0.0,65535.0);
                write16(outRow.data()+center,static_cast<std::uint16_t>(std::lround(rr)));
                write16(outRow.data()+center+2,static_cast<std::uint16_t>(std::lround(gg)));
                write16(outRow.data()+center+4,static_cast<std::uint16_t>(std::lround(bb)));
            }
            out.write(reinterpret_cast<const char*>(outRow.data()),static_cast<std::streamsize>(rowBytes));
            if(!out) { out.close(); std::remove(outPath.c_str()); return JNI_FALSE; }
            if(y+1<h) {
                rows[0].swap(rows[1]);
                rows[1].swap(rows[2]);
                if(!readRow(std::min(h-1,y+2),rows[2])) {
                    out.close(); std::remove(outPath.c_str()); return JNI_FALSE;
                }
            }
        }
        out.flush();
        if(!out) { out.close(); std::remove(outPath.c_str()); return JNI_FALSE; }
        return JNI_TRUE;
    } catch(...) {
        std::remove(outPath.c_str());
        return JNI_FALSE;
    }
}
