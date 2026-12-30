# EyeScroll project handoff

## Goal

Build a Kotlin Android app that scrolls the foreground app vertically without touch. The original use case is hands-free Instagram Reels while cooking, including swiping past sponsored items.

## Current direction: continuous offline voice version

The first prototype used the front camera and MediaPipe Face Landmarker for double-blink detection. The user found camera tracking battery-heavy and reported two field issues: tracking sometimes stopped after reopening the app until the Accessibility service was toggled off/on, and blink detection often needed multiple attempts. The user requested a second version using microphone commands **“up”** and **“down”**. The first voice implementation used Android `SpeechRecognizer`, but the phone's mic privacy indicator repeatedly turned on and off.

Voice commands are gated by a local wake state: say **“hey [agent name]”** to activate commands and **“bye [agent name]”** to pause them. The agent name is configurable and persisted. Both can be spoken alone; a wake phrase followed by a command in the same utterance is also supported. While paused, commands are ignored. Commands EyeScroll already understands are handled locally without LLM requests. Optional LLM mode is disabled by default and uses an OpenAI-compatible HTTPS chat-completions endpoint. For complex tasks it repeatedly sends the current accessibility tree and asks for one next action, then sends risky actions and their target context in a separate safety-review call. After the action runs, EyeScroll captures a fresh tree and asks for the next step. It sends no screenshots or microphone audio. Text needed for an explicitly requested form entry may also be sent. The API key is encrypted with Android Keystore. The microphone must remain active to detect the wake phrase; Vosk processes it on-device.

- Say **“down”** or **“next”**: finger swipe moves upward, advancing to the next feed/reel item.
- Say **“up”** or **“previous”**: finger swipe moves downward, moving toward the previous item.
- Say **“tap”**: a short accessibility gesture taps the center point of the current screen.
- Say **“left”** / **“swipe left”** or **“right”** / **“swipe right”**: sends a horizontal swipe across the screen.
- Say **“play”**, **“pause”**, **“stop”**, or **“start”**: aliases for the center-screen tap. Say **“back”** to perform Android Back once.
- Say **“mute”** to set ringer volume to zero; **“volume up”** / **“volume down”** adjusts media volume.
- Say **“close [app name]”** to send Android Back when that app is currently in front. Android does not let ordinary apps force-stop another app. **“Close all”** returns Home and reports that background apps remain under Android's control.
- “Scroll up/down” and “go up/down” are additional supported phrases. Unrecognized phrases are briefly shown in the ongoing notification to help diagnose recognition issues.
- The mic indicator pattern was traced to `SpeechRecognizer` being a one-shot API: the service starts a new recognition request after each `onResults()` or `onError()`, and Android releases the microphone between requests. This is separate from the foreground service lifecycle. Android's API documentation says it is not intended for continuous recognition.
- Current implementation uses a constrained Vosk grammar with a 16 kHz mono `AudioRecord` stream. Exact “open [app name]” and “close [app name]” requests use unique installed launcher labels locally; ambiguous duplicate labels are omitted, and the app list is refreshed when voice mode starts.
- Wake and pause feedback uses a separate high-importance notification channel so a brief system pop-up can appear over other apps. The app requests notification permission on Android 13 and later.
- LLM mode is optional and disabled by default. When enabled for a complex request, accessibility tree retrieval supports stepwise planning and action verification; screenshots are never taken. Settings and command toggles persist in app-private storage; the LLM key is encrypted with Android Keystore.
- App launching is subject to Android's background activity launch rules. EyeScroll tries the request and reports if Android blocks it; launch behavior must be verified on the user's Android 16 device and may vary by device policy.
- On first use, `VoiceModelInstaller` downloads the official Vosk small US English model (about 40 MB) over HTTPS and extracts it to app-private storage. Later sessions run offline. Audio is not recorded or saved by the app.
- The notification reports model download progress, continuous listening state, and the most recently recognized direction.
- Accessibility setup status distinguishes enabled-in-settings from connected-to-the-process. If enabled but disconnected, `AccessibilityLink` waits for Android to connect it, repairs it if the app holds `WRITE_SECURE_SETTINGS`, and otherwise directs the user to Accessibility settings.

## Voice in LLM mode (December 2026)

LLM mode used to replace the constrained grammar with open-vocabulary decoding for everything, including the wake phrase, which is why “open instagram” came out as other words. Both decoders now hear the same audio. Measured with synthetic US, UK and Scottish voices (72 command clips per condition) using the 40 MB US model:

| | Before | Now |
| --- | --- | --- |
| Commands run correctly, clean audio | 34 / 72 | 72 / 72 |
| Commands run correctly, with noise | 7 / 72 | 69 / 72 |

These are synthetic voices, so expect real-world numbers to differ. The 128 MB `vosk-model-en-us-0.22-lgraph` was tried and rejected: it needed about five times the CPU and would not keep up on a phone.

## Accessibility disconnects on HyperOS (December 2026)

Reported on a POCO X6, HyperOS 3.0.302.0, Android 16: after a day or so the service is enabled but not connected.

- In Android 16's `AccessibilityServiceConnection`, the death of the app's process puts the service on a crashed list. `AccessibilityManagerService` skips crashed services when binding. An entry is cleared when the restarted service connects, when the service is switched off, or when the app is updated.
- Reports from other HyperOS users say that the restart is refused while Autostart is off, that battery settings alone do not help, and that `accessibility_enabled` may also be set to 0.
- Not yet confirmed on the user's phone: that this is the cause, that the Autostart status can be read there (app operation 10008), and that the repair works. **Settings → Staying connected** shows the last exit reason. `adb shell dumpsys accessibility` shows the crashed list.

## NOCA-style agent (December 2026)

Taken from NOCA: a plan of outcomes, requirements fixed by the request, a ledger of facts, approvals for one exact action, an assessor whose evidence the controller verifies, and one correction for malformed replies. Left out because they do not fit a phone: sandboxes and virtual machines, parallel steps, browser and terminal tools, MCP servers, and tasks that survive a restart.

## Misheard sentences and slow requests (30 December 2026)

Reported with a 70 second screen recording of six attempts at “send this reel to pranav” (name changed), and screenshots of “like this reel” taking 11 AI calls and about two minutes without liking it.

- In three of six attempts the phone's recognizer had a better sentence on screen (“send this real to pranav”), its final result came back empty, and the app submitted Vosk's guess (“send in israel to grandeur”).
- The phone's recognizer was opened only at Vosk's first word, with the last 1.5 seconds of audio. Vosk's first word came up to 3 seconds late, so the start or all of the sentence was lost.
- Three recognizer errors in a row switched it off until voice mode was restarted. It now rests for a minute.
- The planner answered “done” together with the tap still to do. The tap was dropped, the final check failed, and the agent then tapped Like four times, which may have switched it on and off. Every tap also cost a review call.
- Not verified on the phone: why the final result is empty, and whether Instagram reports the liked state as `selected`. Recordings (`phone_log`, and the “Step” events) answer both.

## Speed compared with OpenAI's Skydive (30 December 2026)

The user compared EyeScroll with Skydive. Joyride, an unofficial Android port, shows how that works: one WebRTC session to a private ChatGPT endpoint, with live audio and screen video going in and commands coming out. EyeScroll sends a separate request per decision and needs the finished sentence first. No public Skydive API was found.

The user chose to speed up the current design first: planning at the first pause, follow-up steps named by label, shorter replies, a connection opened at the wake phrase, and waiting for the screen to settle (0.4 seconds or more) instead of a fixed 0.85 seconds. Step times have not been measured on the phone; recordings show them. A separate live mode with an official realtime API is the next option. It would send live audio and screen images to the provider.

## Architecture

The lists below predate the Compose UI in places. The README's Implementation section is current.


- `app/src/main/java/com/eyescroll/MainActivity.kt`: start/stop voice mode, request microphone permission, show Accessibility connection and microphone status, and provide scroll test buttons.
- `app/src/main/java/com/eyescroll/VoiceScrollService.kt`: foreground microphone service, local command recognition, configurable wake gate, stepwise LLM planning plus per-action review, command-toggle enforcement, and Stop notification action. Open-vocabulary Vosk mode is used when LLM is enabled.
- `app/src/main/java/com/eyescroll/LaunchableAppCatalog.kt`: discovers unique launcher labels and builds the constrained Vosk phrase grammar when LLM mode is off.
- `app/src/main/java/com/eyescroll/VoiceModelInstaller.kt`: first-run model download, safe ZIP extraction, and validation.
- `app/src/main/java/com/eyescroll/PrivacyPolicyActivity.kt`: in-app privacy policy screen.
- `app/src/main/java/com/eyescroll/EyeScrollSettings.kt`: persisted agent name, per-command toggles, LLM settings, and encrypted API key.
- `app/src/main/java/com/eyescroll/LlmCommandAgent.kt`: OpenAI-compatible one-step planner and separate per-action safety review.
- `app/src/main/java/com/eyescroll/AgentConsoleStore.kt`: bounded in-memory sessions for showing raw planner/reviewer replies in the Console tab.
- `app/src/main/java/com/eyescroll/ScrollAccessibilityService.kt`: accessibility binding state, structured tree capture, node actions, gestures, Back/Home, and system-panel actions for optional LLM use.
- `app/src/main/AndroidManifest.xml`: Internet/model-download, microphone foreground-service, notification, and audio-settings declarations; user-enabled accessibility service; and narrow launcher-intent package visibility query.
- `app/src/main/res/xml/accessibility_service.xml`: requests window-state and content-change events, window content access, and gesture dispatch. The structured tree is retrieved only for complex tasks when LLM mode is enabled. Android Settings shows “EyeScroll voice navigation”.
- `app/src/main/res/values/strings.xml`: accessibility disclosure and in-app privacy policy text.
- `store-assets/eyescroll-icon-512.png`: Play listing icon source asset.

## Build setup

- Compile/target SDK: 36 (Android 16)
- Minimum SDK: 28
- Android Gradle Plugin: 8.10.1
- Gradle wrapper: 8.11.1
- Kotlin Gradle Plugin: 2.2.21
- Java and Kotlin bytecode target: 17
- Build command: `./gradlew assembleDebug`
- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`

The earlier camera version built successfully after changing the MediaPipe dependency from nonexistent `0.10.22` to `0.10.21` and aligning JVM targets at 17. Build and verify the current local-command version, including the high-priority wake-state notifications.

## Physical-device test checklist

1. Install the debug APK from Android Studio or with ADB. A direct install avoids the Android 16 Play Protect block encountered when downloading an APK through WhatsApp; the block is associated with internet-sideloaded apps that declare Accessibility access.
2. Enable USB debugging and authorize the computer if using ADB. Verify `adb devices -l` shows the physical phone, not only an emulator.
3. In EyeScroll, enable **EyeScroll voice navigation**. Confirm the status says Accessibility is connected, not merely enabled.
4. Start voice scrolling, allow notification permission (Android 13+) and microphone permission, and stay online for the first Vosk model download.
5. Test local commands (`down`, `swipe left`, `tap`, `volume up`, `open Instagram`) and the configured `hey [name]`/`bye [name]` gating. Confirm the transient pop-up appears over another app.
6. Stop from the ongoing notification and verify the microphone indicator disappears.
7. If Android reports **“This service is malfunctioning”**, capture `adb logcat` around the failure and check whether the service reconnects after toggling it off/on.

## Known risks / follow-up

- The small Vosk model needs about 40 MB of download/storage and roughly 300 MB of runtime memory. Continuous microphone capture uses battery; compare it against the old camera version during normal use.
- Google Play Accessibility disclosure and consent UI is present. EyeScroll is not designated as an accessibility tool; complete the Play Console Accessibility declaration and provide the required listing explanation and review video before submission.
- A privacy policy draft and release checklist are in `PRIVACY_POLICY.md` and `PLAY_STORE_RELEASE.md`. The policy still needs a public HTTPS URL and developer contact on the listing.
- A draft store listing and Accessibility API explanation are in `STORE_LISTING_DRAFT.md`; add real screenshots, support contact, and complete the Play Console declarations before submitting.
- Verify optional LLM mode on a physical device against the configured provider; confirm the fresh-tree/action-review loop works and disabled command toggles are respected. Some app screens do not expose useful accessibility nodes, and protected screens may block inspection or actions.
- Accessibility service reported as malfunctioning on the user's prior installation. Connection tracking and `onUnbind` cleanup were added, but the reported condition still needs device logs and a repeat test to determine root cause.
- Diagnostic logs were added to `ScrollAccessibilityService` for `onServiceConnected`, `onInterrupt`, `onUnbind`, `onDestroy`, accessibility-event types, gesture acceptance, gesture completion/cancellation, and dispatch exceptions. The dashboard's connected flag is only based on the last in-process `onServiceConnected` callback; logs are needed to determine whether Android subsequently disconnects or reports a crash.
- The user supplied `/Users/akshay/Downloads/WhatsApp Video 2026-12-06 at 10.33.25.mp4` for earlier microphone debugging. Inspection found it contains only AAC audio and no video track, so the visible Android UI/error could not be reviewed.
- The system shell in the assistant workspace blocks Gradle's local lock socket and ADB's local server socket. The user has successfully run Gradle builds in their own terminal; use their build output and physical-device logs to continue.
