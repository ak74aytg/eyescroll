# EyeScroll

EyeScroll is an Android app that sends vertical scroll and center-tap gestures to the app currently on screen. Say **“hey bobby”** to activate commands, then say **“up”**, **“down”**, **“next”**, **“previous”**, **“tap”**, or **“open Instagram”** (or another installed app's launcher name). Say **“bye bobby”** to pause command actions. You can also combine the wake phrase and a command, such as **“hey bobby down.”** Recognition runs locally with Vosk and an English speech model. The first voice session downloads the model (about 40 MB); after that, recognition is offline.

## Build

1. Open this project in Android Studio and install Android SDK Platform 36 and Build Tools 36.0.0.
2. Run `./gradlew assembleDebug` or sync and build in Android Studio.
3. Install `app/build/outputs/apk/debug/app-debug.apk` on an Android device.

## Setup and use

1. Open EyeScroll and tap **Enable or reconnect scrolling service**.
2. In Android Accessibility settings, enable **EyeScroll vertical scrolling**. If Android shows **“This service is malfunctioning”**, toggle it off and back on, then return to EyeScroll. The app reports whether the service is enabled and connected.
3. Tap **Start voice scrolling** and grant microphone permission. On first use, keep the phone online while the offline voice model downloads and installs.
4. Say **“hey bobby”** to activate command mode. Then say **“down”** or **“next”** to swipe up to the next item, **“up”** or **“previous”** to swipe down, **“tap”** to tap the screen center, or **“open [app name]”** to request opening an installed app. “Scroll down” and “scroll up” are accepted too. Say **“bye bobby”** to pause commands. The phrase and a command can be spoken together. Use the ongoing notification's **Stop listening** action to stop microphone use.

The ongoing notification reports model download progress, listening state, recognized commands, and unrecognized phrases. The Android microphone privacy indicator should stay on for the entire voice session, then disappear when voice scrolling is stopped.

The microphone remains active while voice scrolling is running so EyeScroll can hear the wake and pause phrases. Vosk processes audio locally; the app does not record or save audio. While command mode is paused, other recognized phrases are ignored.

## Implementation

- `VoiceScrollService` owns one foreground microphone session, streams audio into Vosk, and dispatches finalized scroll, tap, and app-launch commands.
- `LaunchableAppCatalog` adds unique installed launcher names to the speech grammar and resolves “open [app]” commands.
- `VoiceModelInstaller` downloads and safely extracts the small English Vosk model to app-private storage on first use.
- `PrivacyPolicyActivity` presents the in-app privacy policy; Accessibility use has a separate consent dialog before the service is enabled.
- `ScrollAccessibilityService` sends upward/downward swipes or a center tap to the foreground app and exposes a live connection status to the main screen.
- The project targets SDK 36, uses Android Gradle Plugin 8.10.1, Gradle 8.11.1, Kotlin 2.2.21, and Java/Kotlin bytecode target 17.

## Known limits

- The small English model needs about 40 MB of network download and storage, and about 300 MB of memory while loaded. Accuracy may vary by accent and device microphone.
- Spoken commands are currently English (`en-US`).
- The microphone foreground service may still use battery during continuous listening, though it avoids continuous camera and face-model processing.
- Some apps may ignore accessibility swipes or interpret them differently.
- Android may block an app launch requested while EyeScroll is in the background; the voice notification reports this when detected. The installed-app name list is refreshed each time voice mode starts.
- Physical-device behavior still needs verification after building the streaming Vosk version, including first-run model download, repeated commands, mic-indicator continuity, stopping, and battery use.
- Before a Play Store submission, choose a permanent package ID, host the privacy policy, finish Play Console declarations, and generate the required listing assets. See `PLAY_STORE_RELEASE.md`.
