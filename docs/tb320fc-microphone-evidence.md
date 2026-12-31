# TB320FC Y700: reproducible microphone routing evidence

The capture code and the four separate claims (requested stereo, Android device format, different PCM streams, acoustic directivity) must be checked independently. A preferred profile is not a measured route.

## Previously measured

[Quiet on-device diagnostic](https://github.com/cleverk2000-code/ha-remote-manager/actions/runs/52915584690), 2026-12-31. Separate foreground test Activity with the assistant package stopped, one AudioRecord at a time, no speaker output or audio files. PCM16, 48,000 Hz, positional CHANNEL_IN_STEREO (0x0c), 48,000-byte buffer. Before checking, read 1,920 shorts eight times with blocking reads. Then observe 720 20-ms frames; check device format every 25 frames and at the end.

| Android capture source | Preferred / routed built-in ID | Initial and minimum device channels | RMS L/R | L/R correlation |
|---|---|---:|---:|---:|
| UNPROCESSED (9) | automatic / 17 | 2 | 8 / 7 | .854 |
| UNPROCESSED (9) | 17 / 17 | 2 | 4 / 4 | .628 |
| VOICE_RECOGNITION (6) | 17 / 17 | 2 | 23 / 18 | .450 |

The diagnostic indicated 230,400 mono **output** samples at 16 kHz per run. It did not establish microphone-to-channel mapping, directionality, wake-word accuracy or an unprocessed analog path. A [separate background probe](https://github.com/cleverk2000-code/ha-remote-manager/actions/runs/51458733143) also reported stereo from a different app's foreground service.

## Production acceptance

2.7.51 was [installed but received a mono device route](https://github.com/cleverk2000-code/ha-remote-manager/actions/runs/52922008515), including when the app requested two channels and 48 kHz. Keep the saved beam selection but say when mono with noise reduction is actually in use.

2.7.52 tries the three positional configurations above first. Require an unsilenced matching session, matching audio source, internal microphone, **two channels on the device format** at 48 kHz/PCM16, then check L/R pairs in memory. Observe again with settings visible, after returning to the frame and after restarting the wake service. Do not infer real beamforming from a two-channel client format, a saved setting or a separate diagnostic. No recording or speaker stimulus is necessary for routing checks. Speech quality and angular discrimination require separate, consented controlled tests.

## Time-matched second application check (16:40 KST)

[Production 2.7.52](https://github.com/cleverk2000-code/ha-remote-manager/actions/runs/52924631098) returned a 1-channel device format even when the settings Activity was visible. The 0x0c/48 kHz stereo client was insufficient. The [matched reference APK](https://github.com/cleverk2000-code/ha-remote-manager/actions/runs/52924983493) then measured 2 device channels for all three historical profiles at 48 kHz, with L/R correlations .905, .707 and .568. The assistant service had rebound during the reference run (up to two visible recording configurations). Do not call this a proven absence of concurrent recorders or assume the UID is the sole cause.

2.7.53 prioritizes exactly RAW auto, RAW 17 and VR 17 in that order; the 2.7.52 runtime reset had first tried CAMCORDER. After a confirmed device-mono rejection it makes **one bounded measurement** in a private bound service in a different process of the same APK, with the existing microphone permission. It shares only scalar metadata, no PCM, opens no network and stores no recording. The main wake recorder is released throughout the comparison. A successful diagnostic does not automatically promote it to a production route.


## 2.7.54 controlled same-package cold investigation
Read-only Android 15 audit, runs 52928032604 and 52928171905: production RAW/VR streams were routed through AUDIO_INPUT_FLAG_VOIP_TX (0x20), actual PCM16/48kHz mono mask 0x10. The VoIP input profile advertises only mono, while primary/fast support stereo. Appops grant and MODE_NORMAL verified. This establishes the failing hardware route, not yet why it was selected. Keep the same production package, signer, target SDK and assistant role. A shell-DUMP-protected temporary diagnostic Activity arms a bounded lease, suppresses wake/assistant auto-start, then uses the original Java capture sequence without loading normal app modules. It only logs metadata and aggregate PCM statistics; no audio output/network/raw persistence. Stage 0 checks all three routes, stages 1–4 cumulatively add Frame, Motion, TTS and Sherpa/DSP only if preceding stage succeeds. Always restore saved configuration after testing.

Cold result 2.7.54, run 52929251076: all non-mic modules stopped, 0 other recording configurations, all three 720-frame routes HAL1 for entire window; input client flag 0x0, actual AudioStreamIn flags 0x20 (VOIP_TX), mono 0x10 48 kHz. Same exact reference Java under production app identity disproves module concurrency/foreground service as the sole cause. Settings and all services restored. 2.7.55 changes only target SDK to 35 and version metadata for a controlled comparison, preserving the same signer/package, source, app permissions, and selected assistant.

## Selected-assistant NONE and native API comparison
2026-12-31, run 52941105201: 2.7.55 with target35 and default digital assistant unset by the owner. Role and both secure assistant/interaction settings verified empty before, during all three capture sessions, and after restoration. All regular service modules were off, zero competing audio clients, 720 frames per RAW auto/RAW17/VR17. All three had HAL1 PCM16 at 48k, mask 0x10 and actual VoIP TX flag 0x20; identical left/right raw samples. Setting the default assistant was not the causal variable.
2.7.56 adds diagnostic only: same package, signature, SDK and permissions; public NDK AAudio shared regular and low-latency input, UNPROCESSED, 48kHz PCM16 stereo, device17, callback transfer and no effect session allocation. Uses API34 native hardware channel/rate/format queries rather than inferring hardware from the requested stream, verifies system audio policy independently, 160ms warmup and 691,200 measured frames (14.4s) each, aggregates only and no PCM storage. Neither diagnostic result modifies production wake capture, user settings or default assistant.
