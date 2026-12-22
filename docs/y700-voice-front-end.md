# Y700 wake microphone front end

This is a source-level architectural adaptation of Waveshare's official
ESP32-S3-AUDIO-Board examples, not an ESP-SR binary port. The original input
uses Android VOICE_RECOGNITION, 16 kHz mono. For Sherpa on TB320FC, a previously
unset preference selects Speex suppression on this same mono capture. Stereo
remains explicit opt-in: the TB320FC system advertised a mono hardware route
when the normal background service requested stereo. This differs from the
temporary foreground probe, which received stereo. Choose '기존 입력' to
disable the enhancement; other models still default to the original path. Existing Sherpa wake words,
the trained exact-phrase Aria supplement, Google command recognition, TTS,
and HA actions retain their existing roles.

## Exact reference and mapping

[Waveshare ESP-IDF guide](https://docs.waveshare.com/ESP32-S3-AUDIO-Board/ESP-IDF),
[official demo ZIP](https://files.waveshare.com/wiki/ESP32-S3-AUDIO-Board/ESP32-S3-AUDIO-Board-Demo.zip)
(99,885,975 bytes; SHA-256 e63823469cec26ac782b9e8a9f8af22d8c55015362fa8a4fb4e7212a17af149e).
The two projects are factory_01 and esp_sr_02. Their main/idf_component.yml
asks for ESP-SR ^2.1.5; no more-specific component lock was present in those
examples.

| Stage | Real sample wiring/flow | Android implementation |
| --- | --- | --- |
| Synchronized input | main/hardeware_driver/bsp_board.c lines 28 and 428–455: raw four-slot I²S; configured RMNM, i.e. playback reference, microphone, unused, microphone | Use Android's verified 16 kHz mono or stereo stream. Y700's two channels are HAL outputs, not known physical capsule order. No available independent playback reference, so we do not claim or implement AEC. |
| Feed and fetch | main/speech_det_driver/mic_speech.c factory 25–41/49–88, esp_sr 25–42/50–91: feed samples, read AFE results then dispatch by wake state | Process contiguous 320-sample blocks, on the existing wake thread, so there is no queue accumulation or audio export. On differing input formats or unavailable native code, restore ordinary mono standby. |
| Config and enhancement | mic_speech.c factory 140–152, esp_sr 143–155 uses AFE_TYPE_SR / AFE_MODE_LOW_COST; runtime sets NS and VAD off despite sdkconfig defining candidate implementations | Follow its control-flow structure, not the ESP low-power preset. Reversible candidates use Xiph's SpeexDSP speech-band noise estimate to score channels. Actual noise suppression is separately switchable, not attributed to WaveShare's factory sample. No fixed beamformer or fixed sum of the two channels. |
| Wake candidate and channel verification | mic_speech.c factory 49–88, esp_sr 50–91: on WAKENET_DETECTED mark candidate; on multiple channels wait for WAKENET_CHANNEL_VERIFIED; mono can accept without this second stage | Keep primary Sherpa and supplemental Aria model. On the stereo verified path wait five additional 20 ms frames, require the selected delivered channel to stay consistent and carry recent evidence of speech. This is our accessible approximation, not the private WakeNet verification implementation. No requirement for both channels to separately detect the wake word. |
| Command mode and re-arm | factory 90–128, esp_sr 93–131 handle MultiNet session and re-enable WakeNet on timeout | Original app releases its wake microphone before Google command capture and suspends the wake loop during command; resets and re-arms after completion. A response, cue or device control is not issued by the silent diagnostic. |

[Espressif AFE pipeline](https://docs.espressif.com/projects/esp-sr/en/latest/audio_front_end/README.html)
describes several interchangeable stages, and [maintainer explanation of
channel verification](https://github.com/espressif/esp-sr/issues/79)
places it after detection, at roughly 100 ms. ESP-SR's device-specific
precompiled libraries and [license](https://github.com/espressif/esp-sr/blob/master/LICENSE)
are not included in this app. The factory wake word is not a substitute for
measuring Korean '아리야' at this home.

## Signal path and privacy

The live selector has original mono, stereo verification plus noise
suppression, and mono noise suppression as a comparison option. Raw
SNR-scored stereo verification without suppression remains a diagnostic
ablation, not a live preference. Selection uses a sustained speech-band SNR advantage;
the channels are not assumed to represent independent or equal mics. A
short crossfade occurs only at switches. There is no playback reference,
no added AGC, and no new mic permission. The profile applies only to Sherpa
wake detection; post-wake and Okay Nabu paths remain unchanged. No voice is
saved, uploaded, or played by this feature.

Adjustments can be tried in the existing silent 20-second wake test before
changing standby. Match distance, position, background noise and number
of calls. Missing native support, an invalid Android route/format, capture
errors, or platform-silenced input trigger the original-route fallback.
A valid stream can return quiet or digital-zero PCM without being a transport
failure; the verified microphone remains open and continues processing,
rather than cycling routes. Logs distinguish first signal, valid quiet, and
600 continuously processed frames (12 seconds nominal). The UI reports any
actual fallback.

## Dependency and deterministic build

[Xiph SpeexDSP 1.2.1](https://github.com/xiph/speexdsp/releases/tag/SpeexDSP-1.2.1)
is downloaded from Xiph's release archive, checked by SHA-256 and built from
the published C source. The BSD terms and copyright are retained in the
APK asset assets/third_party/SpeexDSP-COPYING.txt; no licensed WaveShare or ESP-SR code/binaries are
shipped. Using its API as documented does not amount to ESP-SR equivalence.

CI verifies the portable native path, installed Kotlin/JUnit contracts,
and package contains the ARM64 native frontend with the Xiph notice. No
new signing identity, file migration, or permission is needed.


## Matched offline results and follow-up

The original Sherpa-ONNX v2.0.4 + installed Aria supplement, with the
production Korean vocabulary, +5 dB and 100 sensitivity, was run on the
same held-out items for each path. 40 calls from five synthetic Korean
voices, 30 confusable phrases and 24 public real FLEURS Korean negatives:

| Input | Calls hit | False triggers (54 negatives) |
| --- | ---: | ---: |
| Original mono proxy | 11/40 | 3/54 |
| Mono SpeexDSP | 17/40 | 2/54 |
| Stereo SpeexDSP, with verification | 15/40 | 1/54 |
| Stereo channel selection without suppression | 9/40 | 2/54 |

Stereo verification with suppression recovered seven previously missed
cases, lost three existing successes, and introduced no new false trigger
in this bounded exact-model comparison. Mono recovered nine, lost three,
and introduced one new false trigger. All exact combined modes had zero
false triggers on the 24 real-speech negatives, and the helper-only test
had zero on 96 real negative replays, including those 24 clips. Extra channel verification
added approximately 100 ms after the candidate; physical tablet inference
latency and heat were not measured. Simulated stereo isn't the tablet's
physical stereo field. The recall difference is descriptive, not proof of
a household detection percentage.

Any later classifier retraining should use *different* Piper speaker IDs
than these five held-out voices and disjoint real-speech recordings. For
each training phrase and noise scene, run 320-frame PCM through the same
pinned frontend and mix original plus processed samples, balancing quiet
and multiple positions/noises. Retain confusable keywords and real-speech
negatives, use separate validation speakers to choose thresholds, and only
then rerun this immutable held-out comparison. No user PCM was captured
or used. This version changes the input path and wake state handling only;
it does not claim a new model was trained.
