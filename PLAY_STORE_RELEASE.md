# Play Store release checklist

This project is prepared for a future Play Console submission, but it is not ready to upload until the remaining items below are completed and tested.

## Implemented in the project

- Targets Android 16 / API 36, as required for new mobile submissions from August 31, 2026.
- Adds an in-app, affirmative Accessibility disclosure before opening Accessibility settings or using the test-scroll controls.
- Includes a privacy policy screen and a matching draft policy at `PRIVACY_POLICY.md`.
- Adds an adaptive launcher icon, a 512×512 Play listing icon at `store-assets/eyescroll-icon-512.png`, and a release version (`versionCode` 2, `versionName` 1.1.0).
- Includes a draft Play listing description and Accessibility API explanation at `STORE_LISTING_DRAFT.md`.
- Vosk transcribes audio locally. Optional LLM mode is disabled by default; direct commands EyeScroll understands stay on-device. For complex tasks, the spoken request and a structured accessibility tree (labels, element types, coordinates, and hierarchy) are sent to the configured HTTPS provider step by step. Proposed actions with a lasting effect, and their target context, are also sent for review; explicitly requested form-entry text may be sent. No audio or screenshots are sent.

## Required before submission

1. **Choose the permanent application ID.** `com.eyescroll` is the current development ID. Verify availability and replace it with a package name under a domain you control before the first Play upload. Once published, the application ID cannot be changed for updates.
2. **Host the privacy policy.** Publish `PRIVACY_POLICY.md` at a public HTTPS URL, make sure the developer contact matches the Play listing, and add the URL in Play Console. The in-app policy should match it.
3. **Complete the Accessibility declaration.** EyeScroll uses Accessibility for user-triggered gestures, system navigation, and (when optional LLM mode is enabled) structured accessibility-tree retrieval and is not currently designated as an accessibility tool. Do not set `isAccessibilityTool=true` unless the app's primary purpose and target users meet Google's accessibility-tool criteria. Document the API use in the listing, complete the Play Console declaration, and provide a short review video showing disclosure, consent, service enablement, and voice-triggered gestures.
4. **Complete Data safety, foreground-service, and app-content forms.** Declare microphone, accessibility, and optional LLM data sharing consistently with the privacy policy and confirm third-party library behavior. Declare the user-started, stoppable `microphone` foreground service in Play Console and provide the required use-case details/video. Set content rating, target audience, ads declaration, and support contact.
6. **Prepare the listing.** The 512×512 PNG icon is in `store-assets/eyescroll-icon-512.png`, and draft copy is in `STORE_LISTING_DRAFT.md`. Add phone screenshots, a feature graphic if requested by Play Console, and a support email.
7. **Set up signing.** Enable Play App Signing and keep the upload key and passwords outside the repository. Never commit signing secrets.
8. **Build and test a release bundle.** Run `./gradlew bundleRelease`, install a release build on physical devices, and test first-run model download, noisy-room recognition, repeated commands, foreground notification/stop behavior, battery use, accessibility connection, Android 16 edge-to-edge layout, and offline recognition after model installation. Check every native library in the generated AAB for 16 KB page-size compatibility before upload.
9. **Test Play policy flows.** Use an internal testing track first. Confirm both data disclosures appear before use, users can cancel, the service can be disabled, and gestures occur only after a spoken command or explicit test-button action.

## Policy notes

- Google Play requires a current target API. Requirements can change; check the Play Console policy page again at submission time.
- Accessibility use requires an accurate Play declaration and listing explanation. This is a general hands-free convenience app, so it should not claim `isAccessibilityTool` status without changing its primary purpose to disability support.
- The speech model is downloaded once over HTTPS. Its host may see standard network metadata such as an IP address. Microphone audio stays on-device for recognition.
- Optional LLM mode sends complex command text, a structured accessibility tree, proposed actions with a lasting effect, target context, and requested form-entry text to the configured provider step by step. Reassess provider data handling, security, and Play policy requirements before publication.
- Google Play review approval is not guaranteed by build configuration or this checklist.
