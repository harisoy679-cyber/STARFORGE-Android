#include "affine_fit.h"
#include <cassert>
#include <cmath>
#include <iostream>
#include <numeric>
#include <vector>
int main() {
    using starforge::registration::Pair;
    using starforge::registration::fitAffine;
    constexpr double a=0.9992,b=-0.0180,tx=735.25,c=0.0180,d=0.9992,ty=-412.75;
    std::vector<Pair> pairs;
    for(int y=0;y<8;++y) for(int x=0;x<10;++x) {
        const double px=18000.0+x*721.0,py=9000.0+y*683.0;
        pairs.push_back({px,py,a*px+b*py+tx,c*px+d*py+ty});
    }
    std::vector<std::size_t> indices(pairs.size());
    std::iota(indices.begin(),indices.end(),0);
    double transform[6]{};
    assert(fitAffine(pairs,indices,transform));
    const double expected[6]={a,b,tx,c,d,ty};
    for(int i=0;i<6;++i) assert(std::abs(transform[i]-expected[i])<1e-8);
    double squaredError=0.0;
    for(const Pair& p:pairs) {
        const double dx=transform[0]*p.x+transform[1]*p.y+transform[2]-p.u;
        const double dy=transform[3]*p.x+transform[4]*p.y+transform[5]-p.v;
        squaredError+=dx*dx+dy*dy;
    }
    assert(std::sqrt(squaredError/pairs.size())<1e-7);
    std::vector<Pair> triangle={{10000,10000,10003,9994},{20000,10000,20003,9994},{10000,20000,10003,19994}};
    assert(fitAffine(triangle,{0,1,2},transform));
    assert(std::abs(transform[0]-1.0)<1e-10 && std::abs(transform[4]-1.0)<1e-10);
    assert(std::abs(transform[2]-3.0)<1e-8 && std::abs(transform[5]+6.0)<1e-8);
    std::vector<Pair> collinear={{0,0,1,1},{10,10,11,11},{20,20,21,21},{30,30,31,31}};
    assert(!fitAffine(collinear,{0,1,2,3},transform));
    assert(!fitAffine(triangle,{0,1},transform));
    assert(!fitAffine(triangle,{0,1,99},transform));
    std::cout<<"PASS: affine fit full-frame coordinates, rotation/scale, translation, degenerate and invalid inputs\n";
}
