# Y700 2.7.39: 아리야 보강 감지

The default Sherpa Zipformer detector is not replaced or recalibrated. When the
saved wake engine is Sherpa and the normalized saved phrase is exactly `아리야`,
a small additional local classifier can recover misses. Other custom phrases,
Okay Nabu, microphone gain, sensitivity, speech routing, stereo output, Fotoo,
and HA settings are unchanged. The new checkbox at **호출어 · 민감도 · 마이크 →
아리야 보강 감지** defaults on for that phrase. Turning it off returns to the
original single detector. Failure to load or run the helper also falls back.

The additional classifier was trained offline on a frozen speech encoder, 920
synthetic clips from 11 training voices and 13,392 derived feature windows; real
Korean speech contributed negative examples. This is training an additional
classifier, not fine-tuning the existing Zipformer. An activation must have two
consecutive high scores and enough measured difference between the recent quiet
and voiced frame energies. The model retains only a bounded in-memory window;
it does not store audio or contact a service.

## Verification before publishing

- Exact shipped original Sherpa 2.0.4 model and 20 ms PCM replay served as the
  baseline. The held-out data came from four distinct test speakers plus a
  separate KSS TTS voice, including simulated room interference and near-misses.
- Offline LiteRT verification used the release feature assets and the exact
  shipped learned weight binary. The validation process denied outbound sockets
  before loading any inference code. Compared with the original detector, the
  combined detector recognized 39/120 rather than 20/120 artificial calls,
  adding zero false wakes to the original 3/282 synthetic negatives.
- The additional detector recorded zero falsely triggered clips on 382 real
  Korean FLEURS sentences containing no target phrase, about 80.08 minutes.
- The separate KSS TTS voice showed no gain; the stronger simulated interference
  remained difficult. No physical household microphone or Okay Nabu comparison
  is claimed. These results do not imply zero future false detections.
- Local Kotlin compile and five JUnit tests with Android runtime stubs checked
  exact phrase scope, ability to turn off, preservation of primary hits, fallback
  on error, confidence gating, and baseline tokenization. Real Android assembly,
  original signer verification, installation and device readback are separate.

## Artifact provenance

- `wake-models/ariya-weights-v1.bin`: 64,300 bytes; SHA-256
  `46e182a6ea3bdda4bbcae929f8e53a545cfa4579f9aef9cccd4664bdae668e33`.
- Pinned fetched `ariya-mel.tflite`: SHA-256
  `96fa0adccb6e8cf95cb14465409a1a2898ee4a96a85bb9ed3c7eb0e68bf163e8`.
- Pinned fetched `ariya-embedding.tflite`: SHA-256
  `c0aea21eb84a4ce90a08c870da41b7a7173b45269e6a3207c71d67c40f3a59d8`.
- See [the model-only NOTICE](../app/src/main/assets/wake-models/NOTICE.txt).
  Model assets are noncommercial. No app-code relicense, raw source clips,
  credentials, model-service API, or user recordings are included.
