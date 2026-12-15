# Android release (Google Play)

Play builds are local EAS builds of the same app (`app.codictate`), uploaded to
a Play Console track as a draft. The setup mirrors Koffeelab's
(`koffeelab-app/docs/release/play.md`), on the same personal developer account
and the same EAS account (`emillo2003`). iOS releases stay on
`scripts/release-ios.sh`.

## Command

```sh
bun run eas:release-android 1.0.6     # the version you intend to ship
NO_SUBMIT=1 ./scripts/release-android.sh 1.0.6   # build and check only
```

`scripts/release-android.sh` builds the AAB with
`eas build --platform android --profile production --local` into
`build/codictate-production.aab` (gitignored), reads it back with `bundletool`,
and runs `eas submit` on it as a **draft** on the track in
`eas.json`'s `submit.production.android` (today `Codictate closed testing`,
`releaseStatus: draft`). The script never picks the track itself.

For a phone test without Play, the `preview` profile builds an installable APK:
`eas build --platform android --profile preview --local --output build/codictate-preview.apk`.
It is signed with the same EAS upload key, so it does not install over a
locally built release (debug keystore) without uninstalling that first, which
deletes the downloaded Speech Models.

### Prerequisites (installed once)

- **JDK 17** in `JAVA_HOME` (the script refuses anything else; newer JDKs fail
  React Native's CMake configure).
- **Android SDK** in `ANDROID_HOME`, with NDK `27.1.12297006` (the module's
  `ndkVersion`).
- **`bundletool`** on the PATH (`brew install bundletool`).

No `prebuild` is needed first: `android/` is gitignored, so EAS's copy of the
repo has none and EAS runs `expo prebuild` itself. The engine libraries
(`vendors/android/`, also gitignored) are fetched inside the build by the
`eas-build-post-install` hook (`scripts/eas-build-post-install.sh`), which runs
`bun run fetch-android` on Android and `bun run fetch-ios` on iOS
(`EAS_BUILD_PLATFORM`). Archives come from `~/Library/Caches/codictate-vendor`
when they are there.

### Before you run it

1. **Commit everything.** The script refuses a dirty tree and refuses to
   submit if HEAD moves during the build.
2. **Bump `version` in `app.config.ts`** for a new release and pass it as the
   first argument. It becomes the versionName. The versionCode is EAS's remote
   counter (`appVersionSource: remote`, `autoIncrement`); every production
   build takes the next one, submitted or not.
3. **The Play service-account key is on EAS** (see below). There is no
   `serviceAccountKeyPath` in `eas.json` and no key file in the repo.

### What the script checks

- JDK 17, `ANDROID_HOME` and `bundletool` before building.
- The AAB's versionName matches `app.config.ts`; prints its targetSdkVersion.
- Prints the AAB's permissions and refuses `SYSTEM_ALERT_WINDOW`,
  `READ_/WRITE_EXTERNAL_STORAGE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK` and any
  `READ_MEDIA_*` (blocked in `app.config.ts`; one here means a library re-added
  it).
- `base/lib/arm64-v8a/` holds the crispasr, parakeet, llama and ONNX Runtime
  libraries, and no other ABI is in the bundle (`buildArchs` in
  `app.config.ts`, ADR-0006).
- Prints `Submitting versionName <v> versionCode <n> (commit <sha>) to track
  <t> as a draft` before it submits.

### Signing

EAS holds the **upload keystore** (created 2026-12-15, "Using remote Android
credentials (Expo server)"); local builds download it. Play App Signing,
enrolled automatically for a new app, holds the app signing key, so a lost
upload key goes through Play's upload-key reset, not a new app. A Play build
is therefore signed differently from a locally built release: moving a phone
from one to the other needs an uninstall.

## The very first upload

Play's API has refused uploads for an app that never had a bundle uploaded by
hand ("Package not found"). Make the first one by hand:

1. Create the app in Play Console (package `app.codictate` is fixed by the
   first AAB).
2. `NO_SUBMIT=1 ./scripts/release-android.sh <version>`.
3. Play Console → Test and release → Testing → Closed testing →
   `Codictate closed testing` → Create new release, upload
   `build/codictate-production.aab`, save as a draft.

Every release after that goes through `bun run eas:release-android`.

## Play service account

`eas submit` uploads as a Google Cloud service account whose JSON key is
stored on EAS. Koffeelab's (`eas-play-submit@koffeelab.iam.gserviceaccount.com`,
`koffeelab-app/docs/release/play.md`) is already a user of this developer
account, so it can serve Codictate too:

1. Play Console → Users and permissions → that service account → add app
   permissions for Codictate covering releases (release to production,
   release to testing tracks, manage testing tracks).
2. `eas credentials --platform android` in this repo → production → Google
   Service Account → upload (or pick the existing) key for submissions.
3. Never commit the key file; delete any local copy afterwards.

## Tracks

| Track | Gets |
| --- | --- |
| `Codictate closed testing` (closed, custom) | production builds, before production access |
| `production` | production builds, after production access |

A personal developer account needs a closed test of **at least 12 testers
opted in for 14 consecutive days** before Play grants production access to a
new app. Once it does, change `submit.production.android.track` in `eas.json`
to `production`; that is the only edit. `releaseStatus` stays `draft`, so each
release is sent for review and rolled out in Console, never from the terminal.

## After submit

In Play Console, open the track the script printed, find the draft with that
versionCode, add release notes and send it for review.
