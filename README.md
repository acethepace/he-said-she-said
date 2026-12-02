# He Said, She Said

An Android app that continuously records audio into an always-on 5-minute rolling sliding-window background buffer and lets you save the last few minutes of audio with a single tap.

## Features

- **5-Minute Rolling Audio Buffer**: Lock-free/thread-safe circular PCM buffer keeping the most recent 5 minutes without dropping samples.
- **Always-On Foreground Recording Service**: `RollingAudioService` runs in the background with battery-saving low-power batching when the UI is unbound, partial wake-lock management, notification actions, and Doze exemption support.
- **Dedicated Recording Player (`ClipPlayerActivity`)**: Material 3 (Material You) interface with a 64-bar tap-to-seek waveform, playback speed selector (`0.75x`–`2.0x`), `±10s` skip controls, and adaptive two-pane landscape layout.
- **Voice Timeline & Notes**: Automatic acoustic Speech-to-Text segmentation, text note and live voice dictation support, clip renaming, timeline clipboard export, and disk sidecar persistence.

## Building & Testing

Run host unit and end-to-end tests:
```powershell
.\gradlew.bat testDebugUnitTest
```

Run Android instrumented end-to-end tests (requires an attached device or emulator):
```powershell
.\gradlew.bat connectedDebugAndroidTest
```

Build the debug APK:
```powershell
.\gradlew.bat assembleDebug
```
