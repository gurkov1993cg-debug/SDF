// Actual production ArrangerHost transport and four sampler paths, offline I/O.
#define main OriginalOneSampleStressMain
#include "../one-sample-stress/OneSampleStress.cpp"
#undef main
#include "silveton/host/ArrangerHost.h"
#include "silveton/sampler/SourceEffects.h"
#if defined(__SSE__)
#include <xmmintrin.h>
#endif
namespace silveton::host {
sampler::ProgramPtr resolveArrangerBankSound(int) { throw std::runtime_error("Unexpected sampler-bank lookup"); }
}

static void be32(std::ostream& f,unsigned n){for(int i=3;i>=0;--i)f.put(char(n>>(8*i)));}
static void vlq(std::vector<unsigned char>& b,unsigned n){unsigned char t[5];int c=0;t[c++]=n&127;while(n>>=7)t[c++]=(n&127)|128;while(c)b.push_back(t[--c]);}
static void midiFixture(const fs::path& path){
    std::vector<unsigned char> track;unsigned last=0;
    const auto event=[&](unsigned tick,unsigned status,unsigned a,unsigned v){vlq(track,tick-last);last=tick;track.push_back(status);track.push_back(a);track.push_back(v);};
    track.insert(track.end(),{0,255,81,3,5,140,116}); // 165 BPM, approximately.
    for(unsigned ch=0;ch<8;++ch)event(0,176|ch,64,127);
    for(unsigned ch=0;ch<8;++ch)event(0,144|ch,60+ch,100);
    for(unsigned ch=0;ch<8;++ch)event(120,128|ch,60+ch,0);
    for(unsigned ch=0;ch<8;++ch)event(240,144|ch,60+ch,100);
    for(unsigned ch=0;ch<8;++ch)event(360,128|ch,60+ch,0);
    vlq(track,1920-last);track.insert(track.end(),{255,47,0});
    std::ofstream f(path,std::ios::binary);f.write("MThd",4);be32(f,6);f.put(0);f.put(0);f.put(0);f.put(1);f.put(1);f.put(char(224));
    f.write("MTrk",4);be32(f,unsigned(track.size()));f.write(reinterpret_cast<const char*>(track.data()),std::streamsize(track.size()));
    require(bool(f),"Failed MIDI fixture write");
}

struct Capture {
    std::array<unsigned,2> noteOn{},noteOff{},pedalUp{},allOff{};
    unsigned noteOnAfterStop{};bool stopped{};
    static void event(void* ptr,unsigned,int player,int,int status,int a,int v)noexcept{
        auto& self=*static_cast<Capture*>(ptr);if(player<0||player>1)return;const auto p=std::size_t(player);
        if((status&240)==144&&v){++self.noteOn[p];if(self.stopped)++self.noteOnAfterStop;}
        if((status&240)==128||((status&240)==144&&v==0))++self.noteOff[p];
        if((status&240)==176&&a==64&&v==0)++self.pedalUp[p];
        if((status&240)==176&&a==123)++self.allOff[p];
    }
};
struct Counts {unsigned active{},held{},sustained{};};
static Counts counts(const sampler::VoiceActivity& a){Counts c;for(const auto& ch:a.channels){c.active+=ch.active;c.held+=ch.held;c.sustained+=ch.sustained;}return c;}
static double quantile(std::vector<double> data,double q){std::sort(data.begin(),data.end());return data[std::min(data.size()-1,std::size_t(q*double(data.size()-1)))];}

static void configureRack(sampler::Combi& combi,const std::string& kind){
    for(int t=0;t<8;++t){auto& u=combi.part(t);u.commonProcessing=true;u.sourceVoiceInherit=false;u.voiceMode=sampler::UpperVoiceMode::Poly;
        u.fxSend1=kind=="source_master"?.5F:0.F;u.fxSend2=kind=="source_master"?.4F:0.F;
        u.eq.on=false;u.eqLowDb=u.eqMidDb=u.eqHighDb=0;
    }
    for(auto& f:combi.fx){f={};}
    for(int t=0;t<8;++t){combi.insertOf(t)={};}
    combi.sourceEffects.reset();
    if(kind=="source_master"){
        auto fx=std::make_shared<sampler::SourceEffectsState>();
        for(unsigned n=0;n<2;++n){fx->masterRender[n].active=true;require(sampler::initializeNumberedFx(n?56:70,fx->masterRender[n].numbered),"Numbered MFX init failed");}
        combi.sourceEffects=fx;
    }else if(kind=="insert8"){
        for(int t=0;t<8;++t){auto& f=combi.insertOf(t);require(sampler::initializeNumberedFx(70,f.numbered),"Numbered IFX init failed");f.wet=1;}
    }else require(kind=="dry","Unknown rack kind");
}

static void runHost(const fs::path& out,const std::string& kind,unsigned cycles){
    fs::create_directories(out);midiFixture(out/"eight-tracks-pedal.mid");
    auto shared=singleWave();auto sound=program(shared,4,true);
    sampler::SamplerEngine keyboard;keyboard.prepare(sampleRate,frames);keyboard.setInterpolationQuality(sampler::InterpolationQuality::Studio);keyboard.setRenderThreads(1);
    auto keyboardState=std::make_shared<sampler::EngineState>();keyboard.setState(keyboardState);
    host::ArrangerHost host;host.configureSharedRendering(keyboard);host.prepare(sampleRate,frames);host.syncGlobal(keyboardState->global);
    Capture capture;host::StyleMidiSink sink{&capture,&Capture::event,0};host.setStyleMidiSink(&sink);
    std::array<float,frames*2> b{};std::vector<float> recording;
    std::ofstream report(out/"checkpoints.csv"),detail(out/"summary.txt");
    report<<"case,cycle,phase,post_stop_ms,playingA,playingB,keyboard_active,A_active,A_held,A_sustained,B_active,B_held,B_sustained,preview_inferred_active,combined_max_active,dropped_events,queue_rejected,noteons_after_stop,thread_p50_us,thread_p95_us,thread_p99_us,thread_max_us,wall_p50_us,wall_p99_us,keyboard_thread_p50_us,host_thread_p50_us,output_peak,rms,nonfinite,displayed_cpu_percent_last,cores_used\n";
    detail<<"Production ArrangerHost loadStyle/assignSound/start/stop/renderAdd. Generated 8-channel MIDI with pedal and repeated notes; one immutable PCM,4 source-DSP layers/track. Rack="<<kind<<". A/B alternate, both on every fifth cycle. Keyboard/preview not triggered. Same rack before and after Stop. FTZ+DAZ enabled on host thread;96kHz96frames Studio,1 requested thread. No accountRealtimePeriod, no changes to master gain, voice limits, buffer or priority.\n";
    unsigned rejected=0,nonfiniteTotal=0;double globalPeak=0;unsigned maxStoppedVoices=0;
    struct Cost{double wall,cpu,keyboard,host;sampler::MeterSnapshot meter;double peak,energy;unsigned nonfinite;};
    const auto render=[&](bool save){
        const auto start=std::chrono::steady_clock::now();const double t0=threadUs();
        keyboard.render(b.data(),frames);const double t1=threadUs();host.renderAdd(b.data(),frames,sampleRate);const double t2=threadUs();
        const double wall=std::chrono::duration<double,std::micro>(std::chrono::steady_clock::now()-start).count();
        host.recordBlockCost(float(wall/10.0));Cost c{wall,t2-t0,t1-t0,t2-t1,host.combinedMeters(keyboard.meters()),0,0,0};
        for(float v:b){if(!std::isfinite(v))++c.nonfinite;else{c.peak=std::max(c.peak,std::abs(double(v)));c.energy+=double(v)*v;}if(save)recording.push_back(v);}
        globalPeak=std::max(globalPeak,c.peak);nonfiniteTotal+=c.nonfinite;return c;
    };
    const auto advance=[&](unsigned n,bool save=false){for(unsigned at=0;at<n;++at)render(save);};
    const auto window=[&](unsigned cycle,const std::string& phase,unsigned postStop,unsigned n,bool save=false){
        sampler::VoiceActivity ka{},aa{},ba{};keyboard.pollVoiceActivity(ka);host.pollPlayerVoices(0,aa);host.pollPlayerVoices(1,ba);
        std::vector<double> cpu,wall,keyCost,hostCost;cpu.reserve(n);wall.reserve(n);keyCost.reserve(n);hostCost.reserve(n);
        unsigned peakVoices=0,nf=0;double peak=0,energy=0;Cost first{},last{};
        for(unsigned at=0;at<n;++at){auto c=render(save);if(at==0)first=c;last=c;cpu.push_back(c.cpu);wall.push_back(c.wall);keyCost.push_back(c.keyboard);hostCost.push_back(c.host);peakVoices=std::max(peakVoices,c.meter.activeVoices);peak=std::max(peak,c.peak);energy+=c.energy;nf+=c.nonfinite;}
        require(keyboard.pollVoiceActivity(ka)&&host.pollPlayerVoices(0,aa)&&host.pollPlayerVoices(1,ba),"Voice activity snapshot unavailable");
        const auto k=counts(ka),a=counts(aa),bb=counts(ba);
        const int preview=int(first.meter.activeVoices)-int(k.active+a.active+bb.active);
        const auto pa=host.liveTransport(0),pb=host.liveTransport(1);
        report<<std::setprecision(10)<<kind<<','<<cycle<<','<<phase<<','<<postStop<<','<<pa.playing<<','<<pb.playing<<','<<k.active<<','<<a.active<<','<<a.held<<','<<a.sustained<<','<<bb.active<<','<<bb.held<<','<<bb.sustained<<','<<preview<<','<<peakVoices<<','<<last.meter.droppedEvents<<','<<rejected<<','<<capture.noteOnAfterStop<<','<<quantile(cpu,.5)<<','<<quantile(cpu,.95)<<','<<quantile(cpu,.99)<<','<<quantile(cpu,1)<<','<<quantile(wall,.5)<<','<<quantile(wall,.99)<<','<<quantile(keyCost,.5)<<','<<quantile(hostCost,.5)<<','<<peak<<','<<std::sqrt(energy/double(n*frames*2))<<','<<nf<<','<<last.meter.cpuLoadPercent<<','<<int(last.meter.coresWorking)<<'\n';report.flush();
        if(phase=="post_stop")maxStoppedVoices=std::max(maxStoppedVoices,peakVoices);
        if(cycle==0||postStop==20000)std::cerr<<kind<<" cycle="<<cycle<<" phase="<<phase<<" stop="<<postStop<<" CPU="<<quantile(cpu,.5)<<"us voices="<<peakVoices<<" peak="<<peak<<'\n';
    };
    advance(200);window(0,"empty_host_idle",0,200);
    for(int p=0;p<2;++p){
        require(host.loadStyle(p,(out/"eight-tracks-pedal.mid").string()),"Style load failed");
        for(int t=0;t<8;++t)require(host.assignSound(p,t,t+1,sound),"Track assignment failed");
        std::uint64_t selection=0;auto combi=host.styleTrackCombi(p,selection);require(bool(combi),"No style Combi");
        require(host.editStyleCombi(p,selection,[&](sampler::Combi& c){configureRack(c,kind);}),"Rack edit failed");
        require(host.setTempo(p,165),"Tempo rejected");
    }
    host.setCrossfade(.5F);advance(200);window(0,"cold_loaded_same_rack",0,200);
    for(unsigned cycle=1;cycle<=cycles;++cycle){
        capture.stopped=false;
        for(int key:{48,52,55})if(!host.observeMidi(0x90,std::uint8_t(key),100))++rejected;
        const unsigned mask=cycle%5==0?3U:(cycle%2?1U:2U);
        for(unsigned p=0;p<2;++p)if(mask&(1U<<p))require(host.start(int(p)),"Start rejected");
        advance(300,cycle==1);window(cycle,"playing",0,200,cycle==1);
        capture.stopped=true;require(host.stop(0)&&host.stop(1),"Stop rejected");
        for(int key:{48,52,55})if(!host.observeMidi(0x80,std::uint8_t(key),0))++rejected;
        unsigned position=0;
        for(unsigned checkpoint:{100U,1000U,5000U,20000U}){
            while(position<checkpoint){render(cycle==1&&position<1500);++position;}
            window(cycle,"post_stop",checkpoint,200,cycle==1&&checkpoint<1500);position+=200;
        }
    }
    detail<<"cycles="<<cycles<<" nonfinite="<<nonfiniteTotal<<" globalPeak="<<globalPeak<<" maxVoicesAtStoppedCheckpoints="<<maxStoppedVoices<<" queueRejected="<<rejected<<" combinedDropped="<<host.combinedMeters(keyboard.meters()).droppedEvents<<" notesAfterStop="<<capture.noteOnAfterStop<<'\n';
    for(int p=0;p<2;++p)detail<<"player="<<p<<" NoteOn="<<capture.noteOn[p]<<" NoteOff="<<capture.noteOff[p]<<" CC64up="<<capture.pedalUp[p]<<" CC123="<<capture.allOff[p]<<'\n';
    writeWave(out/"first-cycle-start-stop-float.wav",recording);
    require(globalPeak>0&&nonfiniteTotal==0,"Invalid audio");require(rejected==0&&host.combinedMeters(keyboard.meters()).droppedEvents==0,"Dropped events");
    require(maxStoppedVoices==0&&capture.noteOnAfterStop==0,"Stop retained or retriggered voices");
    host.setStyleMidiSink(nullptr);host.stopStreaming();
}

int main(int argc,char** argv){try{
    if(argc<3||argc>4)throw std::runtime_error("Usage: HostStopCycles OUT dry|source_master|insert8 [cycles=10]");
#if defined(__SSE__)
    _mm_setcsr(_mm_getcsr()|0x8040U);
#endif
    runHost(argv[1],argv[2],argc==4?unsigned(std::stoul(argv[3])):10U);return 0;
}catch(const std::exception& e){std::cerr<<"ERROR "<<e.what()<<'\n';return 2;}}
