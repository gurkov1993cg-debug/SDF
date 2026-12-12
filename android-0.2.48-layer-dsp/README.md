# SILVETON ARRANGER Android 0.2.48 — layered playback correction

Based on the successfully built Android 0.2.47 source at commit e589c0e22487bb5644ed7a914382ee5e3975a9a4. The workflow reuses its exact source chunks and USER PCM patch, then applies SOURCE-FIX.patch with zero fuzz and verifies every resulting source file against source-manifest.json.

## Changes

- Neutral original pitch modules can use the existing batched Studio PCM reader; dynamic pitch and live vibrato retain their correct path.
- Prepare invariant modulation values once per render slice; all envelope/LFO/control rates remain unchanged.
- Reuse exact unchanged filter transforms and identical mono filter/EQ channel arithmetic, preserving independent stereo histories and LFO time.
- Preallocate 512 oscillator/sample voices plus the existing takeover tails. Dense six-note, 45/64-layer chords retain 270/384 active voices.
- Publish every helper thread name before pool startup returns. This fixes a reproduced race with Android's one-time root priority promotion. Scheduling priorities, CPU affinity, verification and audio buffer settings remain unchanged.
- Include the already tested Sound/Style edit precedence and persistence corrections, including backward loading of earlier saved data.

## Validation

13 targeted native CTest gates pass, including the new dynamic source PCM, dense held-chord capacity, and worker startup regression tests. All 16 comparison audio renders are byte-identical below the previous capacity. MIDI/control changes, pitch bend, LFO/EG modulation, sustain/release, reverse/stereo samples and legato/portamento are covered.

Offline Linux x86_64, 96 kHz / 96 frames, one render thread: original-to-final held-phase median thread CPU is 893.896 -> 653.029 us for 96 source-DSP voices, and 1108.384 -> 838.785 us for 90 source-DSP voices plus eight synthetic style tracks. Timing was measured separately from compilation. Full 270-voice-plus-style rendering is 2029.602 us and still exceeds a 1 ms period on this single-thread host test. These are not measurements of Android hardware XRUNs or end-to-end latency.

The Android host requests four total render threads with verified realtime helper eligibility. This does not imply perfect fourfold scaling. Device playback has not been measured in this environment.

The pre-existing sampler voice-guard fixture incorrectly retriggered the same pitches and expected their retired release voices to remain active. The corrected test uses disjoint two-layer attacks, preserves the 128-voice saturation assertion and additionally checks that all 66 physically held voices survive.

## Build

Pushes on android-0.2.48-layer-dsp run .github/workflows/android-0.2.48-layer-dsp.yml. The APK must have package com.silveton.arranger.sets, version 0.2.48 / code254, arm64-v8a, a valid signature and 16 KiB alignment. This retains the existing CI test-signing arrangement; the signing certificate is not guaranteed to match a previous runner's APK.
