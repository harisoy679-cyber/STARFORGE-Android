#ifndef STARFORGE_AFFINE_FIT_H
#define STARFORGE_AFFINE_FIT_H
#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <vector>
namespace starforge::registration {
struct Pair { double x, y, u, v; };
inline bool solve3(double a[3][4], double out[3]) {
    for (int column=0; column<3; ++column) {
        int pivot=column;
        for (int row=column+1; row<3; ++row)
            if (std::abs(a[row][column])>std::abs(a[pivot][column])) pivot=row;
        if (!std::isfinite(a[pivot][column]) || std::abs(a[pivot][column])<1e-12) return false;
        for (int k=column; k<4; ++k) std::swap(a[column][k],a[pivot][k]);
        const double divisor=a[column][column];
        for (int k=column; k<4; ++k) a[column][k]/=divisor;
        for (int row=0; row<3; ++row) if (row!=column) {
            const double factor=a[row][column];
            for (int k=column; k<4; ++k) a[row][k]-=factor*a[column][k];
        }
    }
    for (int i=0; i<3; ++i) { out[i]=a[i][3]; if(!std::isfinite(out[i])) return false; }
    return true;
}
inline bool fitAffine(const std::vector<Pair>& pairs,
                      const std::vector<std::size_t>& indices,
                      double transform[6]) {
    if(indices.size()<3) return false;
    double centerX=0.0,centerY=0.0;
    for(const std::size_t index:indices) {
        if(index>=pairs.size()) return false;
        centerX+=pairs[index].x; centerY+=pairs[index].y;
    }
    centerX/=static_cast<double>(indices.size());
    centerY/=static_cast<double>(indices.size());
    double normal[3][4]{};
    for(const std::size_t index:indices) {
        const Pair& p=pairs[index];
        const double row[3]={p.x-centerX,p.y-centerY,1.0};
        for(int i=0;i<3;++i) {
            for(int j=0;j<3;++j) normal[i][j]+=row[i]*row[j];
            normal[i][3]+=row[i]*p.u;
        }
    }
    double matrix[3][4],solution[3];
    std::copy(&normal[0][0],&normal[0][0]+12,&matrix[0][0]);
    if(!solve3(matrix,solution)) return false;
    const double a=solution[0],b=solution[1];
    const double tx=solution[2]-a*centerX-b*centerY;
    for(int i=0;i<3;++i) {
        for(int j=0;j<3;++j) matrix[i][j]=normal[i][j];
        matrix[i][3]=0.0;
    }
    for(const std::size_t index:indices) {
        const Pair& p=pairs[index];
        const double row[3]={p.x-centerX,p.y-centerY,1.0};
        for(int i=0;i<3;++i) matrix[i][3]+=row[i]*p.v;
    }
    if(!solve3(matrix,solution)) return false;
    const double c=solution[0],d=solution[1];
    const double ty=solution[2]-c*centerX-d*centerY;
    const std::array<double,6> result={a,b,tx,c,d,ty};
    for(const double value:result) if(!std::isfinite(value)) return false;
    std::copy(result.begin(),result.end(),transform);
    return true;
}
}
#endif
