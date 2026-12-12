#include <jni.h>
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
    std::vector<Star> out; if(im.w<7||im.h<7) return out;
    for(int y=3;y<im.h-3;y++) for(int x=3;x<im.w-3;x++) {
        const uint16_t v=im.p[(size_t)y*im.w+x]; if(v<threshold) continue;
        bool peak=true;
        for(int yy=-2;yy<=2&&peak;yy++) for(int xx=-2;xx<=2;xx++)
            if((xx||yy) && im.p[(size_t)(y+yy)*im.w+(x+xx)]>v){peak=false;break;}
        if(!peak) continue;
        double sx=0,sy=0,sw=0;
        for(int yy=-2;yy<=2;yy++) for(int xx=-2;xx<=2;xx++){
            double q=std::max(0.0,(double)im.p[(size_t)(y+yy)*im.w+(x+xx)]-threshold*0.5);
            sx+=(x+xx)*q; sy+=(y+yy)*q; sw+=q;
        }
        if(sw>0) out.push_back({sx/sw,sy/sw,sw});
    }
    std::sort(out.begin(),out.end(),[](const Star&a,const Star&b){return a.flux>b.flux;});
    if((int)out.size()>limit) out.resize((size_t)limit);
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
    const uint64_t total=(uint64_t)f.p.size(), lowerTarget=(total-1)/2, upperTarget=total/2;
    uint64_t cumulative=0; uint16_t lower=0,upper=0; bool haveLower=false,haveUpper=false;
    for(size_t value=0;value<histogram.size();value++) { cumulative+=histogram[value];
        if(!haveLower && cumulative>lowerTarget) { lower=(uint16_t)value; haveLower=true; }
        if(cumulative>upperTarget) { upper=(uint16_t)value; haveUpper=true; break; }
    }
    const double norm=((double)lower+(double)upper)*0.5; if(!haveLower||!haveUpper||norm<=0)return JNI_FALSE;
    Pgm16 o{l.w,l.h,std::vector<uint16_t>(l.p.size())};
    for(size_t i=0;i<o.p.size();i++){
        double denom=std::max(1.0,(double)f.p[i]-b.p[i]);
        double v=std::max(0.0,(double)l.p[i]-d.p[i])*norm/denom;
        o.p[i]=(uint16_t)std::clamp(v,0.0,65535.0);
    }
    return writePgm(jstr(e,outputPath),o)?JNI_TRUE:JNI_FALSE;
}
