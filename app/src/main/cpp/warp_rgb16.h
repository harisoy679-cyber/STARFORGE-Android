#ifndef STARFORGE_WARP_RGB16_H
#define STARFORGE_WARP_RGB16_H
#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <fstream>
#include <limits>
#include <string>
#include <thread>
#include <vector>
namespace starforge {
inline bool warpRgbPpm16File(const std::string& inputPath,const std::string& outputPath,
 const double t[6],int cropX,int cropY,int outputWidth,int outputHeight) {
 if(outputWidth<16||outputHeight<16||cropX<0||cropY<0)return false;
 for(int i=0;i<6;++i)if(!std::isfinite(t[i]))return false;
 std::ifstream in(inputPath,std::ios::binary);if(!in)return false;
 auto token=[&](std::string& v)->bool{v.clear();char c;
  while(in.get(c)){if(c=='#'){in.ignore(std::numeric_limits<std::streamsize>::max(),'\n');continue;}
   if(c==' '||c=='\n'||c=='\r'||c=='\t') continue;
    v.push_back(c);
    break;
   }
  while(in.get(c)){if(c==' '||c=='\n'||c=='\r'||c=='\t'){if(c=='\r'&&in.peek()=='\n')in.get();return true;}v.push_back(c);}
  return !v.empty();};
 std::string v;long width=0,height=0;
 try {
   if (!token(v) || v != "P6" || !token(v)) return false;
   width = std::stol(v);
   if (!token(v)) return false;
   height = std::stol(v);
   if (!token(v) || v != "65535") return false;
  } catch (...) { return false; }
 if(width<2||height<2||width>100000||height>100000)return false;
 const std::streamoff offset=static_cast<std::streamoff>(in.tellg());if(offset<0)return false;
 const std::size_t rowBytes=static_cast<std::size_t>(width)*6U;
 const double maxX=static_cast<double>(width)-1.0,maxY=static_cast<double>(height)-1.0;
 auto mapX=[&](double x,double y){return t[0]*x+t[1]*y+t[2];};
 auto mapY=[&](double x,double y){return t[3]*x+t[4]*y+t[5];};
 const double xs[2]={static_cast<double>(cropX),static_cast<double>(cropX+outputWidth-1)};
 const double ys[2]={static_cast<double>(cropY),static_cast<double>(cropY+outputHeight-1)};
 for(int i=0;i<2;++i)for(int j=0;j<2;++j){double sx=mapX(xs[i],ys[j]),sy=mapY(xs[i],ys[j]);
  if(!(sx>=0&&sy>=0&&sx<maxX&&sy<maxY))return false;}
 std::ofstream out(outputPath,std::ios::binary|std::ios::trunc);if(!out)return false;
 auto fail=[&](){out.close();std::remove(outputPath.c_str());return false;};
 out<<"P6\n"<<outputWidth<<" "<<outputHeight<<"\n65535\n";
 unsigned int hc=std::thread::hardware_concurrency();
 std::size_t workers=std::max<std::size_t>(1,std::min<unsigned int>(hc?hc:2U,4U));
 constexpr int bandRows=128;
 std::vector<unsigned char> source,band(static_cast<std::size_t>(outputWidth)*6U*bandRows);
 for(int by=0;by<outputHeight;by+=bandRows){
  int rows=std::min(bandRows,outputHeight-by);
  double ry0=static_cast<double>(cropY+by),ry1=static_cast<double>(cropY+by+rows-1);
  double lo=std::numeric_limits<double>::max(),hi=-lo;
  for(int i=0;i<2;++i)for(double ry:{ry0,ry1}){double sy=mapY(xs[i],ry);lo=std::min(lo,sy);hi=std::max(hi,sy);}
  long first=std::clamp<long>(static_cast<long>(std::floor(lo))-1,0,height-1);
  long last=std::clamp<long>(static_cast<long>(std::floor(hi))+2,0,height-1);
  std::size_t count=static_cast<std::size_t>(last-first+1);
  source.resize(count*rowBytes);in.clear();
  in.seekg(offset+static_cast<std::streamoff>(first)*static_cast<std::streamoff>(rowBytes),std::ios::beg);
  if(!in.read(reinterpret_cast<char*>(source.data()),static_cast<std::streamsize>(source.size())))return fail();
  auto sample=[&](long y,long x,int c)->double{
   y=std::clamp<long>(y,first,last);x=std::clamp<long>(x,0,width-1);
   const unsigned char* p=source.data()+
   static_cast<std::size_t>(y-first)*rowBytes+static_cast<std::size_t>(x)*6U+static_cast<std::size_t>(c)*2U;
   return static_cast<double>((static_cast<unsigned>(p[0])<<8)|p[1]);};
  auto weights=[](double t,double w[4]){const double t2=t*t,t3=t2*t;
   w[0]=(-t3+2.0*t2-t)*0.5;w[1]=(3.0*t3-5.0*t2+2.0)*0.5;
   w[2]=(-3.0*t3+4.0*t2+t)*0.5;w[3]=(t3-t2)*0.5;};
  // The affine map is linear. Step source coordinates across each output
  // row instead of evaluating four multiplications for every output pixel.
  // The vertical cubic weights are constant for the whole row, so compute
  // them once. This hot loop runs for every pixel of every LIGHT frame.
  auto render=[&](int begin,int end){for(int y=begin;y<end;++y){
   unsigned char* dst=band.data()+static_cast<std::size_t>(y)*static_cast<std::size_t>(outputWidth)*6U;
   const double ry=static_cast<double>(cropY+by+y);
   double sx=t[0]*static_cast<double>(cropX)+t[1]*ry+t[2];
   double sy=t[3]*static_cast<double>(cropX)+t[4]*ry+t[5];
   for(int x=0;x<outputWidth;++x){
    const double px=std::clamp(sx,0.0,maxX-1e-6);
    const double py=std::clamp(sy,0.0,maxY-1e-6);
    const long x0=static_cast<long>(std::floor(px));
    const long y0=static_cast<long>(std::floor(py));
    double wx[4],wy[4];
    weights(px-static_cast<double>(x0),wx);
    weights(py-static_cast<double>(y0),wy);
    for(int c=0;c<3;++c){
     double rows4[4];
     double mn=1e300,mx=-1e300;
     for(int j=0;j<4;++j){
      const long sourceY=y0-1+j;
      double horizontal=0.0;
      for(int i=0;i<4;++i){
       const long sourceX=x0-1+i;
       const double value=sample(sourceY,sourceX,c);
       horizontal+=wx[i]*value;
       if((i==1||i==2)&&(j==1||j==2)){
        mn=std::min(mn,value);mx=std::max(mx,value);
       }
      }
      rows4[j]=horizontal;
     }
     double acc=0.0;
     for(int j=0;j<4;++j)acc+=wy[j]*rows4[j];
     const long value=std::clamp<long>(std::lround(std::clamp(acc,mn,mx)),0L,65535L);
     unsigned char* q=dst+static_cast<std::size_t>(x)*6U+static_cast<std::size_t>(c)*2U;
     q[0]=static_cast<unsigned char>(value>>8);q[1]=static_cast<unsigned char>(value&255);
    }
    sx+=t[0];
    sy+=t[3];
   }
  }};
  if(workers<=1||rows<8)render(0,rows);else{
   std::vector<std::thread> pool;int chunk=(rows+static_cast<int>(workers)-1)/static_cast<int>(workers);
   for(std::size_t w=0;w<workers;++w){int begin=static_cast<int>(w)*chunk,end=std::min(rows,begin+chunk);
    if (begin >= end) break;
    pool.emplace_back(render, begin, end);}
   for(auto& th:pool)th.join();}
  out.write(reinterpret_cast<const char*>(band.data()),static_cast<std::streamsize>(static_cast<std::size_t>(rows)*static_cast<std::size_t>(outputWidth)*6U));
  if(!out)return fail();
 }
 out.close();if(!out){std::remove(outputPath.c_str());return false;}return true;
}
}
#endif
