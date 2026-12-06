# Google Play listing draft

## App name

EyeScroll

## Short description

Hands-free scrolling with private, offline voice commands.

## Full description

Control the app on screen using simple spoken commands. EyeScroll is designed for moments when your hands are busy.

Set a custom assistant name and say “hey [name]” to activate voice commands, then say “down” or “next” to move to the next item, “up” or “previous” to go back, “left” or “right” for horizontal swipes, or “tap” to tap the screen center. “Play”, “pause”, “stop”, and “start” also tap the screen center. Say “back” to go back one step. Voice commands can launch installed apps, send Back to the app currently open, mute the ringer, or adjust media volume. Say “bye [name]” to pause commands.

Speech recognition runs on your phone with an offline Vosk model. Optional LLM support is disabled by default; when enabled for complex tasks, command text and visible accessibility labels are sent to your configured HTTPS provider for planning and safety review. Audio and screenshots are not sent. The first use downloads the English model (about 40 MB). EyeScroll processes commands locally and does not save voice recordings or send microphone audio to a server.

EyeScroll uses Android Accessibility to send horizontal or vertical swipes, a center-screen tap, or system Back/Home actions. It reads visible accessibility labels only when optional LLM mode is enabled for a complex request. You enable this service in Android Settings and can turn it off at any time. Android does not allow EyeScroll to force-stop other apps; “close all” returns to Home.

Requires microphone permission and Android Accessibility service access. Some apps may handle swipe gestures differently.

## Accessibility API explanation for Play Console

EyeScroll uses AccessibilityService to dispatch swipes, a center-screen tap, or system Back/Home actions after a user speaks a supported command. The service receives window-state and content-change events. It does not inspect screen text for direct commands; optional LLM mode reads visible labels only for complex requests. The user enables the service in Android Settings, sees an in-app disclosure, and can disable the service at any time.
