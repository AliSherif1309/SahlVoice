# Sahl Voice

Minimal Android voice keyboard (`com.sahl.voice`), Phase 1 MVP. Android 8+; Kotlin, Java 17, compile/target SDK 35. Pure platform Views with **no third-party runtime dependencies**.

## Setup

Install the debug APK from the Android workflow artifact. Open Sahl Voice, grant microphone access, enable the keyboard in system settings, then select it. Save your own Gemini API key, select a model and test the connection. The default is `gemini-3.5-flash-lite`; quick presets and a custom model ID are available. Model access and billing depend on your Google API account.

Choose Chat, Formal or Translate; record, then tap Stop and send. Only the final text is inserted into the current editor. Retry uses the same temporary recording with the selected mode. Cancel, leaving the keyboard or changing editor removes the recording and invalidates outstanding results. At the two-minute limit, recording stops and waits for an explicit Send recording tap. Password fields disable dictation. System, English and Arabic app languages are supported.

Audio is sent to Google Gemini only after Stop and send, Send recording or Retry. Test Connection sends a small text prompt. Review Google's API data terms before dictating sensitive material. The API key is stored using Android Keystore AES-GCM, excluded from backups, sent only through `x-goog-api-key`, and never logged. Temporary audio stays in private cache until success, cancellation or keyboard departure; interrupted-process leftovers are removed at next service startup. No Accessibility service, history database, glossary or fallback provider.

## Build and verification

Use JDK 17 and Android SDK 35:

```
./gradlew testDebugUnitTest lintDebug assembleDebug
```

CI runs those tasks for pushes and pull requests and uploads the debug APK. JVM tests cover JSON payloads, model path validation, header-only authentication, transport settings, response extraction, HTTP and parsing failures, and EN/AR key and placeholder parity.

Device acceptance checks (require a device and your API key):

- Follow all three setup actions; return to verify live status updates.
- Dictate Egyptian Arabic mixed with English in WhatsApp, Outlook and Teams; try all three modes.
- Verify dark/light appearance, Arabic RTL and keyboard switching, spacing, newline and held backspace.
- Deny microphone permission, remove the key, use an invalid model, disconnect the network and exercise Retry/Cancel.
- Switch fields/apps while transcribing; confirm no text reaches the new editor and cached audio is deleted.
- Rotate, hide the keyboard and restart the app; confirm locale and settings persist and password fields block recording.

Accuracy, model connectivity, OEM audio recording and real editor behavior require these device checks; CI does not simulate a live Gemini account.
