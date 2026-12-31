# Y700 Voice & HA APK

Two Android APKs built from this repository:
- **Y700 Slideshow / Google Voice** (package `local.y700.googlevoice`, current 2.7.13): Fotoo overlay, Google SpeechRecognizer, local Okay Nabu wake detection, HA Assist, sequential device control, Melon and YouTube control, lyrics and weather. Hybrid lyric mode uses synchronized LRCLIB lyrics first and leaves Melon floating lyric permissions untouched.
- **HA Voice** (package `local.y700.havoice`, current 1.0.2): phone-only voice assistant, area and entity control, without slideshow/media features.

Configure the Home Assistant HTTPS URL and access token on each device. Existing saved settings remain on-device. No personal hostname, token, GPS history, or family-specific room defaults are included in source or APK. HA room names and aliases are read from the exposed HA registry. Google SpeechRecognizer may send audio to Google; only the final transcript is sent to the configured HA endpoint.

## Build

Push to main to compile and test both APKs on a standard GitHub-hosted runner. The **Build Y700 and HA Voice APKs** workflow can also be started manually. To publish an installable update, select `publish` and use these repository Actions secrets:
- `Y700_SIGNING_KEYSTORE_BASE64`: base64 of the existing PKCS#12 key store
- `Y700_SIGNING_PASSWORD`: existing signing password

The signing job runs separately from compilation and rejects a different signing certificate. Never commit the keystore, tokens, or personal URLs. Unsigned verification artifacts are not installable production releases. The phone-only workflow can build and publish HA Voice independently.

## Deployment checks on the physical Y700

An Android package force-stop can remove the approved Fotoo date/location accessibility service from the enabled list. For every authorized deployment or cold diagnostic, capture its pre-operation setting and restore it during cleanup, then verify the actual service is bound, alongside voice, mic, motion and frame settings. Never enable it if it was intentionally disabled by the owner. Follow the [HA Remote Manager deployment safety procedure and tested recovery guard](https://github.com/cleverk2000-code/ha-remote-manager/blob/main/README.md#y700-deployment-and-diagnostic-safety). APK rebuilds alone do not change Android's accessibility state.

## TTS pitch (2.7.63)
The voice settings support independent 75–125% synthesis rate and 85–125% output pitch (default 100%). Speech uses a private routed stereo AudioTrack at playback speed 1.0; recognition cues keep their original pitch. Google offline English remains preferred for English segments. ManagerProvider can read and set the pitch with the existing signature-protected settings interface. No mic or wake-word changes.
