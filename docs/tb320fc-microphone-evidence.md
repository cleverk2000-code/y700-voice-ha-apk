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
