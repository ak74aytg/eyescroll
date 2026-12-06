# EyeScroll Privacy Policy

Last updated: December 6, 2026

EyeScroll provides hands-free vertical scrolling and center-screen tapping using spoken commands.

## Microphone and speech recognition

When voice scrolling is active, EyeScroll captures microphone audio and processes it on the device using Vosk. Say “hey bobby” to activate commands and “bye bobby” to pause them. While paused, other recognized phrases are ignored; the microphone remains active to detect the wake phrase. Audio is not recorded to a file, sent to a speech-recognition server, or retained after processing. Recognition runs only after the user starts voice scrolling. The most recent recognized or unrecognized phrase may appear in the ongoing notification while command mode is active.

## Voice model download

The first voice session downloads the English speech model from `alphacephei.com` over HTTPS. The model is stored in EyeScroll's app-private storage and used for later offline sessions. The download host may receive standard network connection information, such as the device IP address. EyeScroll does not send microphone audio with this download. Uninstall EyeScroll or clear its app data to remove the model.

## Accessibility service

If enabled, EyeScroll uses Android Accessibility to send a vertical swipe or a tap at the center of the currently open app after a recognized voice command. The in-app test controls can also send a swipe when you use them. The service receives window-state notifications but does not inspect their contents or use them to make scrolling decisions. It does not read screen text, inspect page contents, or send accessibility data to a server. Accessibility can be disabled in Android Settings at any time.

## Collection, sharing, and retention

EyeScroll has no account, advertising, analytics, or tracking features. It does not store voice recordings, transcripts, or screen content in app storage. The latest phrase may be shown in the system notification while voice mode is active. The local speech model remains on the device until app data is cleared or the app is uninstalled. EyeScroll does not share user data with other parties.

## Children

EyeScroll is not designed for children under 13.

## Contact

For privacy questions, use the developer contact shown on the EyeScroll Google Play listing. Before publication, the developer must host this policy at a publicly accessible HTTPS webpage and keep the listing contact information current.
