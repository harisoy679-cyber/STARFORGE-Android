#include "stacking_engine16.h"
#include "calibration_math16.h"
#include "hot_pixel_correction.h"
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
 assert(starforge::stackRgbFrames16(p,1,3,out)); assert(out[0]==1800&&out[1]==2800&&out[2]==3800);
 std::vector<std::vector<std::uint16_t>> even={{10,20,30},{11,21,31},{12,22,32},{13,23,33}};
 p.clear(); for(const auto& f:even)p.push_back(f.data());
 assert(starforge::stackRgbFrames16(p,1,1,out)); assert(out[0]==12&&out[1]==22&&out[2]==32);
 std::vector<std::vector<std::uint16_t>> hot={{65535,400,900},{1234,400,900},{1234,400,900},{1234,400,900},{1234,400,900}};
 p.clear(); for(const auto& f:hot)p.push_back(f.data());
 assert(starforge::stackRgbFrames16(p,1,2,out)); assert(out[0]==1234&&out[1]==400&&out[2]==900);
 assert(!starforge::stackRgbFrames16(p,1,-1,out));
 assert(!starforge::stackRgbFrames16(p,1,5,out));
 assert(!starforge::stackRgbFrames16(p,0,0,out)); assert(!starforge::stackRgbFrames16(p,1,0,nullptr));
 std::vector<const std::uint16_t*> nulls={nullptr,nullptr}; assert(!starforge::stackRgbFrames16(nulls,1,0,out));
 std::vector<const std::uint16_t*> one={hot.front().data()}; assert(!starforge::stackRgbFrames16(one,1,0,out));
 // A 2.5-sigma MAD cutoff must reject a cosmic-ray-like spike without
 // over-clipping the normal low-level variation around the sky signal.
 std::vector<std::vector<std::uint16_t>> noisy(11, std::vector<std::uint16_t>(3));
 const std::uint16_t levels[10]={1000,1010,990,1005,995,1000,1015,985,1002,998};
 for(std::size_t i=0;i<10;i++) noisy[i]={levels[i],levels[i],levels[i]};
 noisy[10]={30000,30000,30000};
 p.clear(); for(const auto& f:noisy)p.push_back(f.data());
 assert(starforge::stackRgbFrames16(p,1,2,out));
 assert(out[0]>=990 && out[0]<=1010 && out[1]==out[0] && out[2]==out[0]);
 assert(starforge::stackRgbFrames16(p,1,3,out));
 assert(out[0]>=990 && out[0]<=1010 && out[1]==out[0] && out[2]==out[0]);
 assert(starforge::stackRgbFrames16(p,1,4,out));
 assert(out[0]>=990 && out[0]<=1010 && out[1]==out[0] && out[2]==out[0]);
 // When quantized data produces MAD=0, retain nearby 2-DN signal values
 // instead of collapsing every sample to the exact modal value.
 std::vector<std::vector<std::uint16_t>> quantized;
 for(int i=0;i<5;i++) quantized.push_back({100,100,100});
 for(int i=0;i<3;i++) quantized.push_back({102,102,102});
 quantized.push_back({50000,50000,50000});
 p.clear(); for(const auto& f:quantized)p.push_back(f.data());
 assert(starforge::stackRgbFrames16(p,1,2,out));
 assert(out[0]==101 && out[1]==101 && out[2]==101);
 constexpr std::size_t pixels=4096,count=17; std::mt19937 rng(20261212); std::uniform_int_distribution<int> dist(0,65535);
 std::vector<std::vector<std::uint16_t>> randomFrames(count,std::vector<std::uint16_t>(pixels*3)); p.clear();
 for(auto& f:randomFrames){for(auto& v:f)v=static_cast<std::uint16_t>(dist(rng));p.push_back(f.data());}
 std::vector<std::uint16_t> randomOut(pixels*3); assert(starforge::stackRgbFrames16(p,pixels,2,randomOut.data()));
 // Stress the robust integrators with the same 100-frame count that
 // exposed the Android failure. Large enough to exercise parallel pixel workers.
 constexpr std::size_t stressPixels=32768, stressFrames=100;
 std::vector<std::vector<std::uint16_t>> hundred(stressFrames,
     std::vector<std::uint16_t>(stressPixels*3));
 p.clear();
 for(std::size_t f=0;f<stressFrames;++f) {
   for(std::size_t i=0;i<stressPixels*3;++i) {
     const std::uint16_t base=static_cast<std::uint16_t>(1200+(f%5));
     hundred[f][i]=(f==stressFrames-1 && (i%3)==0)?50000:base;
   }
   p.push_back(hundred[f].data());
 }
 std::vector<std::uint16_t> hundredOut(stressPixels*3);
 for(int mode=1;mode<=4;++mode) {
   assert(starforge::stackRgbFrames16(p,stressPixels,mode,hundredOut.data()));
   for(std::size_t i=0;i<hundredOut.size();++i) {
     assert(hundredOut[i]>=1190 && hundredOut[i]<=1210);
   }
 }
 // Exercise the native robust integrators at the requested 1,000-frame scale.
 // A compact synthetic image keeps CI runtime bounded while validating frame-count
 // allocation, sample collection, outlier rejection and all four robust modes.
 constexpr std::size_t thousandPixels=2048, thousandFrames=1000;
 std::vector<std::vector<std::uint16_t>> thousand(thousandFrames,
     std::vector<std::uint16_t>(thousandPixels*3));
 p.clear();
 for(std::size_t f=0;f<thousandFrames;++f) {
   for(std::size_t i=0;i<thousandPixels*3;++i) {
     const std::uint16_t base=static_cast<std::uint16_t>(1200+(f%5));
     thousand[f][i]=(f==thousandFrames-1 && (i%3)==0)?50000:base;
   }
   p.push_back(thousand[f].data());
 }
 std::vector<std::uint16_t> thousandOut(thousandPixels*3);
 for(int mode=1;mode<=4;++mode) {
   assert(starforge::stackRgbFrames16(p,thousandPixels,mode,thousandOut.data()));
   for(std::size_t i=0;i<thousandOut.size();++i)
     assert(thousandOut[i]>=1190 && thousandOut[i]<=1210);
 }
 // Minimum release target: all native integration modes must accept 2,000 LIGHT frames.
 // Keep the synthetic field compact so CI verifies frame-count scalability without
 // allocating a full-resolution 2,000-frame image set.
 constexpr std::size_t twoKPixels=512, twoKFrames=2000;
 std::vector<std::vector<std::uint16_t>> twoK(twoKFrames,
     std::vector<std::uint16_t>(twoKPixels*3));
 p.clear(); p.reserve(twoKFrames);
 for(std::size_t frame=0;frame<twoKFrames;++frame) {
   for(std::size_t i=0;i<twoKPixels*3;++i) {
     const std::uint16_t sky=static_cast<std::uint16_t>(1200+(frame%5));
     twoK[frame][i]=(frame==twoKFrames-1 && (i%3)==0)?50000:sky;
   }
   p.push_back(twoK[frame].data());
 }
 std::vector<std::uint16_t> twoKOut(twoKPixels*3);
 for(int mode=0;mode<=4;++mode) {
   assert(starforge::stackRgbFrames16(p,twoKPixels,mode,twoKOut.data()));
   for(std::size_t i=0;i<twoKOut.size();++i) {
     if(mode==0) assert(twoKOut[i]>=1200 && twoKOut[i]<=1300);
     else assert(twoKOut[i]>=1198 && twoKOut[i]<=1204);
   }
 }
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

 // A moving satellite/aircraft trail should be rejected per pixel after registration:
 // each pixel is contaminated in only one of nine frames, while the sky signal stays faint.
 constexpr std::size_t trailPixels=64, trailFrames=9;
 std::vector<std::vector<std::uint16_t>> trailStack(trailFrames,
     std::vector<std::uint16_t>(trailPixels*3,1000));
 for(std::size_t frame=0;frame<trailFrames;++frame) {
   const std::size_t trailPixel=frame*7;
   for(std::size_t channel=0;channel<3;++channel)
     trailStack[frame][trailPixel*3+channel]=45000;
 }
 p.clear(); for(const auto& f:trailStack)p.push_back(f.data());
 std::vector<std::uint16_t> trailOut(trailPixels*3);
 assert(starforge::stackRgbFrames16(p,trailPixels,4,trailOut.data()));
 for(std::size_t pixel=0;pixel<trailPixels;++pixel)
   for(std::size_t channel=0;channel<3;++channel)
     assert(trailOut[pixel*3+channel]==1000);
 // Masked integration must ignore invalid warp borders, not average them as black.
 std::vector<std::vector<std::uint16_t>> maskedFrames={
   {1000,2000,3000, 4000,5000,6000},
   {3000,4000,5000, 6000,7000,8000},
   {50000,50000,50000, 8000,9000,10000}
 };
 std::vector<std::uint8_t> m0={255,0},m1={255,255},m2={0,255};
 std::vector<const std::uint16_t*> mp; for(const auto& f:maskedFrames)mp.push_back(f.data());
 std::vector<const std::uint8_t*> masks={m0.data(),m1.data(),m2.data()};
 std::uint16_t maskedOut[6]{};
 assert(starforge::stackRgbFrames16Masked(mp,masks,2,0,maskedOut));
 assert(maskedOut[0]==2000 && maskedOut[1]==3000 && maskedOut[2]==4000);
 assert(maskedOut[3]==7000 && maskedOut[4]==8000 && maskedOut[5]==9000);
 assert(starforge::stackRgbFrames16Masked(mp,masks,2,1,maskedOut));
 assert(maskedOut[0]==2000 && maskedOut[3]==7000);
 assert(!starforge::stackRgbFrames16Masked(mp,masks,2,5,maskedOut));
 assert(!starforge::stackRgbFrames16Masked(mp,masks,2,0,nullptr));
 std::vector<const std::uint8_t*> shortMasks={m0.data()};
 assert(!starforge::stackRgbFrames16Masked(mp,shortMasks,2,0,maskedOut));
 // Pixels with no valid contributing frame must be deterministic black.
 std::vector<std::uint8_t> invalid0={0,0},invalid1={0,0},invalid2={0,0};
 std::vector<const std::uint8_t*> noCoverage={invalid0.data(),invalid1.data(),invalid2.data()};
 assert(starforge::stackRgbFrames16Masked(mp,noCoverage,2,0,maskedOut));
 for (const auto value : maskedOut) assert(value == 0);
 std::cout<<"PASS: Average, Median, MAD Sigma Clipping, Kappa-Sigma and Median Kappa-Sigma Clipping, outlier rejection, even median, flat normalization histogram, 100-frame, 1,000-frame and 2,000-frame all-mode stress, full-range and invalid-input checks\n";
}

 // Faint registered-star signal in a three-frame set must be integrated,
 // not discarded by a zero-MAD rejection decision.
 std::vector<std::vector<std::uint16_t>> faintThree={
   {100,100,100},{100,100,100},{112,112,112}
 };
 p.clear(); for(const auto& f:faintThree)p.push_back(f.data());
 for(int mode : {2,4}) {
   assert(starforge::stackRgbFrames16(p,1,mode,out));
   assert(out[0]==104 && out[1]==104 && out[2]==104);
 }
 // Quantized background plus low-level registered star variation: a
 // zero-MAD population must not collapse the faint signal to the mode.
 std::vector<std::vector<std::uint16_t>> faintFive={
   {100,100,100},{100,100,100},{108,108,108},{112,112,112},{100,100,100}
 };
 p.clear(); for(const auto& f:faintFive)p.push_back(f.data());
 for(int mode : {2,4}) {
   assert(starforge::stackRgbFrames16(p,1,mode,out));
   assert(out[0]>=101 && out[0]<=104);
 }

 // Sensor-domain defect correction: remove an isolated hot photosite,
 // but retain a spatially supported star-like signal.
 {
   constexpr std::size_t w=13, h=13;
   std::vector<std::uint16_t> mosaic(w*h,100);
   mosaic[6*w+6]=1000;
   // A compact PSF footprint on the same CFA phase has neighbour support.
   for(std::size_t y : {4U,6U,8U})
     for(std::size_t x : {4U,6U,8U})
       mosaic[y*w+x]=500;
   const std::size_t repaired=starforge::correctIsolatedBayerHotPixels(mosaic.data(),w,h);
   assert(repaired>=1);
   assert(mosaic[6*w+6]==500); // overwritten by the supported star cluster
   assert(starforge::correctIsolatedBayerHotPixels(nullptr,w,h)==0);
 }
