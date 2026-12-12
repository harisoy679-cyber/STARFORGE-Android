#include <jni.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <limits>
#include <string>
#include <vector>

namespace {
struct Image { int w=0,h=0; std::vector<uint16_t> p; };
struct Star { double x,y,flux; };
bool readPgm(const std::string& path, Image& im) {
 std::ifstream f(path,std::ios::binary); if(!f) return false;
 auto tok=[&](std::string& s){ s.clear(); char c; while(f.get(c)){ if(c=='#'){f.ignore(std::numeric_limits<std::streamsize>::max(),'\n');continue;} if(std::isspace((unsigned char)c)) continue; s+=c; break;} while(f.get(c)){ if(std::isspace((unsigned char)c)) { if(c=='\r' && f.peek()=='\n') f.get(); return true; } s+=c;} return !s.empty(); };
 std::string s; if(!tok(s)||s!="P5")return false;
 if(!tok(s))return false; try{im.w=std::stoi(s);}catch(...){return false;}
 if(!tok(s))return false; try{im.h=std::stoi(s);}catch(...){return false;}
 if(!tok(s))return false; int maxv=0; try{maxv=std::stoi(s);}catch(...){return false;}
 if(im.w<16||im.h<16||im.w>30000||im.h>30000||maxv<1||maxv>65535)return false;
 size_t n=(size_t)im.w*im.h; if(n>150000000)return false; im.p.resize(n);
 if(maxv<256){std::vector<uint8_t>b(n);if(!f.read((char*)b.data(),(std::streamsize)n))return false;for(size_t i=0;i<n;i++)im.p[i]=(uint16_t)(b[i]*65535u/(unsigned)maxv);}
 else{std::vector<uint8_t>b(n*2);if(!f.read((char*)b.data(),(std::streamsize)b.size()))return false;for(size_t i=0;i<n;i++)im.p[i]=(uint16_t)((((unsigned)b[2*i]<<8)|b[2*i+1])*65535u/(unsigned)maxv);}
 return true;
}
std::vector<Star> stars(const Image& im,double threshold,int limit){
 std::vector<Star> out; std::vector<uint16_t> sample; sample.reserve(im.p.size()/16);
 for(size_t i=0;i<im.p.size();i+=16)sample.push_back(im.p[i]);
 if(sample.empty())return out; auto mid=sample.begin()+sample.size()/2;std::nth_element(sample.begin(),mid,sample.end());
 const double cut=std::max(threshold,(double)*mid+threshold*0.35);
 // 8-neighbour peak test avoids the previous 5x5 comparison for every pixel.
 // A deterministic tie-break prevents flat-topped noise from producing duplicate stars.
 for(int y=3;y<im.h-3;y++)for(int x=3;x<im.w-3;x++){
  const size_t center=(size_t)y*im.w+x;
  const uint16_t v=im.p[center];if(v<cut)continue;bool peak=true;
  for(int yy=-1;yy<=1&&peak;yy++)for(int xx=-1;xx<=1;xx++){
   if(xx==0&&yy==0)continue;
   const size_t ni=(size_t)(y+yy)*im.w+(size_t)(x+xx);
   const uint16_t nv=im.p[ni];
   if(nv>v||(nv==v&&ni<center)){peak=false;break;}
  }
  if(!peak)continue;double sx=0,sy=0,sw=0;
  for(int yy=-2;yy<=2;yy++)for(int xx=-2;xx<=2;xx++){
   const double q=std::max(0.0,(double)im.p[(size_t)(y+yy)*im.w+x+xx]-cut*0.5);
   sx+=(x+xx)*q;sy+=(y+yy)*q;sw+=q;
  }
  if(sw>0)out.push_back({sx/sw,sy/sw,sw});
 }
 std::sort(out.begin(),out.end(),[](const Star&a,const Star&b){return a.flux>b.flux;});
 if((int)out.size()>limit)out.resize((size_t)limit);return out;
}
struct Pair{double x,y,u,v;};
double medianValue(std::vector<double>& values) {
 if(values.empty()) return 0.0;
 const size_t mid=values.size()/2;
 std::nth_element(values.begin(),values.begin()+mid,values.end());
 const double upper=values[mid];
 if(values.size()%2) return upper;
 const double lower=*std::max_element(values.begin(),values.begin()+mid);
 return (lower+upper)*0.5;
}
bool solve3(double a[3][4],double o[3]){
 for(int c=0;c<3;c++){int p=c;for(int r=c+1;r<3;r++)if(std::abs(a[r][c])>std::abs(a[p][c]))p=r;if(std::abs(a[p][c])<1e-9)return false;
  for(int k=c;k<4;k++)std::swap(a[c][k],a[p][k]);double d=a[c][c];for(int k=c;k<4;k++)a[c][k]/=d;
  for(int r=0;r<3;r++)if(r!=c){double q=a[r][c];for(int k=c;k<4;k++)a[r][k]-=q*a[c][k];}}
 for(int i=0;i<3;i++)o[i]=a[i][3];return true;
}
bool fit(const std::vector<Pair>& p,const std::vector<size_t>& ids,double m[6]){
 // Center source coordinates before forming normal equations. This avoids
 // the large condition-number penalty from solving [x,y,1] at full sensor
 // coordinates (often tens of thousands of pixels from the origin).
 if(ids.size()<3)return false;
 double cx=0.0,cy=0.0;
 for(size_t id:ids){cx+=p[id].x;cy+=p[id].y;}
 cx/=ids.size();cy/=ids.size();
 double n[3][4]{};
 for(size_t id:ids){
  const auto&q=p[id];double z[3]={q.x-cx,q.y-cy,1.0};
  for(int i=0;i<3;i++){for(int j=0;j<3;j++)n[i][j]+=z[i]*z[j];n[i][3]+=z[i]*q.u;}
 }
 double a[3][4];std::copy(&n[0][0],&n[0][0]+12,&a[0][0]);double x[3];
 if(!solve3(a,x))return false;
 const double ax=x[0],by=x[1],tx=x[2]-ax*cx-by*cy;
 for(int i=0;i<3;i++){for(int j=0;j<3;j++)a[i][j]=n[i][j];a[i][3]=0.0;}
 for(size_t id:ids){const auto&q=p[id];double z[3]={q.x-cx,q.y-cy,1.0};for(int i=0;i<3;i++)a[i][3]+=z[i]*q.v;}
 if(!solve3(a,x))return false;
 const double cxv=x[0],dy=x[1],ty=x[2]-cxv*cx-dy*cy;
 m[0]=ax;m[1]=by;m[2]=tx;m[3]=cxv;m[4]=dy;m[5]=ty;
 for(double v:std::array<double,6>{m[0],m[1],m[2],m[3],m[4],m[5]})if(!std::isfinite(v))return false;
 return true;
}
}
extern "C" JNIEXPORT jdoubleArray JNICALL
Java_org_starforge_android_DssNativeBridge_registerAffine(JNIEnv* e,jobject,jstring ref,jstring target,jdouble threshold,jint maxStars,jdouble tolerance){
 auto str=[&](jstring s){if(!s)return std::string();const char*c=e->GetStringUTFChars(s,nullptr);if(!c)return std::string();std::string v(c);e->ReleaseStringUTFChars(s,c);return v;};
 Image a,b;if(!readPgm(str(ref),a)||!readPgm(str(target),b)||a.w!=b.w||a.h!=b.h)return e->NewDoubleArray(0);
 auto sa=stars(a,threshold,std::clamp((int)maxStars,20,5000));auto sb=stars(b,threshold,std::clamp((int)maxStars,20,5000));
 // Estimate a coarse translation first. This avoids the old hard 12 px
 // capture radius, which rejected otherwise valid frames after larger dithers.
 // The median of nearest-star offsets is robust against a minority of false pairs.
 std::vector<double> offsetX,offsetY;
 offsetX.reserve(sa.size()); offsetY.reserve(sa.size());
 constexpr double coarseRadius=96.0;
 for(const auto& aStar:sa){
  double best2=coarseRadius*coarseRadius; const Star* match=nullptr;
  for(const auto& bStar:sb){
   const double dx=bStar.x-aStar.x,dy=bStar.y-aStar.y;
   const double d2=dx*dx+dy*dy;
   if(d2<best2){best2=d2;match=&bStar;}
  }
  if(match){offsetX.push_back(match->x-aStar.x);offsetY.push_back(match->y-aStar.y);}
 }
 if(offsetX.size()<3)return e->NewDoubleArray(0);
 const double shiftX=medianValue(offsetX),shiftY=medianValue(offsetY);
 // Reciprocal nearest-neighbour matching around the estimated displacement
 // keeps crowded-field false matches out before the affine RANSAC stage.
 std::vector<int> nearestB(sa.size(),-1), nearestA(sb.size(),-1);
 std::vector<double> distB(sa.size(),144.0), distA(sb.size(),144.0);
 for(size_t i=0;i<sa.size();++i) for(size_t j=0;j<sb.size();++j){
  const double dx=(sb[j].x-sa[i].x)-shiftX,dy=(sb[j].y-sa[i].y)-shiftY;
  const double d2=dx*dx+dy*dy;
  if(d2<distB[i]){distB[i]=d2;nearestB[i]=(int)j;}
  if(d2<distA[j]){distA[j]=d2;nearestA[j]=(int)i;}
 }
 std::vector<Pair> pairs; pairs.reserve(std::min(sa.size(),sb.size()));
 for(size_t i=0;i<sa.size();++i){
  const int j=nearestB[i];
  if(j>=0 && nearestA[(size_t)j]==(int)i)
   pairs.push_back({sa[i].x,sa[i].y,sb[(size_t)j].x,sb[(size_t)j].y});
 }
 if(pairs.size()<3)return e->NewDoubleArray(0);
 double bestM[6]={1,0,0,0,1,0};std::vector<size_t> bestIn;const double tol=std::clamp((double)tolerance,0.5,8.0);
 // Deterministic RANSAC: spread triplets through the matched-star list.
 const size_t n=pairs.size();for(size_t k=0;k<std::min<size_t>(500,n*n);k++){
  size_t i=(k*17+1)%n,j=(k*31+n/3)%n,l=(k*47+2*n/3)%n;if(i==j||i==l||j==l)continue;
  std::vector<size_t> seed{i,j,l};double m[6];if(!fit(pairs,seed,m))continue;std::vector<size_t> in;
  for(size_t z=0;z<n;z++){auto&q=pairs[z];double x=m[0]*q.x+m[1]*q.y+m[2],y=m[3]*q.x+m[4]*q.y+m[5];if(std::hypot(x-q.u,y-q.v)<=tol)in.push_back(z);}
  if(in.size()>bestIn.size()){bestIn.swap(in);std::copy(m,m+6,bestM);}
 }
 if(bestIn.size()>=3)fit(pairs,bestIn,bestM);
 jdouble out[8]={bestM[0],bestM[1],bestM[2],bestM[3],bestM[4],bestM[5],(double)bestIn.size(),(double)pairs.size()};
 auto r=e->NewDoubleArray(8);if(r)e->SetDoubleArrayRegion(r,0,8,out);return r;
}
