#include <jni.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <limits>
#include <string>
#include <vector>
#include <unordered_map>
#include "affine_fit.h"
#include <skyshot/detect.hpp>
#include <atomic>
#include <chrono>
#include <mutex>
#include <sys/stat.h>

namespace {
struct Image { int w=0,h=0; std::vector<uint16_t> p; };
struct Star { double x,y,flux; };
struct RefStarCache { std::string path; long long size=-1; long long mtime=0; int w=0,h=0; int limit=0; double threshold=0.0; std::vector<Star> stars; };
bool readPgm(const std::string& path, Image& im) {
 std::ifstream f(path,std::ios::binary); if(!f) return false;
 auto tok=[&](std::string& s){ s.clear(); char c; while(f.get(c)){ if(c=='#'){f.ignore(std::numeric_limits<std::streamsize>::max(),'\n');continue;} if(std::isspace((unsigned char)c)) continue; s+=c; break;} while(f.get(c)){ if(std::isspace((unsigned char)c)) { if(c=='\r' && f.peek()=='\n') f.get(); return true; } s+=c;} return !s.empty(); };
 std::string s; if(!tok(s)||s!="P5")return false;
 if(!tok(s))return false; try{im.w=std::stoi(s);}catch(...){return false;}
 if(!tok(s))return false; try{im.h=std::stoi(s);}catch(...){return false;}
 if(!tok(s))return false; int maxv=0; try{maxv=std::stoi(s);}catch(...){return false;}
 if(im.w<16||im.h<16||im.w>30000||im.h>30000||maxv<1||maxv>65535)return false;
 size_t n=(size_t)im.w*im.h; if(n>150000000)return false; im.p.resize(n);
 // Decode in bounded chunks instead of allocating a second full-frame byte
 // array beside the uint16 image. This cuts registration peak RAM substantially
 // on large PGM luminance frames and avoids frame-size-proportional scratch.
 const size_t bytesPerSample=maxv<256?1U:2U;
 constexpr size_t chunkLimit=1U<<20;
 std::vector<uint8_t> buffer(std::min(chunkLimit,n*bytesPerSample));
 size_t done=0;
 while(done<n){
  size_t count=std::min(buffer.size()/bytesPerSample,n-done);
  size_t byteCount=count*bytesPerSample;
  if(!f.read((char*)buffer.data(),(std::streamsize)byteCount))return false;
  if(bytesPerSample==1){
   for(size_t i=0;i<count;++i)
    im.p[done+i]=(uint16_t)((unsigned)buffer[i]*65535u/(unsigned)maxv);
  }else{
   for(size_t i=0;i<count;++i){
    unsigned value=((unsigned)buffer[2*i]<<8)|buffer[2*i+1];
    im.p[done+i]=(uint16_t)(value*65535u/(unsigned)maxv);
   }
  }
  done+=count;
 }
 return true;
}
std::vector<Star> stars(const Image& im,double threshold,int limit){
 // Skyshot supplies the sub-pixel source measurements. Apply the caller's
 // minimum peak-above-local-background threshold here: previously the JNI
 // threshold was only included in the cache key and never affected detection,
 // so changing sensitivity in the app silently did nothing.
 skyshot::image_io::GrayImage gray;
 gray.width=static_cast<uint32_t>(im.w);
 gray.height=static_cast<uint32_t>(im.h);
 gray.pixels.resize(im.p.size());
 for(size_t i=0;i<im.p.size();++i) gray.pixels[i]=static_cast<float>(im.p[i]);
 std::atomic<bool> cancel{false};
 const auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(8);
 const auto field=skyshot::detect::detect(gray,cancel,deadline);
 const double minimumPeak=std::isfinite(threshold)?std::max(0.0,threshold):0.0;
 std::vector<Star> out;
 out.reserve(std::min(field.stars.size(),static_cast<size_t>(std::max(limit,0))));
 for(const auto& detected:field.stars){
  if(static_cast<double>(detected.peak)<minimumPeak)continue;
  out.push_back({detected.x,detected.y,detected.flux});
 }
 std::sort(out.begin(),out.end(),[](const Star&a,const Star&b){return a.flux>b.flux;});
 if(static_cast<int>(out.size())>limit)out.resize(static_cast<size_t>(limit));
 return out;
}
using Pair = starforge::registration::Pair;
double medianValue(std::vector<double>& values) {
 if(values.empty()) return 0.0;
 const size_t mid=values.size()/2;
 std::nth_element(values.begin(),values.begin()+mid,values.end());
 const double upper=values[mid];
 if(values.size()%2) return upper;
 const double lower=*std::max_element(values.begin(),values.begin()+mid);
 return (lower+upper)*0.5;
}
}
extern "C" JNIEXPORT jdoubleArray JNICALL
Java_org_starforge_android_DssNativeBridge_registerAffine(JNIEnv* e,jobject,jstring ref,jstring target,jdouble threshold,jint maxStars,jdouble tolerance){
 auto str=[&](jstring s){if(!s)return std::string();const char*c=e->GetStringUTFChars(s,nullptr);if(!c)return std::string();std::string v(c);e->ReleaseStringUTFChars(s,c);return v;};
 Image a,b;if(!readPgm(str(ref),a)||!readPgm(str(target),b)||a.w!=b.w||a.h!=b.h)return e->NewDoubleArray(0);
 const int starLimit=std::clamp((int)maxStars,20,5000);
 // The same reference is matched against every frame. Cache its detections;
 // threshold is part of the key to prevent stale results when sensitivity changes.
 std::vector<Star> sa;
 {
  static std::mutex referenceMutex;
  static RefStarCache referenceCache;
  const std::string refPath=str(ref);
  struct stat info{};
  const bool haveStat=::stat(refPath.c_str(),&info)==0;
  const long long fileSize=haveStat?static_cast<long long>(info.st_size):-1;
  const long long fileTime=haveStat
      ? static_cast<long long>(info.st_mtim.tv_sec) * 1000000000LL + info.st_mtim.tv_nsec
      : 0;
  std::lock_guard<std::mutex> lock(referenceMutex);
  if(haveStat&&referenceCache.path==refPath&&referenceCache.size==fileSize&&
     referenceCache.mtime==fileTime&&referenceCache.w==a.w&&referenceCache.h==a.h&&
     referenceCache.limit==starLimit&&referenceCache.threshold==threshold){
   sa=referenceCache.stars;
  }else{
   sa=stars(a,threshold,starLimit);
   referenceCache={refPath,fileSize,fileTime,a.w,a.h,starLimit,threshold,sa};
  }
 }
 auto sb=stars(b,threshold,starLimit);
 // Use a spatial hash for star matching. The previous nested loops compared
 // every star in frame A with every star in frame B twice (O(N^2)); at 4,000
 // stars this creates tens of millions of distance calculations per frame.
 // A 12-pixel grid keeps the same search radii but visits only nearby cells.
 constexpr double cellSize=12.0;
 using StarGrid=std::unordered_map<std::uint64_t,std::vector<std::size_t>>;
 auto cellKey=[](int x,int y)->std::uint64_t {
  return (static_cast<std::uint64_t>(static_cast<std::uint32_t>(x))<<32) |
         static_cast<std::uint32_t>(y);
 };
 auto cellCoord=[](double value)->int { return static_cast<int>(std::floor(value/cellSize)); };
 auto makeGrid=[&](const std::vector<Star>& points){
  StarGrid grid;grid.reserve(points.size()*2);
  for(size_t i=0;i<points.size();++i)
   grid[cellKey(cellCoord(points[i].x),cellCoord(points[i].y))].push_back(i);
  return grid;
 };
 auto nearest=[&](const std::vector<Star>& points,const StarGrid& grid,
                  double x,double y,double radius)->int {
  const int minX=cellCoord(x-radius),maxX=cellCoord(x+radius);
  const int minY=cellCoord(y-radius),maxY=cellCoord(y+radius);
  const double radius2=radius*radius;
  double best2=radius2;
  int best=-1;
  for(int gy=minY;gy<=maxY;++gy)for(int gx=minX;gx<=maxX;++gx){
   const auto found=grid.find(cellKey(gx,gy));
   if(found==grid.end())continue;
   for(const size_t index:found->second){
    const double dx=points[index].x-x,dy=points[index].y-y;
    const double d2=dx*dx+dy*dy;
    if(d2<best2 || (d2==best2 && (best<0 || index<static_cast<size_t>(best)))){
     best2=d2;best=static_cast<int>(index);
    }
   }
  }
  return best;
 };
 const StarGrid gridA=makeGrid(sa),gridB=makeGrid(sb);
 // Estimate translation with a 2-D offset vote instead of taking the
 // median of every nearest-neighbour displacement. In a dense star field,
 // unrelated neighbours create many plausible but incorrect offsets; the
 // dominant displacement cluster is much more likely to represent the sky.
 constexpr double coarseRadius=120.0;
 constexpr double voteCell=4.0;
 constexpr int candidatesPerStar=8;
 std::vector<std::array<double,2>> offsets;
 offsets.reserve(sa.size()*candidatesPerStar);
 std::unordered_map<std::uint64_t,std::vector<std::size_t>> votes;
 auto voteKey=[](int x,int y)->std::uint64_t {
  return (static_cast<std::uint64_t>(static_cast<std::uint32_t>(x))<<32) |
         static_cast<std::uint32_t>(y);
 };
 // Keep several nearby candidates per reference star. A single nearest
 // neighbour is often the wrong star in dense Milky-Way fields. Reuse the
 // candidate buffer across stars instead of allocating one vector per star.
 std::vector<std::pair<double,std::size_t>> local;
 local.reserve(candidatesPerStar * 4);
 const double coarseRadius2=coarseRadius*coarseRadius;
 for(const auto& aStar:sa){
  local.clear();
  const int minX=cellCoord(aStar.x-coarseRadius),maxX=cellCoord(aStar.x+coarseRadius);
  const int minY=cellCoord(aStar.y-coarseRadius),maxY=cellCoord(aStar.y+coarseRadius);
  for(int gy=minY;gy<=maxY;++gy)for(int gx=minX;gx<=maxX;++gx){
   const auto found=gridB.find(cellKey(gx,gy));if(found==gridB.end())continue;
   for(const std::size_t index:found->second){
    const double dx=sb[index].x-aStar.x,dy=sb[index].y-aStar.y;
    const double d2=dx*dx+dy*dy;
    if(d2<=coarseRadius2)local.push_back({d2,index});
   }
  }
  if(local.empty())continue;
  const std::size_t keep=std::min<std::size_t>(candidatesPerStar,local.size());
  if(local.size()>keep){
   std::partial_sort(local.begin(),local.begin()+keep,local.end(),
    [](const auto& x,const auto& y){return x.first<y.first;});
  }
  for(std::size_t k=0;k<keep;++k){
   const auto& bStar=sb[local[k].second];
   const double dx=bStar.x-aStar.x,dy=bStar.y-aStar.y;
   const std::size_t index=offsets.size();
   offsets.push_back({dx,dy});
   votes[voteKey(static_cast<int>(std::floor(dx/voteCell)),
                 static_cast<int>(std::floor(dy/voteCell)))].push_back(index);
  }
 }
 if(offsets.size()<3)return e->NewDoubleArray(0);
 std::size_t bestVote=0;
 int bestCellX=0,bestCellY=0;
 for(const auto& entry:votes){
  const int cx=static_cast<int>(static_cast<std::uint32_t>(entry.first>>32));
  const int cy=static_cast<int>(static_cast<std::uint32_t>(entry.first));
  std::size_t support=0;
  for(int oy=-1;oy<=1;++oy)for(int ox=-1;ox<=1;++ox){
   const auto found=votes.find(voteKey(cx+ox,cy+oy));
   if(found!=votes.end())support+=found->second.size();
  }
  if(support>bestVote){bestVote=support;bestCellX=cx;bestCellY=cy;}
 }
 std::vector<double> offsetX,offsetY;
 for(int oy=-1;oy<=1;++oy)for(int ox=-1;ox<=1;++ox){
  const auto found=votes.find(voteKey(bestCellX+ox,bestCellY+oy));
  if(found==votes.end())continue;
  for(const std::size_t index:found->second){
   offsetX.push_back(offsets[index][0]);offsetY.push_back(offsets[index][1]);
  }
 }
 if(offsetX.size()<3)return e->NewDoubleArray(0);
 const double shiftX=medianValue(offsetX),shiftY=medianValue(offsetY);
 // Reciprocal nearest neighbours reject ambiguous/crowded-field matches.
 std::vector<int> nearestB(sa.size(),-1),nearestA(sb.size(),-1);
 for(size_t i=0;i<sa.size();++i)
  nearestB[i]=nearest(sb,gridB,sa[i].x+shiftX,sa[i].y+shiftY,18.0);
 for(size_t j=0;j<sb.size();++j)
  nearestA[j]=nearest(sa,gridA,sb[j].x-shiftX,sb[j].y-shiftY,18.0);
 std::vector<Pair> pairs;pairs.reserve(std::min(sa.size(),sb.size()));
 for(size_t i=0;i<sa.size();++i){
  const int j=nearestB[i];
  if(j>=0&&nearestA[static_cast<size_t>(j)]==static_cast<int>(i))
   pairs.push_back({sa[i].x,sa[i].y,sb[static_cast<size_t>(j)].x,sb[static_cast<size_t>(j)].y});
 }
 if(pairs.size()<3)return e->NewDoubleArray(0);
 double bestM[6]={1,0,0,0,1,0};std::vector<size_t> bestIn;const double tol=std::clamp((double)tolerance,0.5,8.0);
 // Deterministic pseudo-random RANSAC samples. The previous arithmetic
 // sequence repeatedly selected correlated triplets and could miss the
 // correct affine model when only a small fraction of candidate pairs matched.
 const size_t n=pairs.size();
 std::uint64_t rng=0x9e3779b97f4a7c15ULL ^ static_cast<std::uint64_t>(n);
 auto nextIndex=[&]()->size_t{
  rng^=rng>>12;rng^=rng<<25;rng^=rng>>27;
  return static_cast<size_t>((rng*2685821657736338717ULL)%n);
 };
 const size_t iterations=std::min<size_t>(3000,std::max<size_t>(800,n*3));
 // Reuse RANSAC scratch storage. Allocating two vectors on every hypothesis
 // caused thousands of heap allocations per LIGHT frame and added avoidable
 // latency on mid-range Android devices.
 std::vector<size_t> seed(3);
 std::vector<size_t> in;
 in.reserve(n);
 for(size_t k=0;k<iterations;k++){
  const size_t i=nextIndex(),j=nextIndex(),l=nextIndex();
  if(i==j||i==l||j==l)continue;
  seed[0]=i;seed[1]=j;seed[2]=l;double m[6];
  if(!starforge::registration::fitAffine(pairs,seed,m))continue;
  in.clear();
  for(size_t z=0;z<n;z++){
   const auto&q=pairs[z];
   const double x=m[0]*q.x+m[1]*q.y+m[2],y=m[3]*q.x+m[4]*q.y+m[5];
   if(std::hypot(x-q.u,y-q.v)<=tol)in.push_back(z);
  }
  if(in.size()>bestIn.size()){bestIn.swap(in);std::copy(m,m+6,bestM);}
 }
 if(bestIn.size()<8 || !starforge::registration::fitAffine(pairs,bestIn,bestM))
  return e->NewDoubleArray(0);

 // Re-evaluate the refitted model. A large inlier count alone is unsafe in a
 // crowded nebula: false correspondences can describe a mathematically valid
 // but physically wrong affine transform and stretch every star radially.
 std::vector<size_t> verified;
 std::vector<double> residuals;
 verified.reserve(bestIn.size()); residuals.reserve(bestIn.size());
 double minX=std::numeric_limits<double>::max(), maxX=-minX;
 double minY=std::numeric_limits<double>::max(), maxY=-minY;
 for(size_t z=0;z<pairs.size();++z){
  const auto&q=pairs[z];
  const double x=bestM[0]*q.x+bestM[1]*q.y+bestM[2];
  const double y=bestM[3]*q.x+bestM[4]*q.y+bestM[5];
  const double error=std::hypot(x-q.u,y-q.v);
  if(std::isfinite(error)&&error<=tol){
   verified.push_back(z); residuals.push_back(error);
   minX=std::min(minX,q.x);maxX=std::max(maxX,q.x);
   minY=std::min(minY,q.y);maxY=std::max(maxY,q.y);
  }
 }
 if(verified.size()<8 || !starforge::registration::fitAffine(pairs,verified,bestM))
  return e->NewDoubleArray(0);
 // Validate the affine linear part by its singular values. This accepts normal
 // field rotation but rejects scale changes, strong shear and degenerate fits.
 const double aa=bestM[0]*bestM[0]+bestM[3]*bestM[3];
 const double bb=bestM[1]*bestM[1]+bestM[4]*bestM[4];
 const double ab=bestM[0]*bestM[1]+bestM[3]*bestM[4];
 const double trace=aa+bb;
 const double disc=std::sqrt(std::max(0.0,(aa-bb)*(aa-bb)+4.0*ab*ab));
 const double sMax=std::sqrt(std::max(0.0,(trace+disc)*0.5));
 const double sMin=std::sqrt(std::max(0.0,(trace-disc)*0.5));
 if(!std::isfinite(sMin)||!std::isfinite(sMax)||sMin<0.85||sMax>1.15||
    bestM[0]*bestM[4]-bestM[1]*bestM[3]<=0.0)
  return e->NewDoubleArray(0);
 // Inliers must span a meaningful part of both image axes. Clustered matches
 // cannot constrain a full-frame transform reliably.
 if((maxX-minX)<a.w*0.15 || (maxY-minY)<a.h*0.15)
  return e->NewDoubleArray(0);
 std::sort(residuals.begin(),residuals.end());
 const double p95=residuals[std::min(residuals.size()-1,(residuals.size()*95)/100)];
 if(!std::isfinite(p95)||p95>tol)
  return e->NewDoubleArray(0);
 jdouble out[9]={bestM[0],bestM[1],bestM[2],bestM[3],bestM[4],bestM[5],
                 (double)verified.size(),(double)pairs.size(),p95};
 auto r=e->NewDoubleArray(9);if(r)e->SetDoubleArrayRegion(r,0,9,out);return r;
}
