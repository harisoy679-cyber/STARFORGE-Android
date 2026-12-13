#include "warp_rgb16.h"
#include <algorithm>
#include <cmath>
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
 auto cr=[](double q,double w[4]){double q2=q*q,q3=q2*q;w[0]=(-q3+2*q2-q)/2;w[1]=(3*q3-5*q2+2)/2;w[2]=(-3*q3+4*q2+q)/2;w[3]=(q3-q2)/2;};
 for(int y=0;y<oh;++y)for(int x=0;x<ow;++x){double rx=cx+x,ry=cy+y;
  double sx=t[0]*rx+t[1]*ry+t[2],sy=t[3]*rx+t[4]*ry+t[5];
  int x0=(int)std::floor(sx),y0=(int)std::floor(sy);double wx[4],wy[4];cr(sx-x0,wx);cr(sy-y0,wy);
  for(int c=0;c<3;++c){auto px=[&](int xx,int yy){xx=std::clamp(xx,0,W-1);yy=std::clamp(yy,0,H-1);return(double)src[(static_cast<std::size_t>(yy)*W+xx)*3+c];};
   double acc=0,mn=1e300,mx=-1e300;
   for(int j=0;j<4;++j)for(int i=0;i<4;++i)acc+=wy[j]*wx[i]*px(x0-1+i,y0-1+j);
   for(int j=1;j<=2;++j)for(int i=1;i<=2;++i){double v=px(x0-1+i,y0-1+j);mn=std::min(mn,v);mx=std::max(mx,v);}
   long expected=std::lround(std::clamp(acc,mn,mx)),got=out[(static_cast<std::size_t>(y)*ow+x)*3+c];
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
 {
  const int SW=200,SH=200;std::vector<std::uint16_t> st(static_cast<std::size_t>(SW)*SH*3,1000);
  for(int y=0;y<SH;++y)for(int x=0;x<SW;++x){double d=((x-100.0)*(x-100.0)+(y-100.0)*(y-100.0))/(2*1.5*1.5);
   for(int c=0;c<3;++c)st[(static_cast<std::size_t>(y)*SW+x)*3+c]=static_cast<std::uint16_t>(1000+40000*std::exp(-d));}
  writePpm("/tmp/warp_star.ppm",SW,SH,st);
  const double half[6]={1,0,0.5,0,1,0.5};
  CHECK(starforge::warpRgbPpm16File("/tmp/warp_star.ppm","/tmp/warp_star_out.ppm",half,20,20,150,150),"star warp");
  auto so=readPpm("/tmp/warp_star_out.ppm",w,h);
  unsigned lo=65535,hi=0;double flux=0,flux0=0;
  for(std::size_t i=0;i<so.size();i+=3){lo=std::min<unsigned>(lo,so[i]);hi=std::max<unsigned>(hi,so[i]);flux+=so[i]-1000.0;}
  for(int y=20;y<170;++y)for(int x=20;x<170;++x)flux0+=st[(static_cast<std::size_t>(y)*SW+x)*3]-1000.0;
  CHECK(lo>=1000,"no dark ringing");
  CHECK(hi<=41000,"no bright overshoot");
  CHECK(std::fabs(flux/flux0-1.0)<0.03,"star flux preserved");
 }
 std::puts("PASS: bicubic warp, stellar flux, rotation, identity, bounds and errors");return 0;
}
