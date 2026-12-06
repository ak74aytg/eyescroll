# EyeScroll

EyeScroll is an Android app that sends screen gestures and system actions through spoken commands. Set an assistant name in Settings, then say **“hey [name]”** to activate commands and **“bye [name]”** to pause. Direct gesture, audio, and app navigation commands run locally using Vosk. Optional LLM mode can translate complex requests into reviewed actions.

## Build

1. Open this project in Android Studio and install Android SDK Platform 36 and Build Tools 36.0.0.
2. Run `./gradlew assembleDebug` or sync and build in Android Studio.
3. Install `app/build/outputs/apk/debug/app-debug.apk` on an Android device.

## Setup and use

1. Open EyeScroll and tap **Set up or reconnect Accessibility**.
2. In Android Accessibility settings, enable **EyeScroll voice navigation**. If Android shows **“This service is malfunctioning”**, toggle it off and back on, then return to EyeScroll. The app reports whether the service is enabled and connected.
3. Tap **Start voice scrolling**, allow notifications (Android 13+) and grant microphone permission. On first use, keep the phone online while the offline voice model downloads and installs.
4. Say **“hey [agent name]”** to activate command mode. Say **“down”** or **“next”** to swipe up, **“up”** or **“previous”** to swipe down, **“left”**/ **“swipe left”** and **“right”**/ **“swipe right”** for horizontal swipes, or **“tap”**, **“play”**, **“pause”**, **“stop”**, and **“start”** to tap the center. Say **“back”** to go back one step. Say **“open [app name]”** to launch an installed app, **“close [app name]”** to send Back to that app when it is currently open, **“mute”** to mute the ringer, and **“volume up”**/ **“volume down”** to adjust media volume. **“Close all”** returns to Home; Android does not let EyeScroll force-stop all background apps. Say **“bye [agent name]”** to pause. Set the assistant name and command switches in Settings. Use the ongoing notification's **Stop listening** action to stop microphone use.

The ongoing notification reports model download progress, listening state, recognized commands, and unrecognized phrases. The Android microphone privacy indicator should stay on for the entire voice session, then disappear when voice scrolling is stopped.

The microphone remains active while voice scrolling is running so EyeScroll can hear your customized wake and pause phrases. Vosk processes audio locally; the app does not record or send audio. While command mode is paused, other recognized phrases are ignored. A brief high-priority notification appears when the assistant starts or pauses listening; Android notification permission must be allowed for the pop-up to show over other apps.

## Implementation

- `VoiceScrollService` owns one foreground microphone session, streams audio into Vosk, and dispatches locally enabled commands or optional LLM-reviewed actions.
- `LaunchableAppCatalog` builds the constrained local Vosk grammar and resolves unique installed launcher names. Open-vocabulary Vosk is used only while optional LLM mode is enabled.
- `VoiceModelInstaller` downloads and safely extracts the small English Vosk model to app-private storage on first use.
- `PrivacyPolicyActivity` presents the in-app privacy policy.
- `EyeScrollSettings` persists command switches, assistant name, provider endpoint/model, and an Android Keystore-encrypted API key.
- `LlmCommandAgent` makes a plan call and a separate safety-review call for complex requests.
- `ScrollAccessibilityService` sends horizontal/vertical swipes, a center tap, Back, or Home actions and exposes a live connection status to the main screen.
- The project targets SDK 36, uses Android Gradle Plugin 8.10.1, Gradle 8.11.1, Kotlin 2.2.21, and Java/Kotlin bytecode target 17.

## Known limits

- The small English model needs about 40 MB of network download and storage, and about 300 MB of memory while loaded.
- Spoken commands are currently English (`en-US`).
- The microphone foreground service may still use battery during continuous listening, though it avoids continuous camera and face-model processing.
- Some apps may ignore accessibility swipes or interpret them differently.
- Android does not let regular apps force-stop other apps. “Close [app]” sends Back only when the named app is foreground; “close all” returns Home but leaves background apps under Android's control.
- Android may block an app launch requested while EyeScroll is in the background; the voice notification reports this when detected. The installed-app name list is refreshed each time voice mode starts.
- LLM support is optional and disabled by default. When enabled, complex command text and visible accessibility labels are sent to the configured HTTPS provider twice for planning and safety review; microphone audio and screenshots are never sent. The API key is stored encrypted with Android Keystore.
- Physical-device behavior still needs verification after building the streaming Vosk version, including first-run model download, repeated commands, mic-indicator continuity, stopping, and battery use.
- Before a Play Store submission, choose a permanent package ID, host the privacy policy, finish Play Console declarations, and generate the required listing assets. See `PLAY_STORE_RELEASE.md`.
