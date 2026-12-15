# Google Play Console: Codictate (Android)

Paste-ready drafts for the Play Console, the Android counterpart of App Store
Connect's text. Builds and uploads are in [`../android-release.md`](../android-release.md);
this folder is only what you type or answer in Console. Structure and steps
follow Koffeelab's (`koffeelab-app/docs/release/play.md` and
`store-listing.md`), on the same personal developer account.

| File | What |
| --- | --- |
| [listing.md](listing.md) | Name, short and full description (EN + DA), contact details, graphics checklist, six screenshots |
| [data-safety.md](data-safety.md) | Data safety answers, question by question, with the code behind each |
| [declarations.md](declarations.md) | Foreground service (microphone) declaration and demo video, permissions, app access, ads, advertising ID, target audience, content rating |
| [privacy-policy-additions.md](privacy-policy-additions.md) | What `codictate.app/privacy` covers for Android, and draft text for the gaps |

Lines marked **Check:** could not be confirmed from the code or an official
page; confirm them in Console.

## Decisions

- **App name:** `Codictate: AI Dictation`, as on the App Store (listing.md).
- **Target audience:** 16 and over (Console's 16-17 and 18 and over groups;
  declarations.md).
- **Closed testers:** Koffeelab's tester Google Group plus a new Codictate
  tester Google Group, aiming for 15+ testers (below).
- **Lock screen:** a tap on the Quick Settings tile while the phone is locked
  with a PIN, pattern or password asks to unlock first, then starts the
  recording; the tile never records from the lock screen. A swipe-only lock
  screen starts it directly. Stopping a running recording from the tile works
  while locked (stopping never records).

## Order of steps

1. **Before the first upload (code, other agents' work):**
   - [ ] The AAB has no `SYSTEM_ALERT_WINDOW`, external storage,
     `MODIFY_AUDIO_SETTINGS` or `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, and no
     `AudioControlsService` (in progress in `app.config.ts`:
     `blockedPermissions`, expo-audio `enableBackgroundPlayback: false`).
     `release-android.sh` prints the list.
   - [ ] A privacy policy link inside the app (Settings). Play requires it in
     the app as well as the listing; the Android app has none.
   - [ ] The plain `armv8-a` engine build ADR-0006 asks for "before any public
     release". Without it, testers with older phones (Cortex-A53, no dotprod)
     crash on the first dictation, and Play's pre-launch report may show it.
   - [ ] The privacy policy updated on the site (privacy-policy-additions.md).
2. **Create the app:** Home → Create app. Name from listing.md, default language
   English (United States), App, Free. Check the declarations (Developer
   Program Policies, US export laws).
3. **First AAB by hand** on the `Codictate closed testing` track as a draft
   (`../android-release.md`, "The very first upload").
4. **App content** (Monitor and improve → Policy and programs → App content):
   privacy policy, app access, ads, content rating, target audience, data
   safety, advertising ID, government, financial, health, and the foreground
   service declaration with its video. All answers in declarations.md and
   data-safety.md.
5. **Store listing:** listing.md (copy, icon, feature graphic, screenshots,
   contact details, category).
6. **Closed test** (below), 14 days.
7. **Apply for production** (below). Once granted, switch
   `submit.production.android.track` in `eas.json` to `production`.

## Closed-test gate

The account is personal and was created after 13 Nov 2023, so Google requires
"a closed test for their app with a minimum of 12 testers who have been opted
in continuously for at least 14 days" before production access.
"Testers who opt in, test for fewer than 14 days, and then opt out do not count
toward the requirement." Source:
[App testing requirements for new personal developer accounts](https://support.google.com/googleplay/android-developer/answer/14151465).
Aim for **15+ testers**, as with Koffeelab, so a few dropping out does not
reset the count.

**Per app or per account?** The official page does not say. It speaks of "a
closed test for their app" and "Before you can make your app publicly
available to users on Google Play, you must fulfill minimum testing
requirements", and production access is applied for per app (Dashboard →
Apply for production). Plan on Codictate needing its own 14 days; Koffeelab's
test does not count for it. Check: right after creating the app, Codictate's
Dashboard shows whether the closed-test step is listed for it.

**Testers (decided):** Koffeelab's tester Google Group **plus** a new
Codictate tester Google Group (for example
`codictate-android-testers@googlegroups.com`) for people who will actually
dictate, aiming for 15+. Play takes any Google Group as a closed track's
testers, and the same group can sit on both apps' tracks. But each member must
still open **Codictate's** opt-in link, opt in, install Codictate and stay
opted in for 14 days; being a Koffeelab tester does nothing for Codictate.
Check: the Koffeelab group's real address (its doc gives
`koffeelab-android-testers@googlegroups.com` as an example). No paid tester
services.

### Setup checklist

Steps from [Set up an open, closed or internal test](https://support.google.com/googleplay/android-developer/answer/9845334).

- [ ] Test and release → Testing → Closed testing → `Codictate closed testing`
  (create it as a custom closed track if it is not there) → Manage track.
- [ ] Countries/regions: pick them (custom closed tracks do not support
  country targeting separately; Check: what Console offers on this track).
- [ ] Testers tab → **Google Groups** → the Koffeelab group and the new
  Codictate group. Members must join the group before they can opt in.
- [ ] Feedback URL or email (shown on the opt-in page):
  `https://codictate.app/support` or `emillykkeg@gmail.com`.
- [ ] Save, then send the release with the AAB for review.
- [ ] Copy the **opt-in link**. It appears only once the track is published,
  and the first link can take several hours. Testers cannot find the app by
  searching Play.
- [ ] Message to testers: join the group, open the link, tap "Become a
  tester", install from Play with the same Google account, **stay opted in and
  keep the app for 14 days**. Needs an Android phone with a 64-bit (arm64)
  processor. Try: the in-app recorder, the Codictate keyboard, the Quick
  Settings tile, a second model, S1-mini (English). Send feedback through the
  feedback link. Testers cannot post public reviews.
- [ ] Note the date the 12th tester opted in; day 14 counts from there.
  Console does not show a counter.
- [ ] Keep a log of feedback and what changed (the questionnaire asks).

### Production access questionnaire

Dashboard → Apply for production. Questions from answer/14151465, with draft
answers to fill in from the test:

1. *How easy was it to recruit testers?* (pick an option)
2. *Did testers use all available features?* Draft: "Yes. Testers used in-app
   dictation, the Codictate keyboard in other apps, the Quick Settings tile,
   voice input from another keyboard's mic key, model downloads and English
   formatting with S1-mini."
3. *Summarize the feedback and how it was collected.* Draft: "[N] testers
   over [dates]. Feedback came through the feedback link on the opt-in page,
   email and [group chat]. Main points: [...]."
4. *Target audience* (be specific). Draft: "Adults who write a lot on their
   phone and want fast, private dictation: messages, notes and email.
   Especially Danish speakers, who get two dedicated Danish models, and people
   who do not want their voice sent to a server."
5. *Estimated installs in the first year* (pick a range). Check: your call.
6. *Changes made from the closed test.* Draft: "[list of fixes, with build
   numbers]."
7. *How you decided it was ready.* Draft: "Every feature passed on [phones,
   Android versions], no crashes in Android vitals over the last [n] days,
   testers' issues fixed, and the iPhone app with the same models has been on
   the App Store since [date]."

## Could get flagged in review

- **Extra permissions and a mediaPlayback service** from Expo's template and
  expo-audio (step 1). An undeclared FGS type, or one the app cannot justify,
  blocks the release.
- **No privacy policy link in the app** (Play requires one in the app too).
- **Privacy policy contradicts the code:** it says recordings are never
  written to storage; Android keeps the last WAV in the private cache until the
  next dictation. Fix the wording (or delete the WAV after transcription)
  before submitting the Data safety form, which links it.
- **Microphone FGS** needs the declaration and the video; the reviewer checks
  that the user starts it.
- **Crash on older 64-bit phones** (no dotprod) until the `armv8-a` engine
  build exists (ADR-0006).
- **Lock screen (decided, in the code):** a tile tap behind a secure lock
  screen asks to unlock first (`TileService.unlockAndRun`) and records only
  after; `TileTurnActivity` also refuses a turn while the device is still
  locked. Only a swipe-only lock screen starts a turn directly.
- Minor, not policy: `CodictateRecognitionService` and `VoiceInputActivity`
  are exported without a permission (by design, for other apps to call);
  hviske is CC BY-NC 4.0, fine while the app is free.

## Open questions for you

Each has a recommended default; say if you want otherwise.

1. Category: Productivity or Tools? **Recommended: Productivity**
   (listing.md).
2. Countries for the closed test and for production. **Recommended: the
   countries where Codictate is on the App Store, or simply all countries.**
3. Danish listing translation: publish it with the English one?
   **Recommended: yes, publish Danish too** (listing.md has it).
4. Device backup: keep `android:allowBackup="true"`? **Recommended: settings
   yes, models and recordings no.** That is already how it works: settings go
   into the user's own device backup, models sit in `noBackupFilesDir` and
   recordings in the cache, which Android leaves out. The iPhone app matches:
   its recordings folder and downloaded models are excluded from iCloud
   Backup, settings are not.
