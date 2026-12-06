# EyeScroll project handoff

## Goal

Build a Kotlin Android app that scrolls the foreground app vertically without touch. The original use case is hands-free Instagram Reels while cooking, including swiping past sponsored items.

## Current direction: continuous offline voice version

The first prototype used the front camera and MediaPipe Face Landmarker for double-blink detection. The user found camera tracking battery-heavy and reported two field issues: tracking sometimes stopped after reopening the app until the Accessibility service was toggled off/on, and blink detection often needed multiple attempts. The user requested a microphone-based version. Android `SpeechRecognizer` was replaced by Vosk streaming after the phone's mic privacy indicator repeatedly turned on and off. This experimental ASR change replaces Vosk with Sherpa-ONNX because the user reports poor transcription for phrases such as “open chat of Rahul.” Git branch creation is currently unavailable in the agent workspace because `.git` is read-only; the working tree contains the Sherpa changes and the user can create `sherpa-onnx-asr` locally.

Voice commands are gated by a local wake state: say **“hey [agent name]”** to activate commands and **“bye [agent name]”** to pause them. The agent name is configurable and persisted. Both can be spoken alone; a wake phrase followed by a command in the same utterance is also supported. While paused, commands are ignored. Commands EyeScroll already understands are handled locally without LLM requests. Optional LLM mode is disabled by default and uses an OpenAI-compatible HTTPS chat-completions endpoint. For complex tasks it repeatedly sends the current accessibility tree and asks for one next action, then sends that action and its target context in a separate safety-review call. After the action runs, EyeScroll captures a fresh tree and asks for the next step. It sends no screenshots or microphone audio. Text needed for an explicitly requested form entry may also be sent. The API key is encrypted with Android Keystore. The microphone must remain active to detect the wake phrase; Sherpa-ONNX processes it on-device.

- Say **“down”** or **“next”**: finger swipe moves upward, advancing to the next feed/reel item.
- Say **“up”** or **“previous”**: finger swipe moves downward, moving toward the previous item.
- Say **“tap”**: a short accessibility gesture taps the center point of the current screen.
- Say **“left”** / **“swipe left”** or **“right”** / **“swipe right”**: sends a horizontal swipe across the screen.
- Say **“play”**, **“pause”**, **“stop”**, or **“start”**: aliases for the center-screen tap. Say **“back”** to perform Android Back once.
- Say **“mute”** to set ringer volume to zero; **“volume up”** / **“volume down”** adjusts media volume.
- Say **“close [app name]”** to send Android Back when that app is currently in front. Android does not let ordinary apps force-stop another app. **“Close all”** returns Home and reports that background apps remain under Android's control.
- “Scroll up/down” and “go up/down” are additional supported phrases. Unrecognized phrases are briefly shown in the ongoing notification to help diagnose recognition issues.
- The mic indicator pattern was traced to `SpeechRecognizer` being a one-shot API: the service starts a new recognition request after each `onResults()` or `onError()`, and Android releases the microphone between requests. This is separate from the foreground service lifecycle. Android's API documentation says it is not intended for continuous recognition.
- The current experimental implementation uses Sherpa-ONNX streaming Zipformer2 with a 16 kHz mono `AudioRecord` stream. It handles each recognized utterance after endpoint detection. Exact “open [app name]” and “close [app name]” requests use unique installed launcher labels locally; ambiguous duplicate labels are omitted, and the app list is refreshed when voice mode starts.
- Wake and pause feedback uses a separate high-importance notification channel so a brief system pop-up can appear over other apps. The app requests notification permission on Android 13 and later.
- LLM mode is optional and disabled by default. When enabled for a complex request, accessibility tree retrieval supports stepwise planning and action verification; screenshots are never taken. Settings and command toggles persist in app-private storage; the LLM key is encrypted with Android Keystore.
- App launching is subject to Android's background activity launch rules. EyeScroll tries the request and reports if Android blocks it; launch behavior must be verified on the user's Android 16 device and may vary by device policy.
- On first use, `VoiceModelInstaller` downloads the four required Sherpa-ONNX English model files (about 73 MB total) from Hugging Face over HTTPS to app-private storage. Later sessions run offline. Audio is not recorded or saved by the app.
- The notification reports model download progress, continuous listening state, and the most recently recognized direction.
- Accessibility setup status distinguishes enabled-in-settings from connected-to-the-process. If enabled but disconnected, the app directs the user back to Accessibility settings to reconnect.

## Architecture

- `app/src/main/java/com/eyescroll/MainActivity.kt`: start/stop voice mode, request microphone permission, show Accessibility connection and microphone status, and provide scroll test buttons.
- `app/src/main/java/com/eyescroll/VoiceScrollService.kt`: foreground microphone service, Sherpa-ONNX streaming recognition, configurable wake gate, stepwise LLM planning plus per-action review, command-toggle enforcement, and Stop notification action.
- `app/src/main/java/com/eyescroll/LaunchableAppCatalog.kt`: discovers unique launcher labels for local app commands and LLM actions.
- `app/src/main/java/com/eyescroll/VoiceModelInstaller.kt`: first-run download and validation for the four Sherpa-ONNX model files.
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
4. Start voice scrolling, allow notification permission (Android 13+) and microphone permission, and stay online for the first Sherpa-ONNX model download (about 73 MB).
5. Test local commands (`down`, `swipe left`, `tap`, `volume up`, `open Instagram`) and the configured `hey [name]`/`bye [name]` gating. Confirm the transient pop-up appears over another app.
6. Stop from the ongoing notification and verify the microphone indicator disappears.
7. If Android reports **“This service is malfunctioning”**, capture `adb logcat` around the failure and check whether the service reconnects after toggling it off/on.

## Known risks / follow-up

- The Sherpa-ONNX model needs about 73 MB of download/storage. Runtime memory, battery use, and recognition quality (especially names such as “Rahul”) need physical-device evaluation.
- Google Play Accessibility disclosure and consent UI is present. EyeScroll is not designated as an accessibility tool; complete the Play Console Accessibility declaration and provide the required listing explanation and review video before submission.
- A privacy policy draft and release checklist are in `PRIVACY_POLICY.md` and `PLAY_STORE_RELEASE.md`. The policy still needs a public HTTPS URL and developer contact on the listing.
- A draft store listing and Accessibility API explanation are in `STORE_LISTING_DRAFT.md`; add real screenshots, support contact, and complete the Play Console declarations before submitting.
- Verify optional LLM mode on a physical device against the configured provider; confirm the fresh-tree/action-review loop works and disabled command toggles are respected. Some app screens do not expose useful accessibility nodes, and protected screens may block inspection or actions.
- Accessibility service reported as malfunctioning on the user's prior installation. Connection tracking and `onUnbind` cleanup were added, but the reported condition still needs device logs and a repeat test to determine root cause.
- Diagnostic logs were added to `ScrollAccessibilityService` for `onServiceConnected`, `onInterrupt`, `onUnbind`, `onDestroy`, accessibility-event types, gesture acceptance, gesture completion/cancellation, and dispatch exceptions. The dashboard's connected flag is only based on the last in-process `onServiceConnected` callback; logs are needed to determine whether Android subsequently disconnects or reports a crash.
- The user supplied `/Users/akshay/Downloads/WhatsApp Video 2026-12-06 at 10.33.25.mp4` for earlier microphone debugging. Inspection found it contains only AAC audio and no video track, so the visible Android UI/error could not be reviewed.
- The system shell in the assistant workspace blocks Gradle's local lock socket and ADB's local server socket. The user has successfully run Gradle builds in their own terminal; use their build output and physical-device logs to continue.
