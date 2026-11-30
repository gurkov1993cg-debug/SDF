// SPDX-License-Identifier: BSD-3-Clause
#include "silveton_portamento_protocol.h"
#include <array>
#include <cassert>
#include <iostream>

int main() {
    using namespace silveton_prophecy;
    std::array<std::uint8_t,kProgramSize> raw{};
    std::array<std::uint8_t,kDumpSize> msg{};
    msg[0]=0xf0; msg[1]=0x42; msg[2]=0x30; msg[3]=0x41; msg[4]=0x40; msg[5]=1; msg.back()=0xf7;
    auto pack=[&] {
        for(std::size_t i=6;i+1<msg.size();++i)msg[i]=0;
        for(std::size_t i=0;i<raw.size();++i) {
            const auto group=6+(i/7)*8, bit=i%7;
            msg[group]|=((raw[i]>>7)&1)<<bit;
            msg[group+1+bit]=raw[i]&127;
        }
    };
    Porta p{};
    for(int sw=0;sw<=1;++sw)for(int mode=0;mode<=1;++mode)for(int t=0;t<=99;++t)for(int v=-99;v<=99;++v) {
        raw[156]=std::uint8_t((mode<<7)|t);
        raw[157]=std::uint8_t(v);
        raw[530]=std::uint8_t(sw);
        pack();
        assert(decode(msg.data(),msg.size(),p));
        assert(p.on==sw && p.fingered==mode && p.time==t && p.velocity==v);
        const auto s=snapshot(42,p);
        assert((s>>32)==42 && (s&255)==unsigned(sw) && ((s>>8)&255)==unsigned(mode) &&
            ((s>>16)&255)==unsigned(t) && ((s>>24)&255)==unsigned(v+99));
    }
    assert(!decode(msg.data(),msg.size()-1,p));
    msg[2]=0x31; assert(!decode(msg.data(),msg.size(),p)); msg[2]=0x30;
    raw[530]=2; pack(); assert(!decode(msg.data(),msg.size(),p));
    raw[530]=0; raw[156]=100; pack(); assert(!decode(msg.data(),msg.size(),p));
    raw[156]=0; raw[157]=100; pack(); assert(!decode(msg.data(),msg.size(),p));
    raw[157]=0; pack(); msg[30]=0x80; assert(!decode(msg.data(),msg.size(),p));
    std::cout << "Portamento transport parser: 79600 combinations and malformed-dump checks PASS\n";
}
