# SILVETON ARRANGER Android 0.2.49 — CPU after Style Stop

Based on the successfully built Android 0.2.48 at commit 5a9221111bcf0f8379edf69f5d4b7da1912bde8f. Apply the original 0.2.47 USER PCM patch, the verified 0.2.48 patch, and STOP-IDLE.patch; the workflow verifies every resulting source file before compiling.

## Reproduced defect and correction

A numbered reverb's reverbFed flag stayed true forever after its first input. Even with zero voices and exactly zero output, an already used style rack continued processing its full delay/filter network. Repeated production ArrangerHost Start/Stop tests reproduced the accumulated cost after both players had been used.

Track exact zero writes for every logically readable ring cell and check all filter, bass, spring and rolloff state. Return to the existing cheap zero-input path only after the complete state is proved empty. No amplitude threshold or tail timeout is introduced. Phase and wet ramps continue; the first nonzero sample wakes the full path immediately. Checks are bounded and do not scan delay buffers on the callback. A read-only audio-thread observer supports the regression gate.

Also include original keyboard insert lanes in the silent-mix guard. Their tail was previously skipped when the last voice ended. The source insert tail now matches the equivalent unity-routed native insert.

## Validation

- 16 selected core regression gates pass, including the two new reverb idle and keyboard IFX tail gates.
- 10 full effect renders, through excitation, tail, dormancy, edits and restart, are byte-identical to the frozen original DSP. The old code fails all 10 idle-state gates; the correction passes.
- Long pre-delay, Wet/Dry zero then restored, decoded source settings, modulated reverbs, spring/plate and OVerb frozen rolloff history are covered. Dormancy is conservative; nonzero frozen history is preserved.
- Actual production ArrangerHost: 14 Start/Stop cycles (2 dry, 2 source MFX, 10 eight-insert), each observing 20 seconds after Stop. All engine voice counts return to zero, with no new stopped notes or dropped events.
- Offline x86_64, FTZ/DAZ, Studio, 96 kHz / 96 frames, one render thread: after both insert racks were used, cycle10 post-Stop median thread cost falls from 457.88 to 121.13 microseconds. Corrected cold cost is 118.60 microseconds; all ten cycles return within 2.3 percent of cold. These are host measurements, not tablet XRUN or end-to-end latency claims.

The workflow repeats the 16 core gates, existing USER bank checks and the 14 host playback cycles. CPU timings in CI are informational; functional assertions and exact idle-state gates determine failure. Code remains at 512 voices with the previous buffer, scheduler and sound settings.

## Build and installation

Branch android-0.2.49-stop-idle runs .github/workflows/android-0.2.49-stop-idle.yml. APK package com.silveton.arranger.sets, version 0.2.49 / code255, ARM64 with 16 KiB alignment. This retains CI test signing; its certificate may differ from an installed APK, so direct in-place updating is not guaranteed. A stable existing private key is required to preserve update identity.
