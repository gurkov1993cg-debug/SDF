// Android host for the original Prophecy driver. SPDX-License-Identifier: BSD-3-Clause
#if defined(__ANDROID__)
#include <jni.h>
#include <array>
#include <mutex>
#include <atomic>
#include <algorithm>
#include <cstdint>
#include <cstring>
#include <cstdlib>
#include <cstddef>
#include "silveton_portamento_protocol.h"
#include "silveton_pcm_ring.h"

namespace {
SilvetonPcmRing pcmRing;
std::atomic<uint64_t> drainedBytes{0};
constexpr std::size_t MIDI_QUEUE_CAPACITY=32768;
std::array<uint8_t,MIDI_QUEUE_CAPACITY> hostQueue{};
std::mutex queueMutex, stateMutex;
std::size_t qr=0,qw=0,qcount=0;
std::atomic<int> drops{0}, firmwareChannel{-1};
std::atomic<std::uint64_t> emuMs{0};
std::atomic<std::uint32_t> panelPulse{0};
std::atomic<std::uint64_t> portaSnapshot{0};
std::array<uint8_t,535> programRaw{};
std::array<uint8_t,574> globalRaw{};
std::uint32_t programGen=0, globalGen=0;
std::array<char,82> lcd{};

bool popMidi(uint8_t *out,size_t cap,size_t *n,double t) {
    emuMs.store(static_cast<std::uint64_t>(t*1000.0),std::memory_order_relaxed);
    *n=0;
    std::unique_lock<std::mutex> l(queueMutex,std::try_to_lock);
    if(!l.owns_lock()) return false;
    *n=std::min(cap,qcount);
    for(size_t i=0;i<*n;++i){out[i]=hostQueue[qr];qr=(qr+1)%MIDI_QUEUE_CAPACITY;}
    qcount-=*n;drainedBytes.fetch_add(*n,std::memory_order_relaxed);return *n!=0;
}
template<size_t N> bool unpackDump(const uint8_t *b,size_t n,uint8_t func,std::array<uint8_t,N> &out) {
    constexpr size_t packed=(N/7)*8+(N%7?N%7+1:0);
    if(!b||n!=6+packed+1||b[0]!=0xf0||b[1]!=0x42||(b[2]&0xf0)!=0x30||b[3]!=0x41||b[4]!=func||b[n-1]!=0xf7)return false;
    const int channel=firmwareChannel.load(std::memory_order_acquire);
    if(channel>=0 && (b[2]&15)!=channel)return false;
    for(size_t i=1;i+1<n;++i)if(b[i]&128)return false;
    for(size_t i=0;i<N;++i){
        size_t group=6+(i/7)*8,bit=i%7;
        out[i]=static_cast<uint8_t>(b[group+1+bit]|(((b[group]>>bit)&1)<<7));
    }
    return true;
}
void midiTx(const uint8_t *b,size_t n) {
    if(n==15&&b[0]==0xf0&&b[1]==0x7e&&b[2]<16&&b[3]==6&&b[4]==2&&b[5]==0x42&&b[6]==0x41&&b[7]==0&&b[8]==1&&b[9]==0&&b[14]==0xf7) {
        firmwareChannel.store(b[2],std::memory_order_release);return;
    }
    std::array<uint8_t,535> p{};
    if(unpackDump(b,n,0x40,p)){
        std::lock_guard<std::mutex> lock(stateMutex);
        programRaw=p;++programGen;if(!programGen)++programGen;
        silveton_prophecy::Porta porta{};
        // The protocol test uses channel 1, but the live program dump may use any channel.
        if(b[2]==0x30&&silveton_prophecy::decode(b,n,porta))
            portaSnapshot.store(silveton_prophecy::snapshot(programGen,porta),std::memory_order_release);
        return;
    }
    std::array<uint8_t,574> g{};
    if(unpackDump(b,n,0x51,g)){
        std::lock_guard<std::mutex> lock(stateMutex);
        globalRaw=g;++globalGen;if(!globalGen)++globalGen;
    }
}
void lcdUpdate(const char *a,const char *b) {
    std::array<char,82> next{};
    for(int row=0;row<2;++row){
        const char *s=row?b:a;
        for(int i=0;i<40;++i) {
            unsigned char ch=s&&i<int(strnlen(s,40))?static_cast<unsigned char>(s[i]):' ';
            next[row*41+i]=(ch>=32&&ch<127)?char(ch):' ';
        }
    }
    next[40]='\n';next[81]=0;
    std::lock_guard<std::mutex> l(stateMutex);lcd=next;
}
bool popPanel(uint8_t *row,uint8_t *bit,uint16_t *length,double) {
    auto x=panelPulse.exchange(0,std::memory_order_acq_rel);
    if(!x)return false;
    *row=uint8_t((x>>16)&255);*bit=uint8_t((x>>8)&255);*length=uint16_t(x&255);
    return true;
}
void audioConfig() {
    // Exact apply_audio_config() from pinned Profligacy's prophecy_engine.cpp.
    // These are hardware-routing configuration, not hidden patch effects.
    setenv("KPROP_DISABLE_AUTO_STIM_SWEEP","1",1);
    setenv("KPROP_V55_ADC_BANKSW_EXPERIMENT","6",0);
    setenv("KPROP_ADC_MUX_FROM_P2","0",1);
    setenv("KPROP_ADC_MUX_FROM_SHADOW","1",1);
    setenv("KPROP_ADC_MUX_AUTOSCAN","0",1);
    setenv("KPROP_DSP_HOST_MAP","1,2,3",1);
    setenv("KPROP_DSP2_INPUT_ROUTE","normal",1);
    setenv("KPROP_TXSM_FALLBACK_FIX","1",0);
    setenv("KPROP_DSP_SERIAL_FRAME_MODEL","0",1);
    setenv("KPROP_DSP_PERFRAME","4",0);
    setenv("KPROP_PF4_CMEM_DEOPT","1",0);
}
template<size_t N> jbyteArray snapshot(JNIEnv *env,const std::array<uint8_t,N>&raw,uint32_t gen) {
    if(!gen)return nullptr;
    std::array<jbyte,N+4> out{};
    for(int i=0;i<4;++i)out[i]=static_cast<jbyte>((gen>>(i*8))&255);
    for(size_t i=0;i<N;++i)out[i+4]=static_cast<jbyte>(raw[i]);
    auto a=env->NewByteArray(static_cast<jsize>(out.size()));
    if(a)env->SetByteArrayRegion(a,0,static_cast<jsize>(out.size()),out.data());
    return a;
}
}
extern "C" JNIEXPORT void JNICALL Java_org_mamedev_mame_MAME_nativeInitMidi(JNIEnv*,jclass) {
    {std::lock_guard<std::mutex> l(queueMutex);qr=qw=qcount=0;}
    {std::lock_guard<std::mutex> l(stateMutex);programGen=globalGen=0;lcd.fill(0);}
    drops.store(0);drainedBytes.store(0);firmwareChannel.store(-1);emuMs.store(0);panelPulse.store(0);portaSnapshot.store(0);
    audioConfig();
    kprop_set_host_midi_pop(popMidi);
    kprop_set_host_midi_tx(midiTx);
    kprop_set_host_lcd(lcdUpdate);
    kprop_set_host_panel_pop(popPanel);
}
extern "C" JNIEXPORT jboolean JNICALL Java_org_mamedev_mame_MAME_nativePushMidi(JNIEnv *env,jclass,jbyteArray a,jint off,jint len) {
    if(!a||off<0||len<=0||len>4096||off>env->GetArrayLength(a)||len>env->GetArrayLength(a)-off)return JNI_FALSE;
    std::array<jbyte,4096> b{};env->GetByteArrayRegion(a,off,len,b.data());if(env->ExceptionCheck())return JNI_FALSE;
    std::lock_guard<std::mutex> l(queueMutex);
    if(size_t(len)>MIDI_QUEUE_CAPACITY-qcount){drops.fetch_add(1);return JNI_FALSE;}
    for(int i=0;i<len;++i){hostQueue[qw]=static_cast<uint8_t>(b[i]);qw=(qw+1)%MIDI_QUEUE_CAPACITY;}
    qcount+=size_t(len);return JNI_TRUE;
}
extern "C" JNIEXPORT jint JNICALL Java_org_mamedev_mame_MAME_nativeMidiDrops(JNIEnv*,jclass){return drops.load();}
extern "C" JNIEXPORT jint JNICALL Java_org_mamedev_mame_MAME_nativeChannel(JNIEnv*,jclass){return firmwareChannel.load();}
extern "C" JNIEXPORT jlong JNICALL Java_org_mamedev_mame_MAME_nativeClockMs(JNIEnv*,jclass){return static_cast<jlong>(emuMs.load());}
extern "C" JNIEXPORT jstring JNICALL Java_org_mamedev_mame_MAME_nativeLcd(JNIEnv *env,jclass) {
    std::array<char,82> copy{};{std::lock_guard<std::mutex> l(stateMutex);copy=lcd;}
    return env->NewStringUTF(copy.data());
}
extern "C" JNIEXPORT jbyteArray JNICALL Java_org_mamedev_mame_MAME_nativeDump(JNIEnv *env,jclass,jint group) {
    std::lock_guard<std::mutex> l(stateMutex);
    return group==1?snapshot(env,programRaw,programGen):group==0?snapshot(env,globalRaw,globalGen):nullptr;
}
extern "C" JNIEXPORT jboolean JNICALL Java_org_mamedev_mame_MAME_nativePanelPulse(JNIEnv*,jclass,jint row,jint bit) {
    if(row<0||row>4||bit<0||bit>7)return JNI_FALSE;
    uint32_t expected=0;
    return panelPulse.compare_exchange_strong(expected,(uint32_t(row)<<16)|(uint32_t(bit)<<8)|100)?JNI_TRUE:JNI_FALSE;
}
extern "C" void silveton_android_pcm_open(){pcmRing.open();}
extern "C" void silveton_android_pcm_close(){pcmRing.close();}
extern "C" void silveton_android_pcm_push(const int16_t *data,int frames){
    if(frames>0)pcmRing.push(data,size_t(frames));
}
extern "C" JNIEXPORT jint JNICALL Java_org_mamedev_mame_AndroidPcm_nativePull(JNIEnv *env,jclass,jshortArray a) {
    if(!a)return 0;
    std::array<int16_t,2048> data{};
    auto frames=pcmRing.pull(data.data(),std::min<size_t>(data.size(),env->GetArrayLength(a))/2);
    if(frames)env->SetShortArrayRegion(a,0,jsize(frames*2),data.data());
    return jint(frames);
}
extern "C" JNIEXPORT jlongArray JNICALL Java_org_mamedev_mame_AndroidPcm_nativeStats(JNIEnv *env,jclass) {
    auto s=pcmRing.stats();std::array<jlong,5> v{};
    for(size_t i=0;i<s.size();++i)v[i]=jlong(s[i]);
    auto a=env->NewLongArray(5);if(a)env->SetLongArrayRegion(a,0,5,v.data());return a;
}
extern "C" JNIEXPORT void JNICALL Java_org_mamedev_mame_AndroidPcm_nativeClear(JNIEnv*,jclass){pcmRing.clear();}
extern "C" JNIEXPORT jlong JNICALL Java_org_mamedev_mame_MAME_nativeDrainedBytes(JNIEnv*,jclass){return jlong(drainedBytes.load(std::memory_order_relaxed));}
extern "C" JNIEXPORT jlong JNICALL Java_org_mamedev_mame_MAME_nativePortamentoSnapshot(JNIEnv*,jclass){return static_cast<jlong>(portaSnapshot.load());}
#endif
