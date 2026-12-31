# Y700 TTS voice preview (phone-only)

This standalone APK is a comparison tool, not Y700 Voice or a system TTS engine.
The current reference was read from Y700 2.7.62: Supertonic F1, 96%. The build
pins Ko TTS v0.1.1 (MIT) commit b8f5b632d905ac79e1f0d98b66f5d5cc5c926568,
the same compact int8 model variant and checksum-pinned ModelManager used on
Y700, and copies the original Y700 SpeechParts Java code from the reference commit.
The Y700-compatible mode uses selected Supertonic F/M speech for Korean and
offline Google English first; a Supertonic-only comparison mode also exists.
Google engine mode requires an installed offline voice. No cloud TTS, API keys,
HA token, microphone, background recognition, accessibility or system-engine
registration. Audio is deleted from the app cache after listening. First setup
requires downloading the compact model (~190 MB), named and SHA-verified by Ko TTS.
Model use is subject to the original Supertonic 3 OpenRAIL-M terms.
Original MIT license is retained in the APK assets and linked from the release.

## Preview 1.0.1
Independent pitch (85–125%) uses Android PlaybackParams with playback speed held at 1.0, leaving the selected synthesis speech rate unchanged. The original F1/96%/100% reference, F1/100%/110% bright natural preset and F4/100%/105% brighter comparison preset are included. Settings copy includes speed and pitch. Existing installed model and preferences survive the upgrade; no Y700 production changes.
