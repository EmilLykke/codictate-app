# Privacy policy: what it covers for Android, and suggested additions

The policy is `https://codictate.app/privacy`, source
`codicate-releases/src/app/(main)/privacy/page.tsx` (repo `EmilLykke/codictate-releases`),
"Last updated: May 31, 2026"; the live page matched on 2026-12-15. It is shared
by the desktop, iPhone and (soon) Android apps. This is a draft only; the site
was not edited. Play needs the URL in the listing and a link inside the app
([answer/9859455](https://support.google.com/googleplay/android-developer/answer/9859455)).

## Section by section

| Policy says | Android today | Verdict |
| --- | --- | --- |
| No personal data collected; no account, analytics, telemetry or crash reporting. | True. No such SDK; ONNX Runtime telemetry stripped (ADR-0006). | Covered |
| Recordings "held in temporary memory ... never written to persistent storage". | Each recording is a WAV file in the app's private cache (`cacheDir/recordings/`). The last one stays until the next dictation starts. Never uploaded. (iOS also writes WAV files.) | **Wrong, fix** |
| "What we do not collect" list. | True for Android. | Covered |
| Network: "only ... download speech model files on first launch". | Base (82 MB) downloads on first open; other Speech Models when the user picks them; S1-mini when English formatting is turned on. All from `huggingface.co`. | **Incomplete**: not only first launch, and no host named |
| Third-party services: none. | True. | Covered |
| Third-party speech models: Whisper, and Parakeet "via FluidAudio ... on the Neural Engine". | Android runs Whisper Base, Parakeet V3, Fluid Speech Pro, Cohere Transcribe 2 Nano, hviske, ekko (+ ekko-pnc on ONNX Runtime) and S1-mini, on the CPU. FluidAudio is gone on iOS too (ADR-0004). | **Out of date** |
| Data retention: "Custom dictionary entries ... stored locally". | Android has no custom dictionary. Settings (model, language, formatting, speed measurements) stay on the phone. | Partly (desktop-only line) |
| Children's privacy. | True. | Covered |
| Your rights: uninstall removes everything. | True on Android, plus "Clear storage" and deleting a model in Settings. | Covered, could add Android steps |
| Keyboard, clipboard, voice input for other apps, Quick Settings, Android backup, Google Play. | Not mentioned. | **Missing** |

## Suggested text (plain, no em dashes)

Replace the second paragraph of **Data collection**:

> Audio is turned into text on your device by local speech models. While you
> dictate, the recording is kept in the app's private storage on your device,
> where no other app can read it. Codictate deletes it when you start your next
> dictation, or when you delete the app. Recordings and transcripts never leave
> your device.

Replace **Network usage**:

> Codictate goes online for one thing: downloading the speech models you
> choose, and the optional S1-mini formatting model. They come from Hugging Face
> (huggingface.co), over HTTPS. The request asks for a file and sends nothing
> about you or your dictation. Like any download, it shows your IP address to
> Hugging Face, under Hugging Face's own privacy policy. Codictate never sees
> it. Once a model is on your device, dictation works offline.

Replace the list in **Third-party speech models** (keep the closing line):

> Whisper by OpenAI (MIT). Parakeet TDT 0.6B v3 by NVIDIA (CC BY 4.0). Fluid
> Speech Pro by FluidVoice (CC BY 4.0). Cohere Transcribe 2 Nano by Cohere Labs
> (Apache 2.0). hviske by syvai (CC BY-NC 4.0). ekko by RyeAI (NVIDIA Open
> Model License and CC BY 4.0) with its punctuation model ekko-pnc. S1-mini by
> Superwhisper (Apache 2.0). Every one runs on your device. Which models you
> can pick depends on the device.

Licenses as the app's own Licenses screen gives them
(`src/components/Settings/ScreenSettingsLicenses.tsx`). Check: ekko-pnc's
license there before naming it.

Add a section **The Codictate keyboard (Android and iPhone)**:

> The keyboard types what you tap into the field you are in, like any keyboard.
> To place spaces and delete words it reads a few characters before the cursor.
> It does not keep a history, learn from what you type, or send it anywhere.
> When you tap Dictate, the recording is turned into text on your device and
> inserted at the cursor.

Add a section **Android features**:

> Quick Settings tile: when you dictate from the tile, the text goes into the
> Codictate keyboard if it is open, or onto your clipboard so you can paste it.
>
> Voice input: when another keyboard's mic key or another app asks Codictate
> for voice input, the text goes back to that app only.
>
> Notifications: Codictate shows a notification while it records, transcribes
> or downloads a model. They stay on your device.
>
> Backup: your Codictate settings (chosen model, language, formatting style)
> may be included in your own Android device backup, if you have it on.
> Recordings and models are not.

Check: the backup line. The manifest has `android:allowBackup="true"` (Expo
default) and models are in `noBackupFilesDir`, the cache is excluded by
Android; whether to keep backup on is a code decision.

Extend **Your rights**:

> On Android you can also delete a single model in Codictate's Settings, or
> remove everything with Settings > Apps > Codictate > Storage > Clear storage.

Bump **Last updated** and note the change in the release notes, as the policy
promises.
