# Google Play listing draft

## App name

EyeScroll

## Short description

Hands-free scrolling and center-screen tapping with private, offline voice commands.

## Full description

Scroll vertically through the app on screen using simple spoken commands. EyeScroll is designed for moments when your hands are busy.

Say “hey bobby” to activate voice commands, then say “down” or “next” to move to the next item, “up” or “previous” to go back, or “tap” to tap the screen center. Say “bye bobby” to pause commands. “Scroll up” and “scroll down” are also supported.
Say “tap” to tap the center of the current screen.

Speech recognition runs on your phone with an offline Vosk model. The first use downloads the English model (about 40 MB). EyeScroll does not save voice recordings or send microphone audio to a speech-recognition server.

EyeScroll uses Android Accessibility to perform a vertical swipe or a center-screen tap in the app currently on screen after you speak a supported command. It does not read screen text or page content. You enable this service in Android Settings and can turn it off at any time.

Requires microphone permission and Android Accessibility service access. Some apps may handle swipe gestures differently.

## Accessibility API explanation for Play Console

EyeScroll uses AccessibilityService to dispatch a vertical swipe or a center-screen tap in the currently foreground app after a user speaks the matching supported command. The service receives window-state events for connection tracking and does not inspect window contents, text, or nodes. The user enables the service in Android Settings, sees an in-app disclosure before setup, and can disable the service at any time.
