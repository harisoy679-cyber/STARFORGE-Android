#include "warp_rgb16.h"
#include <cstdio>
#include <fstream>
#include <vector>
#define CHECK(c,m) do{if(!(c)){std::fprintf(stderr,"FAIL: %s\n",m);return 1;}}while(0)
static void writePpm(const char* p,int w,int h,const std::vector<std::uint16_t>& a){
 std::ofstream f(p,std::ios::binary);f<<"P6\n"<<w<<" "<<h<<"\n65535\n";
 for(auto v:a){f.put(static_cast<char>(v>>8));f.put(static_cast<char>(v&255));}}
static std::vector<std::uint16_t> readPpm(const char* p,int& w,int& h){
 std::ifstream f(p,std::ios::binary);std::string m,v;f>>m>>w>>h>>v;f.get();
 std::vector<std::uint16_t>a(static_cast<std::size_t>(w)*h*3);
 for(auto& x:a){int hi=f.get(),lo=f.get();x=static_cast<std::uint16_t>((hi<<8)|lo);}return a;}
int main(){
 const int W=1500,H=1000;std::vector<std::uint16_t> src(static_cast<std::size_t>(W)*H*3);
 std::uint32_t seed=12345;for(auto& v:src){seed=seed*1664525u+1013904223u;v=static_cast<std::uint16_t>(seed>>16);}
 writePpm("/tmp/warp_src.ppm",W,H,src);
 const double a=1.5*3.14159265358979323846/180.0;
 const double t[6]={std::cos(a),-std::sin(a),40.0+W*.5*(1-std::cos(a))+H*.5*std::sin(a),
 std::sin(a),std::cos(a),-10.0+H*.5*(1-std::cos(a))-W*.5*std::sin(a)};
 const int cx=60,cy=60,ow=1300,oh=850;
 CHECK(starforge::warpRgbPpm16File("/tmp/warp_src.ppm","/tmp/warp_out.ppm",t,cx,cy,ow,oh),"rotated warp");
 int w=0,h=0;auto out=readPpm("/tmp/warp_out.ppm",w,h);CHECK(w==ow&&h==oh,"output dimensions");
 for(int y=0;y<oh;++y)for(int x=0;x<ow;++x){double rx=cx+x,ry=cy+y;
  double sx=t[0]*rx+t[1]*ry+t[2],sy=t[3]*rx+t[4]*ry+t[5];
  int x0=(int)std::floor(sx),y0=(int)std::floor(sy);double fx=sx-x0,fy=sy-y0;
  for(int c=0;c<3;++c){auto px=[&](int xx,int yy){return(double)src[(static_cast<std::size_t>(yy)*W+xx)*3+c];};
   double top=px(x0,y0)*(1-fx)+px(x0+1,y0)*fx,bot=px(x0,y0+1)*(1-fx)+px(x0+1,y0+1)*fx;
   long expected=std::lround(top*(1-fy)+bot*fy),got=out[(static_cast<std::size_t>(y)*ow+x)*3+c];
   if(expected!=got){std::fprintf(stderr,"pixel mismatch %d,%d,%d\n",x,y,c);return 1;}}}
 const double id[6]={1,0,0,0,1,0};
 CHECK(starforge::warpRgbPpm16File("/tmp/warp_src.ppm","/tmp/warp_id.ppm",id,10,20,100,80),"identity warp");
 auto same=readPpm("/tmp/warp_id.ppm",w,h);
 for(int y=0;y<80;++y)for(int x=0;x<100;++x)for(int c=0;c<3;++c)
  CHECK(same[(static_cast<std::size_t>(y)*100+x)*3+c]==src[(static_cast<std::size_t>(y+20)*W+x+10)*3+c],"identity pixel");
 const double shift[6]={1,0,500,0,1,0};
 CHECK(!starforge::warpRgbPpm16File("/tmp/warp_src.ppm","/tmp/warp_bad.ppm",shift,0,0,1200,500),"out of bounds");
 CHECK(!std::ifstream("/tmp/warp_bad.ppm").good(),"partial file cleanup");
 CHECK(!starforge::warpRgbPpm16File("/tmp/missing.ppm","/tmp/warp_x.ppm",id,0,0,100,100),"missing source");
 std::puts("PASS: affine warp rotation, identity crop, bounds and error handling");return 0;
}
