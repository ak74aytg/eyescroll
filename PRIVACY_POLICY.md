# EyeScroll Privacy Policy

Last updated: December 6, 2026

EyeScroll provides hands-free screen gestures, app navigation, and audio controls using spoken commands. Optional LLM mode can plan complex spoken requests.

## Microphone and speech recognition

When voice scrolling is active, EyeScroll captures microphone audio and processes it on the device using Vosk. Say “hey [agent name]” to activate commands and “bye [agent name]” to pause them. While paused, other recognized phrases are ignored; the microphone remains active to detect the wake phrase. Audio is not recorded to a file or sent to a speech-recognition server. Voice commands are processed locally. The most recent status may appear in EyeScroll's ongoing notification.

## Voice model download

The first voice session downloads the English speech model from `alphacephei.com` over HTTPS. The model is stored in EyeScroll's app-private storage and used for later offline sessions. The download host may receive standard network connection information, such as the device IP address. EyeScroll does not send microphone audio with this download. Uninstall EyeScroll or clear its app data to remove the model.

## Accessibility service

If enabled, EyeScroll uses Android Accessibility to send horizontal or vertical swipes, center-screen taps, or system Back/Home actions after supported voice commands. “Back” sends one Android Back action. “Close [app name]” sends Back when the named app is currently open. “Close all” returns to Home; Android does not let EyeScroll force-stop apps in the background. When optional LLM mode is enabled for a complex request, EyeScroll reads visible accessibility labels and sends those labels plus the text command to the HTTPS endpoint configured by the user. Audio and screenshots are not sent. With LLM mode off, screen labels are not read for command planning. Accessibility can be disabled in Android Settings at any time.

## Collection, sharing, and retention

EyeScroll has no account, advertising, analytics, or tracking features. It does not store voice recordings, transcripts, or screen content in app storage. The API key is encrypted on-device using Android Keystore. If LLM mode is enabled, the spoken command and visible accessibility labels for a complex task are sent to the user-configured endpoint; that provider handles submitted data under its own terms and retention policy. The local speech model remains on the device until app data is cleared or the app is uninstalled.

## Children

EyeScroll is not designed for children under 13.

## Contact

For privacy questions, use the developer contact shown on the EyeScroll Google Play listing. Before publication, the developer must host this policy at a publicly accessible HTTPS webpage and keep the listing contact information current.
