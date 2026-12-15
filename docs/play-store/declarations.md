# App content declarations

All under Play Console → Monitor and improve → Policy and programs → App
content, unless noted. Overview of the sections:
[Prepare your app for review](https://support.google.com/googleplay/android-developer/answer/9859455).

## 1. Foreground service permissions

Required because the app targets Android 14+ (`targetSdk` 36 from React
Native 0.88's `libs.versions.toml`): "When your apps target Android 14 and
above, you'll need to declare any foreground service types that you use."
For each type Console asks for a description, the user impact if the task is
deferred or interrupted, a video link, and a use case from a list.
Source: [Understanding foreground service and full-screen intent requirements](https://support.google.com/googleplay/android-developer/answer/13392821);
types: [developer.android.com, Foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types).

### What the manifest has

| Service | Type | Declare? |
| --- | --- | --- |
| `host.DictationForegroundService` | `microphone` (`FOREGROUND_SERVICE_MICROPHONE`) | **Yes** |
| `host.ModelDownloadForegroundService` | none. Started only below Android 14, where a type is optional (`ModelDownloadService.kt`). On 14+ downloads run as a user-initiated data transfer job (`ModelDownloadJobService`, `RUN_USER_INITIATED_JOBS`) | No. Not a typed FGS, and the UIDT job has no Play declaration (not mentioned on answer/13392821; [UIDT docs](https://developer.android.com/develop/background-work/background-tasks/uidt) list only the manifest permission). Check: Console lists only `microphone` |
| `expo.modules.audio.service.AudioControlsService` | `mediaPlayback` (added by expo-audio's plugin) | **No, remove it.** The app plays no audio. The working tree sets `enableBackgroundPlayback: false` on `expo-audio` and blocks `FOREGROUND_SERVICE_MEDIA_PLAYBACK` in `app.config.ts`. Check: the AAB permission list from `release-android.sh` has no `FOREGROUND_SERVICE_MEDIA_PLAYBACK` before uploading, or Console will ask for a mediaPlayback declaration the app cannot justify |

### Microphone: paste-ready answers

**Use case:** Background Audio Access (the microphone use case on answer/13392821).

**Describe the functionality that uses this foreground service type:**

```text
Codictate is a speech-to-text app. The user starts a dictation by tapping the record button in the app, or by tapping the Codictate tile in Quick Settings. A microphone foreground service keeps that recording running if the user switches to another app mid-sentence, for example to check what they are replying to. It shows an ongoing "Recording" notification with the elapsed time and a Stop button, then "Transcribing" while the speech model turns the audio into text on the device. The service stops as soon as the text is ready or the user taps Stop. A recording also stops by itself after 60 seconds (in the app) or 5 minutes (from the tile). Audio never leaves the device.
```

**Impact if the task is deferred or interrupted:**

```text
The user's dictation would be cut off or recorded as silence. Android silences the microphone of an app in the background, so without the service anything said after leaving the app would be lost, and a dictation started from the Quick Settings tile could not record at all. The user would have to stay in the app and repeat what they said.
```

Facts behind it: `DictationForegroundService.kt` (notification texts, Stop
action, `FOREGROUND_SERVICE_TYPE_MICROPHONE`), `HostRecorder.kt`
(`AUTO_STOP_AFTER_MS` 60 s, `INTENT_AUTO_STOP_AFTER_MS` 300 s),
`tile/DictationTileService.kt` (`TileTurnActivity` starts the service while
visible). The Codictate keyboard and voice input do not use the service.

### Demo video shot list

Answer/13392821: the video must "Show the user initiate the microphone
actively recording audio or receiving voice commands." Keep it under a minute.
Upload to YouTube as unlisted and paste the link. Check: Console accepts a
YouTube link (it asks for a "link to a video").

Record with Android's screen recorder, sound set to **None** (Codictate needs
the microphone itself; the transcript on screen proves it recorded). Do it on
a phone with the Base model already downloaded and notifications allowed.

1. Home screen. Tap the Codictate icon.
2. Tap the record button. The "Recording" notification appears at the top.
3. Say one sentence ("This is a test of Codictate.").
4. Press Home and open another app (Chrome or Settings). Keep talking: "I left
   the app and it is still recording."
5. Pull down the notification shade: "Recording" with the timer still running.
   Tap **Stop**. The notification changes to "Transcribing".
6. Tap the notification to open Codictate. Both sentences are in the draft,
   including the one said outside the app.
7. Swipe down twice to Quick Settings. Tap the **Codictate** tile. The tile
   shows "Recording" and the notification appears. Say a sentence. Tap the tile
   again.
8. Open a notes app, long-press, **Paste**: the sentence appears.

## 2. Other declarations

| Item | Answer | Source / why |
| --- | --- | --- |
| **Sensitive permissions form** | None needed. `RECORD_AUDIO`, `POST_NOTIFICATIONS`, `RUN_USER_INITIATED_JOBS`, `FOREGROUND_SERVICE*`, `INTERNET`, `VIBRATE` and the `BIND_*` service permissions are not on the declaration list (SMS/Call log, all files, `QUERY_ALL_PACKAGES`, background location, exact alarm, full-screen intent, Accessibility, install packages, photo/video, Health Connect). | [Permissions and APIs that access sensitive information](https://support.google.com/googleplay/android-developer/answer/9888170) |
| **`QUERY_ALL_PACKAGES` / package visibility** | Not used. The only `<queries>` entry is Expo's default `VIEW` + `https` intent (opening links). | generated `android/app/src/main/AndroidManifest.xml` |
| **Keyboard (IME)** | No Play declaration or form exists for input methods (none found on the permissions page or Data safety page). Android itself warns when the user turns on any third-party keyboard. The listing states the keyboard does not store or send what is typed, which matches the code. Check: nothing new appears in App content after the first AAB with `android.view.InputMethod`. | answer/9888170, answer/10787469 |
| **Accessibility API** | Not used. | manifest |
| **Voice input / `RecognitionService` / `RECOGNIZE_SPEECH`** | No declaration. Results go only to the app that asked, at the user's request. | answer/9888170 |
| **`SYSTEM_ALERT_WINDOW`, `READ/WRITE_EXTERNAL_STORAGE`, `MODIFY_AUDIO_SETTINGS`** | Added by Expo's template and expo-audio, unused. Blocked in the working tree's `app.config.ts` (`blockedPermissions`). Check: gone from the AAB permission list. | generated manifest |
| **Privacy policy** | `https://codictate.app/privacy`. Play also requires a link **inside the app**: the Android app has none today (no "privacy" string in `src/`). | answer/9859455: "must link to a privacy policy on your store listing and within your app" |
| **App access** | All functionality is available without special access (no account, no login). Optional reviewer note below. | answer/9859455 |
| **Ads** | No ads. | answer/9859455 |
| **Advertising ID** | Does not use advertising ID. The AAB has no `com.google.android.gms.permission.AD_ID`. Check: the question's exact wording in Console. | [Advertising ID](https://support.google.com/googleplay/android-developer/answer/6048248) |
| **Target audience** | Suggested: 16-17 and 18 and over. Not designed for children. Check (founder call): 13 and over like Koffeelab also fits; Play notes 13-15 "may be considered to include children in some locales". | [Target audience and content](https://support.google.com/googleplay/android-developer/answer/9867159) |
| **Content rating** | See below. | [Content ratings](https://support.google.com/googleplay/android-developer/answer/188189) |
| **News, Government, Financial features, Health, Data safety** | Not a news app; not a government app; no financial features; no health features; Data safety in `data-safety.md`. | App content page |

**App access note for reviewers** (optional, in the "All functionality is
available" instructions field if Console offers one):

```text
No account needed. On first launch the app downloads its default speech model (82 MB) from Hugging Face, so the first dictation needs an internet connection. To try the keyboard: open Settings (gear icon) > Dictation keyboard > Open keyboard settings, turn on Codictate, then choose it in any text field and tap Dictate. To add the tile: Settings > Quick Settings tile > Add to Quick Settings.
```

### Content rating questionnaire (IARC)

Steps from answer/188189: App content → Content rating → Start → email for
IARC → category → questions → Submit.

- **Category:** the general one for utilities and productivity apps (not Game,
  not Social). Check: exact name in Console, likely "All Other App Types".
- Violence, fear, sexuality, crude humor, profanity, drugs, alcohol, tobacco,
  gambling, simulated gambling: **No** to all.
- Users can interact or communicate with each other: **No** (no accounts, no
  sharing between users; the system Share sheet only hands text to other apps).
- Shares the user's location with others: **No**.
- Digital purchases: **No** (free, no billing library).
- Unrestricted internet or web browser: **No** (links open the system browser;
  the app downloads only model files).
- Expected result: the lowest rating in each region (Everyone / PEGI 3 /
  USK 0).
