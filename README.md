# EyeScroll

EyeScroll is an Android app that sends screen gestures and system actions through spoken commands. Set an assistant name in Settings, then say **“hey [name]”** to activate commands and **“bye [name]”** to pause. Direct gesture, audio, and app navigation commands run locally using Vosk. Optional LLM mode can work through complex requests using the live accessibility tree, with each action reviewed before execution.

## Build

1. Open this project in Android Studio and install Android SDK Platform 36 and Build Tools 36.0.0.
2. Run `./gradlew assembleDebug` or sync and build in Android Studio.
3. Run `./gradlew testDebugUnitTest` for the tests. It also saves pictures of every screen to `app/build/screens`.
4. Install `app/build/outputs/apk/debug/app-debug.apk` on an Android device.

## Setup and use

1. Open EyeScroll and tap **Set up** next to Accessibility.
2. In Android Accessibility settings, enable **EyeScroll voice navigation**. If Android shows **“This service is malfunctioning”**, toggle it off and back on, then return to EyeScroll. The app reports whether the service is enabled and connected.
3. Tap **Start listening**, allow notifications (Android 13+) and grant microphone permission. On first use, keep the phone online while the offline voice model downloads and installs.
4. Say **“hey [agent name]”** to activate command mode. Say **“down”** or **“next”** to swipe up, **“up”** or **“previous”** to swipe down, **“left”**/ **“swipe left”** and **“right”**/ **“swipe right”** for horizontal swipes, or **“tap”**, **“play”**, **“pause”**, **“stop”**, and **“start”** to tap the center. Say **“back”** to go back one step. Say **“open [app name]”** to launch an installed app, **“close [app name]”** to send Back to that app when it is currently open, **“mute”** to mute the ringer, and **“volume up”**/ **“volume down”** to adjust media volume. **“Close all”** returns to Home; Android does not let EyeScroll force-stop all background apps. Say **“bye [agent name]”** to pause. Set the assistant name and command switches in Settings. Use the ongoing notification's **Stop listening** action to stop microphone use.

The ongoing notification reports model download progress, listening state, recognized commands, and unrecognized phrases. The Android microphone privacy indicator should stay on for the entire voice session, then disappear when voice scrolling is stopped.

### AI mode

Connect an OpenAI-compatible provider in Settings, then turn on **AI mode**. Say **“hey [name]”** and a floating voice box appears over the current app, showing what EyeScroll hears as you speak. Ask for anything in your own words.

- Tap the text in the box to correct it, then send it.
- Say **“hey [name]”** again while a task runs to add to it. Say **“stop”** or tap the cross to cancel.
- When a step is not clearly something you asked for, the box asks. Tap **Allow**, or say “hey [name], yes”.
- Direct commands such as “down” still work without the wake phrase after the first “hey [name]”, and never go to the provider.

The microphone remains active while voice scrolling is running so EyeScroll can hear your wake and pause phrases. All speech recognition happens on the phone; the app does not record or send audio.

## Implementation

- `VoiceEngine` owns the microphone. `UtteranceAssembler` routes that one stream: a Vosk decoder constrained to known commands always listens, and open dictation runs only after the wake phrase.
- `CommandMatcher` compares both results, so “open instagram” still runs when open recognition hears “deepen intern gram”.
- `OnDeviceTranscriber` (Android 13+) feeds the same audio to the phone's offline speech recognizer for full sentences. Vosk is the fallback.
- `VoiceScrollService` is the foreground service that runs direct commands and the optional LLM agent. `Assistant` holds the state that the UI draws.
- `FloatingVoiceBox` shows `ui/VoiceBox` in an accessibility overlay window. The other screens are in `ui/`, built with Jetpack Compose.
- `LaunchableAppCatalog` builds the command grammar and resolves installed app names.
- `VoiceModelInstaller` downloads and safely extracts the chosen English Vosk model to app-private storage on first use.
- `PrivacyPolicyActivity` presents the in-app privacy policy.
- `EyeScrollSettings` persists command switches, assistant name, provider endpoint/model, and an Android Keystore-encrypted API key.
- `LlmCommandAgent` plans one action from each fresh accessibility tree and sends each proposed action through a separate safety-review call.
- The Activity tab lists what was heard and done, with the raw planner and safety-review replies. It keeps at most 20 sessions in memory for the current app process; clearing or closing the process removes them.
- `ScrollAccessibilityService` captures a structured tree, activates visible nodes, enters requested text, scrolls or drags controls, and sends system navigation actions for optional LLM tasks.
- The project targets SDK 36, uses Android Gradle Plugin 8.10.1, Gradle 8.11.1, Kotlin 2.2.21, and Java/Kotlin bytecode target 17.

## Known limits

- The small English model needs about 40 MB of network download and storage, and about 300 MB of memory while loaded.
- Spoken commands are currently English (`en-US`).
- The microphone foreground service may still use battery during continuous listening, though it avoids continuous camera and face-model processing.
- Some apps may ignore accessibility swipes or interpret them differently.
- Android does not let regular apps force-stop other apps. “Close [app]” sends Back only when the named app is foreground; “close all” returns Home but leaves background apps under Android's control.
- Android may block an app launch requested while EyeScroll is in the background; the voice notification reports this when detected. The installed-app name list is refreshed each time voice mode starts.
- LLM tasks stop after 30 actions. Apps can omit, flatten, or obscure accessibility nodes, so EyeScroll may be unable to understand or operate some screens. Protected Android surfaces may block access, and the agent can only use actions exposed by Android Accessibility and this app.
- LLM support is optional and disabled by default. Commands EyeScroll already understands stay on-device. When enabled for a complex task, the request and compact structured accessibility tree (visible labels, element types, coordinates, and hierarchy) are sent to the configured HTTPS provider for each planning step. Each proposed action and target context is sent separately for review; text needed for a form the user explicitly asks to fill may also be sent. Microphone audio and screenshots are never sent. The API key is stored encrypted with Android Keystore.
- Physical-device behavior still needs verification after building the streaming Vosk version, including first-run model download, repeated commands, mic-indicator continuity, stopping, and battery use.
- Before a Play Store submission, choose a permanent package ID, host the privacy policy, finish Play Console declarations, and generate the required listing assets. See `PLAY_STORE_RELEASE.md`.
