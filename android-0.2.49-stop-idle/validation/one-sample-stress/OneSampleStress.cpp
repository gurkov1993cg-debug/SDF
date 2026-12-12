#include "silveton/sampler/SamplerEngine.h"
#include "silveton/sampler/SourceOscillatorDsp.h"
#include "silveton/sampler/PerformanceDiagnostics.h"
#include "silveton/arranger/ArrangerEngine.h"
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <ctime>
#include <filesystem>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <memory>
#include <numeric>
#include <stdexcept>
#include <string>
#include <vector>
using namespace silveton;
namespace fs=std::filesystem;
constexpr unsigned sampleRate=96000, frames=96, durationBlocks=2000;
static void require(bool b,const char* s){if(!b)throw std::runtime_error(s);}
static double threadUs(){timespec t{};clock_gettime(CLOCK_THREAD_CPUTIME_ID,&t);return double(t.tv_sec)*1e6+double(t.tv_nsec)*.001;}
static void u16(std::ostream& f,unsigned n){f.put(char(n));f.put(char(n>>8));}
static void u32(std::ostream& f,unsigned n){for(int i=0;i<4;i++)f.put(char(n>>(8*i)));}
static void writeWave(const fs::path& path,const std::vector<float>& audio,unsigned rate=sampleRate,unsigned channels=2){
 std::ofstream f(path,std::ios::binary);unsigned bytes=unsigned(audio.size()*4);f.write("RIFF",4);u32(f,36+bytes);f.write("WAVEfmt ",8);u32(f,16);u16(f,3);u16(f,channels);u32(f,rate);u32(f,rate*channels*4);u16(f,channels*4);u16(f,32);f.write("data",4);u32(f,bytes);f.write(reinterpret_cast<const char*>(audio.data()),bytes);require(bool(f),"WAV write failed");
}
static sampler::SamplePtr singleWave(){
 auto s=std::make_shared<sampler::SampleData>();s->name="ONE shared periodic test sample 262.5Hz";s->sampleRate=48000;s->channels=1;s->rootKey=60;s->totalFrames=1280;s->interleaved.resize(1280);
 for(std::size_t n=0;n<s->interleaved.size();++n){const double phase=6.2831853071795864769*7.0*double(n)/1280.0;s->interleaved[n]=float(.002*(std::sin(phase)+.30*std::sin(3*phase)+.17*std::sin(5*phase)+.09*std::sin(7*phase)));}
 s->loop={true,0,s->totalFrames,0};require(s->valid(),"Invalid single waveform");return s;
}
static std::shared_ptr<sampler::SourceOscillatorDsp> sourceDsp(int layer){
 // Framing/filter fixture from SourceEngineIntegrationTests, with nonzero LFO
 // rates; these are synthetic controls, not claimed imported Korg parameters.
 auto s=std::make_shared<sampler::SourceOscillatorDsp>();s->resourceVersion=2;s->layoutCorroborated=true;s->oscillatorIndex=std::uint8_t(layer);
 s->dspRaw[2]=10;s->dspRaw[21]=99;s->dspRaw[28]=10;s->dspRaw[43]=std::uint8_t(75+layer%15);s->dspRaw[78]=127;s->dspRaw[80]=127;
 s->amplitudeEnvelopeRaw[2]=99;s->amplitudeEnvelopeRaw[4]=99;s->amplitudeEnvelopeRaw[6]=99;s->amplitudeEnvelopeRaw[20]=127;
 s->outputRawPresent=true;s->outputRaw[1]=64;s->lfoRaw[1]=std::uint8_t(35+layer%18);s->lfoRaw[11]=std::uint8_t(43+layer%12);
 return s;
}
static sampler::ProgramPtr program(const sampler::SamplePtr& sample,int layers,bool realistic,int layerBase=0,float layerGainDb=0){
 auto p=std::make_shared<sampler::Program>();p->name="One PCM / "+std::to_string(layers)+(realistic?" detuned source DSP":" identical layers");
 auto m=std::make_shared<sampler::Multisample>();m->name="ONE shared immutable PCM";sampler::SampleZone z;z.sample=sample;z.rootKey=60;m->zones.push_back(z);
 for(int j=0;j<layers;++j){int k=j+layerBase;sampler::ProgramLayer l;l.name="Layer "+std::to_string(k+1);l.multisample=m;l.filter.mode=sampler::FilterMode::Bypass;l.ampEnvelope={.003F,.04F,.9F,.12F};l.levelDb=layerGainDb;
  if(realistic){l.tuneCents=float((k%31)-15)*.71F;l.pan=float((k%7)-3)*.10F;l.delaySec=float(k%5)*.00011F;auto&e=l.sourceAmpEnvelope;e.present=e.enabled=e.modulationEncodingSupported=true;e.levels={0,99,88,87};e.times={std::uint8_t(9+k%7),30,31,38};l.ampEnvelope=sampler::sourceAmpEnvelopeParams(e);l.sourceOscillatorDsp=sourceDsp(k);}
  p->layers.push_back(std::move(l));
 }
 return p;
}
static std::vector<int> distribution(int n){if(n==45)return {20,13,12};if(n==64)return {32,32};return {n};}
static std::shared_ptr<sampler::EngineState> keyboardState(const sampler::SamplePtr& sample,int layers,bool realistic,bool gainStress){
 auto s=std::make_shared<sampler::EngineState>();s->global.masterGainDb=0;s->global.limiterEnabled=false;int slot=0,base=0;
 for(int count:distribution(layers)){auto&u=s->combi.part(slot++);u.program=program(sample,count,realistic,base,gainStress?24.F:0.F);u.enabled=true;u.commonProcessing=true;u.midiChannel=0;u.damperEnabled=true;u.sourceVoiceInherit=false;u.voiceMode=sampler::UpperVoiceMode::Poly;u.breathEnabled=false;base+=count;}
 return s;
}
static std::shared_ptr<sampler::EngineState> styleState(const sampler::SamplePtr& sample,bool realistic){
 auto s=std::make_shared<sampler::EngineState>();s->global.masterGainDb=0;s->global.limiterEnabled=false;
 for(int t=0;t<8;++t){auto&u=s->combi.part(t);u.program=program(sample,4,realistic,t*4);u.enabled=true;u.commonProcessing=true;u.midiChannel=std::uint8_t(t);u.sourceVoiceInherit=false;u.voiceMode=sampler::UpperVoiceMode::Poly;u.damperEnabled=true;}
 return s;
}
static std::shared_ptr<const arranger::Style> syntheticStyle(){
 auto s=std::make_shared<arranger::Style>();s->name="Synthetic8tracks ONE sample165BPM";s->tempoBpm=165;s->ppq=480;
 auto&v=s->sections[std::size_t(arranger::Element::Var1)];v.available=true;v.lengthTicks=1920;
 const int pitches[8]={36,43,48,60,64,67,72,76};
 for(int t=0;t<8;++t){s->tracks[std::size_t(t)].used=true;s->tracks[std::size_t(t)].sourceChannel=std::uint8_t(t);s->tracks[std::size_t(t)].role=t==0?arranger::TrackRole::Drums:t==1?arranger::TrackRole::Percussion:t==2?arranger::TrackRole::Bass:arranger::TrackRole::Accompaniment;
  for(int tick=0;tick<1920;tick+=120+((t%3)*120)){v.events.push_back({unsigned(tick),std::uint8_t(t),std::uint8_t(0x90|t),std::uint8_t(pitches[t]),100});v.events.push_back({unsigned(tick+75),std::uint8_t(t),std::uint8_t(0x80|t),std::uint8_t(pitches[t]),0});}
 }
 std::stable_sort(v.events.begin(),v.events.end(),[](auto&a,auto&b){return a.tick<b.tick;});return s;
}
struct StyleRunner:arranger::RenderCallbacks{
 sampler::SamplerEngine engine;float* target{};std::array<float,frames*2> scratch{};std::array<unsigned,8> noteOns{};unsigned rejected{};
 void render(std::uint32_t offset,std::uint32_t count)noexcept override{engine.render(scratch.data(),count);for(std::size_t i=0;i<std::size_t(count)*2;i++)target[std::size_t(offset)*2+i]+=scratch[i];}
 void midi(int player,int track,std::uint8_t status,std::uint8_t a,std::uint8_t b)noexcept override{if(player!=0||track<0||track>7)return;bool ok=true;auto ch=std::uint8_t(track);switch(status&240){case 144:ok=engine.postNoteOn(ch,a,b);if(b)++noteOns[std::size_t(track)];break;case 128:ok=engine.postNoteOff(ch,a,b);break;case 176:ok=engine.postControlChange(ch,a,b);break;case 224:ok=engine.postPitchBend(ch,std::int16_t((int(b)<<7|a)-8192));break;default:break;}if(!ok)++rejected;}
};
struct Retired{unsigned held{},sustained{},hard{};static void notify(void*context,int,int,int,bool held,bool sustained,bool hard)noexcept{auto*r=static_cast<Retired*>(context);r->held+=held;r->sustained+=sustained;r->hard+=hard;}};
struct Case{int layers,notes;bool realistic=false,style=false,adaptive=false,gain=false;};
static std::string caseName(const Case&c){return std::string(c.realistic?"dsp":"identical")+"-L"+std::to_string(c.layers)+"-N"+std::to_string(c.notes)+(c.style?"-8tracks":"")+(c.adaptive?"-adaptive":"")+(c.gain?"-gain24dB":"");}
static void run(const Case& c,const sampler::SamplePtr& sample,const fs::path& dir,std::ostream& csv,std::ostream& detail){
 sampler::SamplerEngine keyboard;keyboard.prepare(sampleRate,frames);keyboard.setInterpolationQuality(sampler::InterpolationQuality::Studio);keyboard.setRenderThreads(1);keyboard.setState(keyboardState(sample,c.layers,c.realistic,c.gain));
 StyleRunner style;arranger::ArrangerEngine transport;
 if(c.style){style.engine.prepare(sampleRate,frames);style.engine.setInterpolationQuality(sampler::InterpolationQuality::Studio);style.engine.setRenderThreads(1);style.engine.setChannelMixEnabled(true);style.engine.setState(styleState(sample,c.realistic));require(transport.installStyle(0,syntheticStyle()),"Style install rejected");for(int k:{48,52,55})require(transport.postMidi(0x90,k,100),"Chord queue rejected");}
 std::array<float,frames*2> b{};for(int warm=0;warm<20;++warm){keyboard.render(b.data(),frames);if(c.style){style.target=b.data();transport.process(frames,sampleRate,style);}}
 sampler::diagnostics::resetStatistics();Retired retired;sampler::diagnostics::voiceObserver={&retired,&Retired::notify};
 if(c.style)require(transport.post({arranger::CommandType::Play,0}),"Style start rejected");
 unsigned accepted=0,rejected=0,peak=0,peakKeyboard=0,firstHeld=0,lastHeld=0,finalVoices=0,participating=0,overWall=0,overThread=0,nonfinite=0;std::uint64_t over1=0;double amplitude=0,energy=0,tail=0;std::vector<double> wall,thread,heldWall,heldThread;wall.reserve(durationBlocks);thread.reserve(durationBlocks);heldWall.reserve(450);heldThread.reserve(450);std::uint64_t heldPhaseSteals=0;std::vector<unsigned> voice;voice.reserve(durationBlocks);
 const bool save=(c.layers==45&&c.notes==2&&!c.style)||(c.layers==45&&c.notes==6&&c.style)||(c.layers==64&&c.notes==6&&c.realistic)||c.gain;
 std::vector<float> audio;if(save)audio.resize(std::size_t(durationBlocks)*frames*2);
 const int keys[6]={60,64,67,71,74,77};const auto post=[&](bool on,int transpose=0){for(int i=0;i<c.notes;++i){bool ok=on?keyboard.postNoteOn(0,std::uint8_t(keys[i]+transpose),100):keyboard.postNoteOff(0,std::uint8_t(keys[i]+transpose),0);ok?++accepted:++rejected;}};
 const auto control=[&](int cc,int value){if(keyboard.postControlChange(0,std::uint8_t(cc),std::uint8_t(value)))++accepted;else ++rejected;};
 for(unsigned tick=0;tick<durationBlocks;++tick){
  if(tick==10)post(true);
  if(tick==490)control(64,127);
  if(tick==500)post(false);
  if(tick==550||tick==700||tick==850||tick==1000)post(true,tick==700||tick==1000?1:0);
  if(tick==620||tick==770||tick==920||tick==1070)post(false,tick==770||tick==1070?1:0);
  if(tick==1100)control(64,0);
  if(c.style&&tick==1200)require(transport.post({arranger::CommandType::Stop,0}),"Style stop rejected");
  auto begin=std::chrono::steady_clock::now();double cpuBegin=threadUs();keyboard.render(b.data(),frames);if(c.style){style.target=b.data();transport.process(frames,sampleRate,style);}double cpu=threadUs()-cpuBegin;auto end=std::chrono::steady_clock::now();double us=std::chrono::duration<double,std::micro>(end-begin).count();
  if(c.adaptive){keyboard.accountRealtimePeriod(us*1e-6,frames);if(c.style)style.engine.accountRealtimePeriod(us*1e-6,frames);}
  const unsigned keysActive=keyboard.activeVoiceCount();unsigned active=keysActive+(c.style?style.engine.activeVoiceCount():0);voice.push_back(active);peakKeyboard=std::max(peakKeyboard,keysActive);peak=std::max(peak,active);participating=std::max(participating,unsigned(keyboard.meters().coresWorking));
  if(tick==100)firstHeld=keysActive;
  if(tick==470){lastHeld=keysActive;heldPhaseSteals=sampler::diagnostics::snapshot().voiceSteals;}
  if(tick==durationBlocks-1)finalVoices=active;
  // Fixed measurement interval covers hold, retrigger and pedal pressure. It
  // never excludes slow blocks just because voice retirement happened in them.
  if(tick>=10&&tick<1200){wall.push_back(us);thread.push_back(cpu);overWall+=us>1000;overThread+=cpu>1000;}
  if(tick>=50&&tick<470){heldWall.push_back(us);heldThread.push_back(cpu);}
  for(std::size_t n=0;n<b.size();++n){double v=b[n];if(!std::isfinite(v))++nonfinite;else{amplitude=std::max(amplitude,std::abs(v));energy+=v*v;over1+=std::abs(v)>1;if(tick>=durationBlocks-100)tail=std::max(tail,std::abs(v));}if(save)audio[std::size_t(tick)*b.size()+n]=b[n];}
 }
 sampler::diagnostics::voiceObserver={};auto diag=sampler::diagnostics::snapshot();auto sw=wall,st=thread;std::sort(sw.begin(),sw.end());std::sort(st.begin(),st.end());std::sort(heldWall.begin(),heldWall.end());std::sort(heldThread.begin(),heldThread.end());auto q=[](const auto&v,double p){return v[std::min(v.size()-1,std::size_t(p*double(v.size()-1)))];};auto name=caseName(c);
 csv<<std::setprecision(9)<<name<<','<<c.layers<<','<<c.notes<<','<<c.layers*c.notes<<','<<firstHeld<<','<<lastHeld<<','<<peakKeyboard<<','<<peak<<','<<finalVoices<<','<<diag.voiceSteals<<','<<diag.hardVoiceSteals<<','<<retired.held<<','<<retired.sustained<<','<<accepted<<','<<rejected<<','<<keyboard.droppedEventCount()<<','<<style.rejected<<','<<participating<<','<<q(sw,.5)<<','<<q(sw,.95)<<','<<q(sw,.99)<<','<<sw.back()<<','<<q(st,.5)<<','<<q(st,.95)<<','<<q(st,.99)<<','<<st.back()<<','<<overWall<<','<<overThread<<','<<wall.size()<<','<<amplitude<<','<<over1<<','<<nonfinite<<','<<tail<<','<<q(heldWall,.5)<<','<<q(heldWall,.99)<<','<<q(heldThread,.5)<<','<<q(heldThread,.99)<<','<<heldPhaseSteals<<'\n';csv.flush();
 detail<<name<<" requestedOnFirstChord="<<c.layers*c.notes<<" actualAt100ms="<<firstHeld<<" at470ms="<<lastHeld<<" peakKeyboard="<<peakKeyboard<<" peakAll="<<peak<<" final="<<finalVoices<<" steals="<<diag.voiceSteals<<" heldSteals="<<retired.held<<" p99WallUs="<<q(sw,.99)<<" p99CpuUs="<<q(st,.99)<<" peak="<<amplitude<<" heldPhaseCpuP50="<<q(heldThread,.5)<<" heldPhaseCpuP99="<<q(heldThread,.99)<<" heldPhaseSteals="<<heldPhaseSteals<<" rms="<<std::sqrt(energy/double(durationBlocks*frames*2))<<" finite="<<(nonfinite==0)<<"\n";
 if(c.style){detail<<"  style attacks ";for(auto a:style.noteOns)detail<<a<<',';detail<<"\n";}
 if(save){writeWave(dir/(name+".wav"),audio);std::ofstream trace(dir/(name+"-voices.csv"));trace<<"block,active\n";for(std::size_t n=0;n<voice.size();++n)trace<<n<<','<<voice[n]<<'\n';}
 detail.flush();std::cerr<<name<<" requested="<<c.layers*c.notes<<" held="<<firstHeld<<" peak="<<peak<<" p99us="<<q(sw,.99)<<"\n";
 require(nonfinite==0,"Nonfinite output");require(amplitude>0,"Silent output");if(finalVoices)detail<<"  FAIL voices remaining after release tail\n";
}
int main(int argc,char**argv){try{
 if(argc<2)throw std::runtime_error("Usage: OneSampleStress OUT [--quick|--matrix|--style-only]");
 fs::path out=argv[1];fs::create_directories(out);std::string mode=argc>2?argv[2]:"all";
 auto sample=singleWave();writeWave(out/"single-source-PCM.wav",sample->interleaved,48000,1);
 std::ofstream csv(out/"results.csv"),detail(out/"report.txt");csv<<"case,layers,notes,requested_first_chord,actual_100ms,actual_470ms,peak_keyboard,peak_total,remaining,voice_steals,hard_steals,held_steals,sustained_steals,queued,queue_rejected,dropped,style_queue_rejected,cores_used,wall_p50_us,wall_p95_us,wall_p99_us,wall_max_us,thread_p50_us,thread_p95_us,thread_p99_us,thread_max_us,wall_over_1ms,thread_over_1ms,measured_blocks,output_peak,over_unit_values,nonfinite,tail_last100ms_peak,held_wall_p50_us,held_wall_p99_us,held_thread_p50_us,held_thread_p99_us,held_phase_steals\n";
 float sourcePeak=0;for(float x:sample->interleaved)sourcePeak=std::max(sourcePeak,std::abs(x));detail<<"ONE shared SampleData pointer,1280mono float values,48kHz,periodic262.5Hz+3/5/7harmonics; sourcePeak="<<sourcePeak<<". Base coefficient .002 fixed for every case; no layer-count gain normalization. Master0dB,limiterOff. Separate explicit gain24dB case applies +24dB perlayer.\n96kHz96sample render; Studio; requested1thread; fixed workload ignores accountRealtimePeriod except cases named adaptive. Hardpool128(+16fading tail slots); requestedvoices are not assumedacceptedvoices. Identical uses samepitch/start/EG; DSP variesdetune/delay/EG/sourcefilter and shares same PCM.45layers=20+13+12;64=32+32. Synthetic8trackStyle uses actual ArrangerEngine scheduling and secondSamplerEngine,4layers/track; allsamePCM. Measurements are offline host, notAndroid/ALSA.\n";
 if(mode=="--focused"){for(bool realistic:{false,true}){run({16,6,realistic},sample,out,csv,detail);run({45,2,realistic,true},sample,out,csv,detail);run({64,1,realistic},sample,out,csv,detail);}return 0;}
 if(mode=="--quick"){run({8,1,false},sample,out,csv,detail);run({8,1,true},sample,out,csv,detail);run({45,2,true,true},sample,out,csv,detail);return 0;}
 if(mode!="--style-only")for(bool realistic:{false,true})for(int count:{1,4,8,16,24,32,45,64})for(int notes:{1,6})run({count,notes,realistic},sample,out,csv,detail);
 if(mode!="--matrix"){for(bool realistic:{false,true}){run({45,2,realistic},sample,out,csv,detail);run({45,2,realistic,true},sample,out,csv,detail);run({45,6,realistic,true},sample,out,csv,detail);}run({45,6,true,true,true},sample,out,csv,detail);run({45,1,false,false,false,true},sample,out,csv,detail);}
 return 0;
 }catch(const std::exception&e){std::cerr<<"ERROR "<<e.what()<<'\n';return 2;}}
