# EyeScroll

EyeScroll is an Android app that sends screen gestures and system actions through spoken commands. Set an assistant name in Settings, then say **“hey [name]”** to activate commands and **“bye [name]”** to pause. Direct gesture, audio, and app navigation commands run locally using Vosk. Optional LLM mode can work through complex requests using the live accessibility tree. Risky actions, such as sending or paying, are reviewed before execution.

## Build

1. Open this project in Android Studio and install Android SDK Platform 36 and Build Tools 36.0.0.
2. Run `./gradlew assembleDebug` or sync and build in Android Studio.
3. Run `./gradlew testDebugUnitTest` for the tests. It also saves pictures of every screen to `app/build/screens`.
4. Install `app/build/outputs/apk/debug/app-debug.apk` on an Android device.

## Setup and use

1. Open EyeScroll and tap **Set up** next to Accessibility.
2. In Android Accessibility settings, enable **EyeScroll voice navigation**. If Android shows **“This service is malfunctioning”**, toggle it off and back on, then return to EyeScroll. If that keeps happening, see [Accessibility keeps disconnecting](#accessibility-keeps-disconnecting).
3. Tap **Start listening**, allow notifications (Android 13+) and grant microphone permission. On first use, keep the phone online while the offline voice model downloads and installs.
4. Say **“hey [agent name]”** to activate command mode. Say **“down”** or **“next”** to swipe up, **“up”** or **“previous”** to swipe down, **“left”**/ **“swipe left”** and **“right”**/ **“swipe right”** for horizontal swipes, or **“tap”**, **“play”**, **“pause”**, **“stop”**, and **“start”** to tap the center. Say **“back”** to go back one step. Say **“open [app name]”** to launch an installed app, **“close [app name]”** to send Back to that app when it is currently open, **“mute”** to mute the ringer, and **“volume up”**/ **“volume down”** to adjust media volume. **“Close all”** returns to Home; Android does not let EyeScroll force-stop all background apps. Say **“bye [agent name]”** to pause. Set the assistant name and command switches in Settings. Use the ongoing notification's **Stop listening** action to stop microphone use.

The ongoing notification reports model download progress, listening state, recognized commands, and unrecognized phrases. The Android microphone privacy indicator should stay on for the entire voice session, then disappear when voice scrolling is stopped.

### AI mode

Connect an OpenAI-compatible provider in Settings, then turn on **AI mode**. Say **“hey [name]”** and a floating voice box appears over the current app, showing what EyeScroll hears as you speak. Ask for anything in your own words.

- Tap the text in the box to correct it, then send it.
- Say **“hey [name]”** again while a task runs to add to it. Say **“stop”** or tap the cross to cancel.
- When a step is not clearly something you asked for, the box asks. Tap **Allow**, or say “hey [name], yes”.
- For requests with more than one part, the box shows a short plan and ticks it off.
- Before saying “done”, EyeScroll compares the final screen with what you asked. If it can't confirm the result, it keeps working, then tells you what it couldn't confirm. Turn this off with **Double-check results**.
- The AI starts planning at the first short pause (0.6 seconds), while EyeScroll still waits to see if you go on. Nothing is tapped before the request is final. If you go on speaking, that plan is dropped, which costs an extra AI call. Turn it off with **Plan while you finish speaking**.
- Steps that could do harm (sending, sharing, paying, deleting, unlabeled buttons, anything in payment or settings screens) get a second AI review first. Turn on **Review every step** to do this for all of them; each review adds a few seconds.
- Turn on **Ask before every step** to approve each tap, swipe and text entry yourself.
- Direct commands such as “down” still work without the wake phrase after the first “hey [name]”, and never go to the provider.

The microphone remains active while voice scrolling is running so EyeScroll can hear your wake and pause phrases. All speech recognition happens on the phone; the app does not record or send audio.

### Recording AI calls

To find out why a request was slow or went wrong, turn on **Settings → Record AI calls** and repeat it. Each request is saved as one JSON file. In **Activity**, tap **Share JSON** on a request, or **Share all**.

A file contains what each recognizer heard, every message to and from the provider with its duration, and what each step changed on screen. It contains text that was on your screen, such as names and messages, so check it before you share it. Calls marked “early” were made while you were still speaking, so their `at_ms` is negative. It never contains audio, screenshots or your API key. The newest 50 are kept until you delete them.

## Bluetooth headphones

When Bluetooth headphones with a microphone are connected, EyeScroll listens through them, and Home shows **Listening through [name]**. Until their microphone is ready, or if they refuse, the phone's microphone is used.

Bluetooth headphones can't play high-quality music and use their microphone at the same time (LE Audio models are the exception), so music and videos play at phone-call quality while EyeScroll is listening. To keep full quality, turn off **Settings → How I hear you → Listen through Bluetooth headphones**.

## Accessibility keeps disconnecting

Seen on Xiaomi, Redmi and POCO phones: the Accessibility switch still says “on”, but EyeScroll is not connected until you turn it off and on. When the phone closes the app, Android marks the service as crashed and reconnects it only by restarting the app. HyperOS blocks that restart unless **Autostart** is allowed.

1. In EyeScroll, open **Settings → Staying connected → Open Autostart** and turn on EyeScroll.
2. In **App info → Battery**, choose **No restrictions**.
3. Optional: let EyeScroll repair the connection itself whenever you open it. Turn on USB debugging (on Xiaomi also **USB debugging (Security settings)**) and run this once from a computer:

```bash
adb shell pm grant com.eyescroll android.permission.WRITE_SECURE_SETTINGS
```

The grant survives restarts and updates, but not uninstalling. It allows changing any protected phone setting; EyeScroll only changes its own Accessibility entry and the main Accessibility switch. Undo it with `adb shell pm revoke` and the same arguments.

**Staying connected** also shows why Android says the app last closed. If it says EyeScroll crashed, that is a bug in the app and not the phone's doing.

## Implementation

- `VoiceEngine` owns the microphone. `UtteranceAssembler` routes that one stream: a Vosk decoder constrained to known commands always listens, and open dictation runs only after the wake phrase.
- `HeadsetMicrophone` requests the microphone of connected Bluetooth headphones and falls back to the phone's.
- `CommandMatcher` compares both results, so “open instagram” still runs when open recognition hears “deepen intern gram”.
- `OnDeviceTranscriber` (Android 13+) feeds the same audio to the phone's offline speech recognizer for full sentences. It starts with the wake phrase, and is started again when it stops at a pause. The text shown while speaking is only replaced by a final result that is clearly the same sentence. Vosk is the fallback.
- `VoiceScrollService` is the foreground service that runs direct commands and the optional LLM agent. `Assistant` holds the state that the UI draws.
- `FloatingVoiceBox` shows `ui/VoiceBox` in an accessibility overlay window. The other screens are in `ui/`, built with Jetpack Compose.
- `LaunchableAppCatalog` builds the command grammar and resolves installed app names.
- `VoiceModelInstaller` downloads and safely extracts the chosen English Vosk model to app-private storage on first use.
- `PrivacyPolicyActivity` presents the in-app privacy policy.
- `EyeScrollSettings` persists command switches, assistant name, provider endpoint/model, and an Android Keystore-encrypted API key.
- `AgentTask` runs one AI request: plan, act, and check. Its design follows [NVIDIA NOCA](https://github.com/NVIDIA/NOCA), scaled down to a phone. The model can name follow-up taps by their label; `AgentTask` runs them without another call if exactly one control has that label and the step is not risky. `EarlyPlan` is a first decision made before the request is final. It keeps the plan, the requirements and the facts seen on earlier screens, and accepts “done” only when the tapped switch visibly flipped or the final check cites evidence that really exists. No NOCA code is used.
- `LlmCommandAgent` makes the model calls: the next action from a fresh accessibility tree, a separate review of risky actions, and the final check. It asks models that support it for low reasoning effort. A malformed reply gets one correction.
- `StepSafety` decides on the phone which steps need a review, and compares the screens before and after a step, so the agent knows what a tap did and never taps a switch back off.
- `Recordings` saves and shares the optional JSON recordings.
- `AccessibilityLink` detects a dropped accessibility service, repairs it when allowed, and opens the phone's Autostart settings.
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
- LLM support is optional and disabled by default. Commands EyeScroll already understands stay on-device. When enabled for a complex task, the request and compact structured accessibility tree (visible labels, element types, coordinates, and hierarchy) are sent to the configured HTTPS provider for each planning step. Risky actions and their target context are sent separately for review; text needed for a form the user explicitly asks to fill may also be sent. Microphone audio and screenshots are never sent. The API key is stored encrypted with Android Keystore.
- Physical-device behavior still needs verification after building the streaming Vosk version, including first-run model download, repeated commands, mic-indicator continuity, stopping, and battery use.
- Before a Play Store submission, choose a permanent package ID, host the privacy policy, finish Play Console declarations, and generate the required listing assets. See `PLAY_STORE_RELEASE.md`.
