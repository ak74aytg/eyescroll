# EyeScroll

EyeScroll is an Android app that sends screen gestures and system actions through spoken commands. Set an assistant name in Settings, then say **“hey [name]”** to activate commands and **“bye [name]”** to pause. Direct gesture, audio, and app navigation commands run locally using Sherpa-ONNX. Optional LLM mode can work through complex requests using the live accessibility tree, with each action reviewed before execution.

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

The microphone remains active while voice scrolling is running so EyeScroll can hear your customized wake and pause phrases. Sherpa-ONNX processes audio locally; the app does not record or send audio. On first use, the app downloads about 73 MB of English model files from Hugging Face, then recognizes speech offline. While command mode is paused, other recognized phrases are ignored. A brief high-priority notification appears when the assistant starts or pauses listening; Android notification permission must be allowed for the pop-up to show over other apps.

## Implementation

- `VoiceScrollService` owns one foreground microphone session, streams audio into Sherpa-ONNX, and dispatches locally enabled commands or optional LLM-reviewed actions.
- `LaunchableAppCatalog` resolves unique installed launcher names for local voice commands and LLM actions.
- `VoiceModelInstaller` downloads the English Sherpa-ONNX streaming model files to app-private storage on first use.
- `PrivacyPolicyActivity` presents the in-app privacy policy.
- `EyeScrollSettings` persists command switches, assistant name, provider endpoint/model, and an Android Keystore-encrypted API key.
- `LlmCommandAgent` plans one action from each fresh accessibility tree and sends each proposed action through a separate safety-review call.
- The Console tab displays the raw planner and safety-review replies for each complex request. It keeps at most 20 sessions in memory for the current app process; clearing or closing the process removes them.
- `ScrollAccessibilityService` captures a structured tree, activates visible nodes, enters requested text, scrolls or drags controls, and sends system navigation actions for optional LLM tasks.
- The project targets SDK 36, uses Android Gradle Plugin 8.10.1, Gradle 8.11.1, Kotlin 2.2.21, and Java/Kotlin bytecode target 17.

## Known limits

- The Sherpa-ONNX English streaming model needs about 73 MB of network download and storage. Runtime memory and recognition quality should be checked on the physical phone.
- Spoken commands are currently English (`en-US`).
- The microphone foreground service may still use battery during continuous listening, though it avoids continuous camera and face-model processing.
- Some apps may ignore accessibility swipes or interpret them differently.
- Android does not let regular apps force-stop other apps. “Close [app]” sends Back only when the named app is foreground; “close all” returns Home but leaves background apps under Android's control.
- Android may block an app launch requested while EyeScroll is in the background; the voice notification reports this when detected. The installed-app name list is refreshed each time voice mode starts.
- LLM tasks stop after 30 actions. Apps can omit, flatten, or obscure accessibility nodes, so EyeScroll may be unable to understand or operate some screens. Protected Android surfaces may block access, and the agent can only use actions exposed by Android Accessibility and this app.
- LLM support is optional and disabled by default. Commands EyeScroll already understands stay on-device. When enabled for a complex task, the request and compact structured accessibility tree (visible labels, element types, coordinates, and hierarchy) are sent to the configured HTTPS provider for each planning step. Each proposed action and target context is sent separately for review; text needed for a form the user explicitly asks to fill may also be sent. Microphone audio and screenshots are never sent. The API key is stored encrypted with Android Keystore.
- Physical-device behavior still needs verification after building the Sherpa-ONNX version, including first-run model download, recognition quality (especially names such as “Rahul”), repeated commands, mic-indicator continuity, stopping, and battery use.
- Before a Play Store submission, choose a permanent package ID, host the privacy policy, finish Play Console declarations, and generate the required listing assets. See `PLAY_STORE_RELEASE.md`.
