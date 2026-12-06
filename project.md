# EyeScroll project handoff

## Goal

Build a Kotlin Android app that scrolls the foreground app vertically without touch. The original use case is hands-free Instagram Reels while cooking, including swiping past sponsored items.

## Current direction: continuous offline voice version

The first prototype used the front camera and MediaPipe Face Landmarker for double-blink detection. The user found camera tracking battery-heavy and reported two field issues: tracking sometimes stopped after reopening the app until the Accessibility service was toggled off/on, and blink detection often needed multiple attempts. The user requested a second version using microphone commands **“up”** and **“down”**. The first voice implementation used Android `SpeechRecognizer`, but the phone's mic privacy indicator repeatedly turned on and off.

Voice commands are gated by a local wake state: say **“hey bobby”** to activate commands and **“bye bobby”** to pause them. Both can be spoken alone; a wake phrase followed by a command in the same utterance is also supported. While paused, scroll, tap, and app-launch commands are ignored. The microphone must remain active to detect the wake phrase; Vosk processes it on-device.

- Say **“down”** or **“next”**: finger swipe moves upward, advancing to the next feed/reel item.
- Say **“up”** or **“previous”**: finger swipe moves downward, moving toward the previous item.
- Say **“tap”**: a short accessibility gesture taps the center point of the current screen.
- “Scroll up/down” and “go up/down” are additional supported phrases. Unrecognized phrases are briefly shown in the ongoing notification to help diagnose recognition issues.
- The mic indicator pattern was traced to `SpeechRecognizer` being a one-shot API: the service starts a new recognition request after each `onResults()` or `onError()`, and Android releases the microphone between requests. This is separate from the foreground service lifecycle. Android's API documentation says it is not intended for continuous recognition.
- Current implementation uses Vosk's streaming `SpeechService` with a 16 kHz mono `AudioRecord` stream and a constrained grammar covering scroll, `tap`, and app-launch commands. The foreground service remains alive and keeps one microphone capture active until stopped or capture fails.
- At voice-session startup, the app adds unique installed launcher app labels to Vosk's grammar. Say **“open Instagram”** (substitute the installed app's launcher name) to request that app's launch. Ambiguous duplicate labels are omitted; EyeScroll itself is excluded. The app list is refreshed when voice mode starts, so newly installed apps require restarting voice mode.
- App launching is subject to Android's background activity launch rules. EyeScroll tries the request and reports if Android blocks it; launch behavior must be verified on the user's Android 16 device and may vary by device policy.
- On first use, `VoiceModelInstaller` downloads the official Vosk small US English model (about 40 MB) over HTTPS and extracts it to app-private storage. Later sessions run offline. Audio is not recorded or saved by the app.
- The notification reports model download progress, continuous listening state, and the most recently recognized direction.
- Accessibility setup status distinguishes enabled-in-settings from connected-to-the-process. If enabled but disconnected, the app directs the user back to Accessibility settings to reconnect.

## Architecture

- `app/src/main/java/com/eyescroll/MainActivity.kt`: start/stop voice mode, request microphone permission, show Accessibility connection and microphone status, and provide scroll test buttons.
- `app/src/main/java/com/eyescroll/VoiceScrollService.kt`: foreground microphone service, continuous Vosk stream, command aliases, recognition feedback, and Stop notification action.
- `app/src/main/java/com/eyescroll/LaunchableAppCatalog.kt`: discovers launcher app labels, filters ambiguous names, and builds the Vosk grammar and explicit launch intents.
- `app/src/main/java/com/eyescroll/VoiceModelInstaller.kt`: first-run model download, safe ZIP extraction, and validation.
- `app/src/main/java/com/eyescroll/PrivacyPolicyActivity.kt`: in-app privacy policy screen.
- `app/src/main/java/com/eyescroll/ScrollAccessibilityService.kt`: accessibility binding state plus vertical swipes and a center-screen tap in the current foreground app.
- `app/src/main/AndroidManifest.xml`: Internet/model-download, microphone foreground-service declarations, user-enabled accessibility service, and narrow launcher-intent package visibility query.
- `app/src/main/res/xml/accessibility_service.xml`: requests window-state events and gesture dispatch; explicitly does not retrieve window contents.
- `app/src/main/res/values/strings.xml`: Play-required Accessibility disclosure and in-app privacy policy text.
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

The earlier camera version built successfully after changing the MediaPipe dependency from nonexistent `0.10.22` to `0.10.21` and aligning JVM targets at 17. The camera implementation and dependency have since been removed. The current Play-prep version has not yet been built or tested on a physical device; run the build in the user's terminal, then verify first-run model download and stable streaming capture.

## Physical-device test checklist

1. Install the debug APK from Android Studio or with ADB. A direct install avoids the Android 16 Play Protect block encountered when downloading an APK through WhatsApp; the block is associated with internet-sideloaded apps that declare Accessibility access.
2. Enable USB debugging and authorize the computer if using ADB. Verify `adb devices -l` shows the physical phone, not only an emulator.
3. In EyeScroll, enable **EyeScroll vertical scrolling**. Confirm the status says Accessibility is connected, not merely enabled.
4. Start voice scrolling and grant `RECORD_AUDIO` when asked. On first use, stay online until the model finishes downloading. Confirm the microphone privacy indicator remains on continuously and the notification says it is listening offline.
5. Say “down” before waking and confirm it is ignored. Say “hey bobby”, then test “down”, “up”, “tap”, and “open [app name]”. Say “bye bobby” and confirm commands are ignored again. Also try “hey bobby down” in one utterance.
6. Say “tap” and verify that the center of the current screen receives one tap.
7. Say “open [an installed app name]” and verify the target app opens. If it does not, check the notification status and Android logcat for a background activity launch block.
8. Stop from the ongoing notification and verify the microphone indicator disappears.
9. If Android reports **“This service is malfunctioning”**, capture `adb logcat` around the failure and check whether the service reconnects after toggling it off/on.

## Known risks / follow-up

- The small Vosk model needs about 40 MB of download/storage and roughly 300 MB of runtime memory. Continuous microphone capture uses battery; compare it against the old camera version during normal use.
- Google Play Accessibility disclosure and consent UI is present. EyeScroll is not designated as an accessibility tool; complete the Play Console Accessibility declaration and provide the required listing explanation and review video before submission.
- A privacy policy draft and release checklist are in `PRIVACY_POLICY.md` and `PLAY_STORE_RELEASE.md`. The policy still needs a public HTTPS URL and developer contact on the listing.
- A draft store listing and Accessibility API explanation are in `STORE_LISTING_DRAFT.md`; add real screenshots, support contact, and complete the Play Console declarations before submitting.
- Fixed English phrases only; no settings for language, sensitivity, or command customization yet.
- Accessibility service reported as malfunctioning on the user's prior installation. Connection tracking and `onUnbind` cleanup were added, but the reported condition still needs device logs and a repeat test to determine root cause.
- Diagnostic logs were added to `ScrollAccessibilityService` for `onServiceConnected`, `onInterrupt`, `onUnbind`, `onDestroy`, accessibility-event types, gesture acceptance, gesture completion/cancellation, and dispatch exceptions. The dashboard's connected flag is only based on the last in-process `onServiceConnected` callback; logs are needed to determine whether Android subsequently disconnects or reports a crash.
- The user supplied `/Users/akshay/Downloads/WhatsApp Video 2026-12-06 at 10.33.25.mp4` for earlier microphone debugging. Inspection found it contains only AAC audio and no video track, so the visible Android UI/error could not be reviewed.
- The system shell in the assistant workspace blocks Gradle's local lock socket and ADB's local server socket. The user has successfully run Gradle builds in their own terminal; use their build output and physical-device logs to continue.
