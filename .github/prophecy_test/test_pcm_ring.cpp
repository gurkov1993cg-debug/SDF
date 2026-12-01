// SPDX-License-Identifier: BSD-3-Clause
#include "silveton_pcm_ring.h"
#include <cassert>
#include <iostream>
int main(){
    SilvetonPcmRing r;
    int16_t a[]={1,-2,3,-4,-32768,32767,11,-12},b[8]{};
    assert(r.pull(b,4)==0);
    r.open();r.push(a,4);assert(r.pull(b,2)==2&&b[0]==1&&b[3]==-4);
    auto s=r.stats();assert(s[0]==4&&s[1]==32768&&s[3]==2&&s[4]==1);
    assert(r.pull(b,4)==2&&b[0]==-32768&&b[3]==-12);
    std::array<int16_t,10000> big{};
    for(int i=0;i<5000;i++){big[i*2]=i;big[i*2+1]=-i;}
    r.push(big.data(),5000);s=r.stats();assert(s[0]==5004&&s[2]==904&&s[3]==4096);
    assert(r.pull(b,2)==2&&b[0]==904&&b[1]==-904&&b[2]==905);
    r.clear();assert(r.pull(b,4)==0);r.close();r.push(a,4);assert(r.pull(b,4)==0);
    std::cout<<"PCM ring stereo, overflow, peak, close PASS\n";
}
