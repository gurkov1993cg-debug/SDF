// SPDX-License-Identifier: BSD-3-Clause
#pragma once
#include <array>
#include <algorithm>
#include <cstdint>
#include <cstddef>
#include <mutex>
class SilvetonPcmRing {
    static constexpr std::size_t capacity=4096;
    std::array<int16_t,capacity*2> data{};
    std::mutex mutex;
    std::size_t readFrame=0,count=0;
    uint64_t generated=0,dropped=0;
    int peak=0;
    bool opened=false;
public:
    void open(){std::lock_guard<std::mutex> l(mutex);readFrame=count=0;generated=dropped=0;peak=0;opened=true;}
    void close(){std::lock_guard<std::mutex> l(mutex);readFrame=count=0;opened=false;}
    void clear(){std::lock_guard<std::mutex> l(mutex);readFrame=count=0;}
    void push(const int16_t *src,std::size_t frames){
        if(!src||!frames)return;
        std::lock_guard<std::mutex> l(mutex);
        if(!opened)return;
        generated+=frames;
        for(std::size_t i=0;i<frames*2;++i){int v=src[i];peak=std::max(peak,v<0?-v:v);}
        if(frames>capacity){auto skip=frames-capacity;src+=skip*2;frames=capacity;dropped+=skip;}
        if(frames>capacity-count){auto skip=frames-(capacity-count);readFrame=(readFrame+skip)%capacity;count-=skip;dropped+=skip;}
        for(std::size_t i=0;i<frames;++i){auto pos=(readFrame+count+i)%capacity;data[pos*2]=src[i*2];data[pos*2+1]=src[i*2+1];}
        count+=frames;
    }
    std::size_t pull(int16_t *out,std::size_t frames){
        if(!out||!frames)return 0;
        std::lock_guard<std::mutex> l(mutex);
        frames=std::min(count,frames);
        for(std::size_t i=0;i<frames;++i){auto pos=(readFrame+i)%capacity;out[i*2]=data[pos*2];out[i*2+1]=data[pos*2+1];}
        readFrame=(readFrame+frames)%capacity;count-=frames;return frames;
    }
    std::array<uint64_t,5> stats(){
        std::lock_guard<std::mutex> l(mutex);
        std::array<uint64_t,5> s{generated,uint64_t(peak),dropped,uint64_t(count),uint64_t(opened)};peak=0;return s;
    }
};
