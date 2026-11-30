// Android test-host adapter for the pinned Prophecy machine.
// SPDX-License-Identifier: BSD-3-Clause
#if defined(__ANDROID__)
#include <jni.h>
#include <array>
#include <mutex>
#include <atomic>
#include <algorithm>
#include <cstdint>

namespace {
constexpr std::size_t MIDI_QUEUE_CAPACITY = 32768;
std::array<uint8_t, MIDI_QUEUE_CAPACITY> android_midi_queue{};
std::mutex android_midi_mutex;
std::size_t android_midi_read = 0, android_midi_write = 0, android_midi_count = 0;
std::atomic<int> android_midi_drops{0};

bool android_host_midi_pop(uint8_t *out, size_t cap, size_t *n, double)
{
    *n = 0;
    std::unique_lock<std::mutex> lock(android_midi_mutex, std::try_to_lock);
    if (!lock.owns_lock()) return false;
    const auto count = std::min(cap, android_midi_count);
    for (std::size_t i = 0; i < count; ++i) {
        out[i] = android_midi_queue[android_midi_read];
        android_midi_read = (android_midi_read + 1) % MIDI_QUEUE_CAPACITY;
    }
    android_midi_count -= count;
    *n = count;
    return count != 0;
}
}

extern "C" JNIEXPORT void JNICALL
Java_org_mamedev_mame_MAME_nativeInitMidi(JNIEnv *, jclass)
{
    {
        std::lock_guard<std::mutex> lock(android_midi_mutex);
        android_midi_read = android_midi_write = android_midi_count = 0;
        android_midi_drops.store(0, std::memory_order_relaxed);
    }
    kprop_set_host_midi_pop(android_host_midi_pop);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_mamedev_mame_MAME_nativePushMidi(JNIEnv *env, jclass, jbyteArray arr, jint off, jint len)
{
    if (!arr || off < 0 || len <= 0 || len > 4096 ||
        off > env->GetArrayLength(arr) || len > env->GetArrayLength(arr) - off)
        return JNI_FALSE;
    std::array<jbyte, 4096> data{};
    env->GetByteArrayRegion(arr, off, len, data.data());
    if (env->ExceptionCheck()) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(android_midi_mutex);
    if (static_cast<std::size_t>(len) > MIDI_QUEUE_CAPACITY - android_midi_count) {
        android_midi_drops.fetch_add(1, std::memory_order_relaxed);
        return JNI_FALSE;
    }
    for (jint i = 0; i < len; ++i) {
        android_midi_queue[android_midi_write] = static_cast<uint8_t>(data[i]);
        android_midi_write = (android_midi_write + 1) % MIDI_QUEUE_CAPACITY;
    }
    android_midi_count += static_cast<std::size_t>(len);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jint JNICALL
Java_org_mamedev_mame_MAME_nativeMidiDrops(JNIEnv *, jclass)
{
    return android_midi_drops.load(std::memory_order_relaxed);
}
#endif
