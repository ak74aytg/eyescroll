# EyeScroll Privacy Policy

Last updated: December 30, 2026

EyeScroll provides hands-free screen gestures, app navigation, and audio controls using spoken commands. Optional LLM mode can plan complex spoken requests.

## Microphone and speech recognition

When voice scrolling is active, EyeScroll captures microphone audio and processes it on the device using Vosk and, for LLM requests on Android 13 or later, the on-device speech recognizer built into the phone. Say “hey [agent name]” to activate commands and “bye [agent name]” to pause them. While paused, other recognized phrases are ignored; the microphone remains active to detect the wake phrase. Audio is not recorded to a file or sent to a speech-recognition server. Voice commands are processed locally. The most recent status may appear in EyeScroll's ongoing notification.

## Voice model download

The first voice session downloads the English speech model you selected from `alphacephei.com` over HTTPS. The model is stored in EyeScroll's app-private storage and used for later offline sessions. The download host may receive standard network connection information, such as the device IP address. EyeScroll does not send microphone audio with this download. Uninstall EyeScroll or clear its app data to remove the model.

## Accessibility service

If enabled, EyeScroll uses Android Accessibility to send voice-requested gestures, taps, text entry, and navigation actions. “Back” sends one Android Back action. “Close [app name]” sends Back when the named app is currently open. “Close all” returns to Home; Android does not let EyeScroll force-stop apps in the background. When optional LLM mode is enabled for a complex request, EyeScroll reads a structured accessibility tree and sends the spoken request, visible labels, element types, screen coordinates, and hierarchy to the HTTPS endpoint configured by the user while planning each step. Proposed actions that could have a lasting effect, such as sending, paying, or deleting, are sent separately with their target context for review; you can turn this on for every action. Text needed for a form the user explicitly asks it to fill may also be sent. Audio and screenshots are not sent. With LLM mode off, the tree is not read for command planning. Accessibility can be disabled in Android Settings at any time.

## Collection, sharing, and retention

In LLM mode, a request is transcribed only after you say the wake phrase or tap the microphone. The app then opens a connection to your provider, without sending any content yet. To answer sooner, EyeScroll may send your request and the screen description at a short pause, before you have finished speaking; nothing is done on your phone until the request is final, and you can turn this off with “Plan while you finish speaking”. The request sent to your endpoint includes alternative transcriptions of the same speech, anything you add while it is working, and your last three requests in this session with their results. While a request runs, notes taken from earlier screens, such as a name or a price, are sent with each step. The final screen and the steps taken are sent once more to check the result, unless you turn that off. EyeScroll has no account, advertising, analytics, or tracking features. It does not store voice recordings, and by default it does not store transcripts or screen content in app storage. If you turn on “Record AI calls” (off by default), EyeScroll also saves each AI request as a JSON file in app-private storage: the transcripts, everything sent to and received from your provider, including text that was on your screen, and what each step did. These files contain no audio, screenshots, or API key, are never sent anywhere by EyeScroll itself, and are kept until you delete them, clear app data, or uninstall; only the newest 50 are kept. If you share them, the people and apps you choose receive that content. The API key is encrypted on-device using Android Keystore. If LLM mode is enabled, the spoken request, structured accessibility tree, proposed actions, target context, and any requested form-entry text are sent to the user-configured endpoint; that provider handles submitted data under its own terms and retention policy. The local speech model remains on the device until app data is cleared or the app is uninstalled.

## Children

EyeScroll is not designed for children under 13.

## Contact

For privacy questions, use the developer contact shown on the EyeScroll Google Play listing. Before publication, the developer must host this policy at a publicly accessible HTTPS webpage and keep the listing contact information current.
