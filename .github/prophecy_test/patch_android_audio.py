#!/usr/bin/env python3
# SPDX-License-Identifier: BSD-3-Clause
from pathlib import Path
import sys
p=Path(sys.argv[1])/"src/osd/modules/sound/sdl3_sound.cpp"
s=p.read_text()
def replace(old,new):
    global s
    assert s.count(old)==1, "Unexpected pinned audio source: "+old[:100]
    s=s.replace(old,new)
replace("namespace osd {\n\nnamespace {",'''#if defined(__ANDROID__)
extern "C" void silveton_android_pcm_open();
extern "C" void silveton_android_pcm_close();
extern "C" void silveton_android_pcm_push(const int16_t *, int);
#endif

namespace osd {

namespace {''')
replace("virtual bool split_streams_per_source() override { return true; }",'''virtual bool split_streams_per_source() override {
#if defined(__ANDROID__)
        return false;
#else
        return true;
#endif
    }''')
replace("\tm_stream_next_id = 1;\n",'''\tm_stream_next_id = 1;
#if defined(__ANDROID__)
    m_devices.clear();
    m_default_sink=1;
    m_default_source=0;
    m_devices.emplace_back(SDL_AUDIO_DEVICE_DEFAULT_PLAYBACK, "Android AudioTrack", 48000, 2, false, true);
    return 0;
#endif
''')
replace("\tSDL_QuitSubSystem(SDL_INIT_AUDIO);\n\tm_devices.clear();",'''#if defined(__ANDROID__)
    silveton_android_pcm_close();
#else
    SDL_QuitSubSystem(SDL_INIT_AUDIO);
#endif
    m_devices.clear();''')
replace("m_deviceinfo.m_nodes[node].m_rate = audio_rate_range{ freq, 8000, 192000 };",'''#if defined(__ANDROID__)
        m_deviceinfo.m_nodes[node].m_rate = audio_rate_range{48000, 48000, 48000};
#else
        m_deviceinfo.m_nodes[node].m_rate = audio_rate_range{ freq, 8000, 192000 };
#endif''')
replace("uint32_t sound_sdl3::stream_sink_open(uint32_t node, std::string name, uint32_t rate)\n{",'''uint32_t sound_sdl3::stream_sink_open(uint32_t node, std::string name, uint32_t rate)
{
#if defined(__ANDROID__)
    if(node!=1 || rate!=48000) return 0;
    silveton_android_pcm_open();
    return 1;
#endif''')
replace("void sound_sdl3::stream_close(uint32_t id)\n{",'''void sound_sdl3::stream_close(uint32_t id)
{
#if defined(__ANDROID__)
    if(id==1) silveton_android_pcm_close();
    return;
#endif''')
replace("void sound_sdl3::stream_sink_update(uint32_t id, const int16_t *buffer, int samples_this_frame)\n{",'''void sound_sdl3::stream_sink_update(uint32_t id, const int16_t *buffer, int samples_this_frame)
{
#if defined(__ANDROID__)
    if(id==1) silveton_android_pcm_push(buffer,samples_this_frame);
    return;
#endif''')
p.write_text(s)
print("Pinned Android audio sink patched: one mixed 48000 Hz stereo stream")
