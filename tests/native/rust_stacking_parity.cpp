// Differential test: retained C++ implementation vs Rust-backed public API.
#include "stacking_engine16.h"
#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <random>
#include <vector>
namespace starforge_legacy {
bool stackRgbFrames16(const std::vector<const std::uint16_t*>&,std::size_t,int,std::uint16_t*);
bool stackRgbFrames16Masked(const std::vector<const std::uint16_t*>&,const std::vector<const std::uint8_t*>&,std::size_t,int,std::uint16_t*);
}
int main(){
 std::mt19937 rng(20261214);long checks=0,bad=0;
 for(std::size_t nf:{2u,3u,4u,5u,8u,11u,30u,101u})
 for(std::size_t pixels:{7u,1000u,40000u}){
  std::vector<std::vector<std::uint16_t>> frames(nf,std::vector<std::uint16_t>(pixels*3));
  std::vector<std::vector<std::uint8_t>> masks(nf,std::vector<std::uint8_t>(pixels));
  std::normal_distribution<double> noise(0,40);std::uniform_int_distribution<int> any(0,65535),coin(0,99);
  for(std::size_t f=0;f<nf;++f){for(auto& v:frames[f]){int x=3000+(int)(rng()%977)+(int)noise(rng);int r=coin(rng);if(r==0)x=any(rng);else if(r==1)x=3000;v=(std::uint16_t)std::clamp(x,0,65535);}for(auto& m:masks[f])m=coin(rng)<20?0:255;}
  std::vector<const std::uint16_t*> fp;std::vector<const std::uint8_t*> mp;
  for(auto& f:frames) fp.push_back(f.data());
  for(auto& m:masks) mp.push_back(m.data());
  for(int method=0;method<=4;++method){
   std::vector<std::uint16_t> old(pixels*3),rust(pixels*3);
   bool a=starforge_legacy::stackRgbFrames16(fp,pixels,method,old.data());
   bool b=starforge::stackRgbFrames16(fp,pixels,method,rust.data());
   ++checks;if(!a||!b||old!=rust){++bad;std::printf("unmasked mismatch frames=%zu pixels=%zu method=%d\n",nf,pixels,method);}
   a=starforge_legacy::stackRgbFrames16Masked(fp,mp,pixels,method,old.data());
   b=starforge::stackRgbFrames16Masked(fp,mp,pixels,method,rust.data());
   ++checks;if(!a||!b||old!=rust){++bad;std::printf("masked mismatch frames=%zu pixels=%zu method=%d\n",nf,pixels,method);}
  }
 }
 std::printf("C++/Rust parity: %ld comparisons, %ld mismatches\n",checks,bad);return bad?1:0;
}
