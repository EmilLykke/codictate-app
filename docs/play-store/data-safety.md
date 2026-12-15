# Data safety form

Play Console → Monitor and improve → Policy and programs → App content → Data
safety. Rules and definitions:
[Provide information for Google Play's Data safety section](https://support.google.com/googleplay/android-developer/answer/10787469).

What that page says matters here:

- "Collect" means sending data off the user's device. Data "only processed
  locally on the user's device and not sent off device" is not disclosed.
- Data sent by third-party libraries and SDKs counts as yours.
- A transfer the user starts and expects (for example handing text to another
  app) is not "sharing".
- An app that collects nothing still fills in the form and links a privacy
  policy.

## What the code does (checked 2026-12-15, commit `ac002f8` plus working tree)

| Area | Fact | Where |
| --- | --- | --- |
| Audio | Recorded to a WAV in the app's private cache (`cacheDir/recordings/`), transcribed on the phone, never uploaded. The last WAV stays until the next Dictation turn starts, then is deleted. | `host/HostRecorder.kt` (`recordingsDirectory`, `deleteOldRecordings`) |
| Transcripts | Held in memory, delivered to the app's draft, the keyboard's field, the clipboard (tile) or the app that asked (voice input). Not saved to disk. Logs record only the length. | `HostRecorder.kt`, `voiceinput/*.kt` |
| Typed text | The keyboard reads at most 64 characters before the cursor for word delete, double space and spacing. No autocorrect, no dictionary, no storage. | `keyboard/CodictateKeyboardService.kt` |
| Network | Only HTTPS GET requests for model files from `huggingface.co` (and the CDN it redirects to), with `User-Agent: Codictate-Android`. No identifiers, no request body. | `host/ModelManager.kt` (`open`), `SpeechModelCatalog.kt`, `engine/formatting/S1Mini.kt` |
| SDKs | No analytics, crash reporting, ads or Firebase in `package.json` or the module. ONNX Runtime's telemetry provider is kept out of the manifest and telemetry is off in code. No `AD_ID` permission. | `android/build.gradle` (module), `engine/punctuation/EkkoPncModel.kt`, ADR-0006 |
| On-device system service | S1-mini's English check passes the transcript to Android's own `TextClassifier.detectLanguage`, which runs on the phone. | `engine/formatting/LanguageDetector.kt` |
| Settings | SharedPreferences `app.codictate`: chosen Speech Model, language, formatting settings, Measured Speed. Models live in `noBackupFilesDir`. | `host/HostSettings.kt`, `host/ModelManager.kt` |
| Account | None. | |

## Answers, question by question

**Data collection and security**

1. *Does your app collect or share any of the required user data types?*
   **No.**
   Why: nothing leaves the phone except the model download requests, which send
   no user data. Audio, transcripts and typed text are processed on the phone
   only. Handing a transcript to the field you are typing in, the clipboard, or
   the app that asked for voice input is a user-started transfer, not sharing.
   Check: a download request shows the phone's IP address to Hugging Face, as
   any download does. Codictate never receives or stores it. The form counts
   only data your app collects or shares, so this stays No; confirm in the
   Console's help text next to the question.

2. *Is all of the user data collected by your app encrypted in transit?*
   Not asked when question 1 is No. If Console shows it anyway: **Yes** (every
   URL is `https://`).

3. *Do you provide a way for users to request that their data is deleted?*
   Not asked when question 1 is No. If shown: there is no account and nothing
   is held off the phone. Deleting a model in Settings, "Clear storage" in
   Android settings, or uninstalling removes everything on the phone.

**Data types:** none selected. In particular not Audio → Voice or sound
recordings (processed on device only), not Messages or Other user-generated
content (transcripts and typed text stay on the device), not App activity,
not Device or other IDs.

**Privacy policy URL:** `https://codictate.app/privacy`. Update it first (see
[privacy-policy-additions.md](privacy-policy-additions.md)): today it says
recordings are never written to storage and does not mention Android, the
keyboard or Hugging Face.

## What the store will show

"No data collected" and "No data shared with third parties". Optional badges
such as an independent security review: skip.

## Re-check before each release

- `scripts/release-android.sh` prints the AAB's permissions. If
  `com.google.android.gms.permission.AD_ID` or an analytics library ever shows
  up, a dependency added it; find it before keeping these answers.
- Any new network call (update check, feedback form, crash reporter) changes
  question 1 to Yes.
