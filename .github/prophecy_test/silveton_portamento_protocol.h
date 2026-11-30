// SPDX-License-Identifier: BSD-3-Clause
#pragma once
#include <cstddef>
#include <cstdint>

namespace silveton_prophecy {
struct Porta { int on, fingered, time, velocity; };

// Prophecy v1.7 program group (1); current-program dump 0x40.
// The pinned Profligacy manifest verifies these offsets/parameter IDs.
constexpr int kPortaMode = 173, kPortaTime = 174, kPortaVelocity = 175, kPortaSwitch = 640;
constexpr std::size_t kProgramSize = 535;
constexpr std::size_t kDumpSize = 6 + (kProgramSize/7)*8 + (kProgramSize%7 ? kProgramSize%7+1 : 0) + 1;
inline bool decode(const std::uint8_t *p, std::size_t n, Porta &out) {
    if (!p || n != kDumpSize || p[0]!=0xf0 || p[1]!=0x42 ||
        p[2]!=0x30 || p[3]!=0x41 || p[4]!=0x40 || p[n-1]!=0xf7) return false;
    for (std::size_t i=1;i+1<n;++i) if(p[i]&128) return false;
    auto raw=[&](std::size_t i) -> int {
        const auto group=6+(i/7)*8, bit=i%7;
        return p[group+1+bit] | (((p[group]>>bit)&1)<<7);
    };
    const int modeTime=raw(156), sw=raw(530), velByte=raw(157);
    const int vel=velByte>=128 ? velByte-256 : velByte;
    if(sw>1 || (modeTime&127)>99 || vel < -99 || vel>99) return false;
    out={sw, (modeTime>>7)&1, modeTime&127, vel};
    return true;
}
inline std::uint64_t snapshot(std::uint32_t generation, const Porta &p) {
    return (std::uint64_t(generation)<<32) | std::uint64_t(p.on) |
        (std::uint64_t(p.fingered)<<8) | (std::uint64_t(p.time)<<16) |
        (std::uint64_t(p.velocity+99)<<24);
}
}
