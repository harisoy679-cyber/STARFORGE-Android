#include "stacking_engine16.h"
#include "calibration_math16.h"
#include <array>
#include <cassert>
#include <cstdint>
#include <iostream>
#include <random>
#include <vector>
int main() {
 std::vector<std::vector<std::uint16_t>> frames={{1000,2000,3000},{1000,2000,3000},{1000,2000,3000},{1000,2000,3000},{5000,6000,7000}};
 std::vector<const std::uint16_t*> p; for(const auto& f:frames)p.push_back(f.data());
 std::uint16_t out[3]{};
 assert(starforge::stackRgbFrames16(p,1,0,out)); assert(out[0]==1800&&out[1]==2800&&out[2]==3800);
 assert(starforge::stackRgbFrames16(p,1,1,out)); assert(out[0]==1000&&out[1]==2000&&out[2]==3000);
 assert(starforge::stackRgbFrames16(p,1,2,out)); assert(out[0]==1000&&out[1]==2000&&out[2]==3000);
 std::vector<std::vector<std::uint16_t>> even={{10,20,30},{11,21,31},{12,22,32},{13,23,33}};
 p.clear(); for(const auto& f:even)p.push_back(f.data());
 assert(starforge::stackRgbFrames16(p,1,1,out)); assert(out[0]==12&&out[1]==22&&out[2]==32);
 std::vector<std::vector<std::uint16_t>> hot={{65535,400,900},{1234,400,900},{1234,400,900},{1234,400,900},{1234,400,900}};
 p.clear(); for(const auto& f:hot)p.push_back(f.data());
 assert(starforge::stackRgbFrames16(p,1,2,out)); assert(out[0]==1234&&out[1]==400&&out[2]==900);
 assert(!starforge::stackRgbFrames16(p,1,-1,out)); assert(!starforge::stackRgbFrames16(p,1,3,out));
 assert(!starforge::stackRgbFrames16(p,0,0,out)); assert(!starforge::stackRgbFrames16(p,1,0,nullptr));
 std::vector<const std::uint16_t*> nulls={nullptr,nullptr}; assert(!starforge::stackRgbFrames16(nulls,1,0,out));
 std::vector<const std::uint16_t*> one={hot.front().data()}; assert(!starforge::stackRgbFrames16(one,1,0,out));
 constexpr std::size_t pixels=4096,count=17; std::mt19937 rng(20261212); std::uniform_int_distribution<int> dist(0,65535);
 std::vector<std::vector<std::uint16_t>> randomFrames(count,std::vector<std::uint16_t>(pixels*3)); p.clear();
 for(auto& f:randomFrames){for(auto& v:f)v=static_cast<std::uint16_t>(dist(rng));p.push_back(f.data());}
 std::vector<std::uint16_t> randomOut(pixels*3); assert(starforge::stackRgbFrames16(p,pixels,2,randomOut.data()));
 std::array<std::uint64_t,65536> hist{};
 double flatMedian=0.0;
 hist[10]=1; hist[20]=1; hist[30]=1;
 assert(starforge::medianFromHistogram16(hist,3,flatMedian) && flatMedian==20.0);
 hist.fill(0); hist[10]=1; hist[20]=1;
 assert(starforge::medianFromHistogram16(hist,2,flatMedian) && flatMedian==15.0);
 hist.fill(0);
 assert(!starforge::medianFromHistogram16(hist,0,flatMedian));
 hist[10]=1;
 assert(!starforge::medianFromHistogram16(hist,2,flatMedian));
 std::cout<<"PASS: Average, Median, Sigma Clipping, outlier rejection, even median, flat normalization histogram, full-range stress and invalid-input checks\n";
}
