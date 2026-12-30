# Google Play listing draft

## App name

EyeScroll

## Short description

Hands-free scrolling with private, offline voice commands.

## Full description

Control the app on screen using simple spoken commands. EyeScroll is designed for moments when your hands are busy.

Set a custom assistant name and say “hey [name]” to activate voice commands, then say “down” or “next” to move to the next item, “up” or “previous” to go back, “left” or “right” for horizontal swipes, or “tap” to tap the screen center. “Play”, “pause”, “stop”, and “start” also tap the screen center. Say “back” to go back one step. Voice commands can launch installed apps, send Back to the app currently open, mute the ringer, or adjust media volume. Say “bye [name]” to pause commands.

Speech recognition runs on your phone with an offline Vosk model. Optional LLM support is disabled by default; direct commands EyeScroll understands stay on-device. For complex tasks, when enabled, the spoken request and structured accessibility tree (visible labels, element types, coordinates, and hierarchy) are sent to your configured HTTPS provider one step at a time. Proposed actions with a lasting effect, such as sending or paying, are sent separately for review; text needed for a form you explicitly request may also be sent. Audio and screenshots are not sent. The first use downloads the English model (about 40 MB). EyeScroll does not save voice recordings or send microphone audio to a server.

EyeScroll uses Android Accessibility for voice-requested swipes, taps, text entry, and navigation. It reads a structured accessibility tree only when optional LLM mode is enabled for a complex request. Screen support depends on which elements an app exposes to Android Accessibility; protected or inaccessible views cannot be controlled. You enable this service in Android Settings and can turn it off at any time. Android does not allow EyeScroll to force-stop other apps; “close all” returns to Home.

Requires microphone permission and Android Accessibility service access. Some apps may handle swipe gestures differently.

## Accessibility API explanation for Play Console

EyeScroll uses AccessibilityService to dispatch voice-requested gestures and navigation. The service receives window-state and content-change events. It does not inspect screen content for direct commands; optional LLM mode reads the structured accessibility tree to plan a complex request one step at a time and to verify proposed actions with a lasting effect. The user enables the service in Android Settings, sees an in-app disclosure, and can disable the service at any time.
