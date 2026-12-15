# Store listing (Google Play)

Paste by hand into Play Console → Grow users → Store presence → Main store
listing. English (United States) is the default language; Danish is added as a
translation. Play does not read this file. Field limits are from
[Play Console Help: Add preview assets / store listing](https://support.google.com/googleplay/android-developer/answer/9859152):
name 30, short description 80, full description 4,000 characters.

## Rules for this copy

- The voice of the site's iPhone page (`codicate-releases/src/app/(main)/ios/page.tsx`)
  and the iOS What's New text: plain, short sentences. No em dashes, no bullet dots.
- Only what the Android build really has (checked in
  `modules/codictate-dictation/android/`): the in-app recorder, the Codictate
  keyboard, the Quick Settings tile, voice input for other keyboards and apps,
  seven Speech Models, S1-mini for English.
- Play's metadata policy
  ([answer/9898842](https://support.google.com/googleplay/android-developer/answer/9898842)):
  no emojis in the title, no "best", "#1", price or promo text, no testimonials,
  no repeated keywords. Naming other keyboards (HeliBoard and so on) is left out
  on purpose.
- Lengths are Python `len()` of the text inside the block. Recount after any edit.

## English (United States)

### App name (limit 30, 23 chars)

```text
Codictate: AI Dictation
```

The App Store name, as the site's `/ios` page gives it. Decided: this is the
Play name. Check: the name shown in App Store Connect today matches.

### Short description (limit 80, 76 chars)

```text
Dictate into any app. Speech models run on your phone. No cloud, no account.
```

### Full description (limit 4000, 2111 chars)

```text
Codictate turns your voice into text, right on your phone.

Tap Dictate, speak, and the text goes into whatever you are typing. The speech model runs on the phone, so your audio never leaves it. There is no account to make, and no ads, analytics or tracking. Once a model is downloaded, dictation works without a connection.

A KEYBOARD WITH A DICTATE BUTTON
Turn on the Codictate keyboard and use it in any app that takes text. Tap Dictate, talk, tap again, and the words land at your cursor. It types like a normal keyboard too, and you can switch speech models right from it. It does not store or send what you type.

QUICK SETTINGS TILE
Add the Codictate tile to Quick Settings and dictate from anywhere. Tap to start, tap to stop. If the Codictate keyboard is open, the text goes straight into the field. If not, it is copied, ready to paste.

VOICE INPUT FOR OTHER APPS
Many keyboards have a mic key that can hand off to Codictate, and apps that ask Android for voice input can use it too. You can also pick Codictate as your phone's voice input.

PICK YOUR MODEL
Whisper Base is the default. It is small and understands many languages. Parakeet V3 covers 25 European languages and detects the language by itself. Fluid Speech Pro is a tuned version of it. Cohere Transcribe 2 Nano speaks 14 languages and leaves out filler words like "um". For Danish, ekko and hviske are made for it. Each model downloads once, then runs on your phone. Bigger models need more memory, so some phones only see the smaller ones.

CLEANER ENGLISH WITH S1-MINI
Turn on S1-mini by Superwhisper and your English dictation comes out cleaned up: punctuation, capitals and a tidy sentence. Pick a style from casual to formal, or the email mode that puts the greeting and sign-off on their own lines. It runs on your phone as well.

PRIVATE BY DESIGN
Your recordings are turned into text on the phone and never uploaded. Codictate has no server and no account. The only things it downloads are the models you choose, from Hugging Face.

Free, with no in-app purchases. Codictate also runs on Mac, Windows and iPhone: codictate.app
```

Facts behind each line: "no ads, analytics or tracking" (no SDK in
`package.json`, ONNX Runtime's telemetry provider stripped in `build.gradle`);
"does not store or send what you type" (`CodictateKeyboardService.kt` reads at
most 64 characters before the cursor for word delete and spacing, no
autocorrect, no storage); tile text "copied" (`HostRecorder.handOffIntentText`);
"some phones only see the smaller ones" (`PhoneProfile.kt`, Memory Tier Low
hides Parakeet V3, Fluid Speech Pro, Cohere Transcribe 2 Nano and S1-mini);
"25 European languages" (the site's `/ios` page). Check: that Fluid Speech
Pro keeps Parakeet's 25 languages before saying more than "a tuned version".
All-caps headings are allowed in the description (the caps rule covers the
title only); swap them for sentence case if you prefer.

## Danish (da-DK), translation

### Appnavn (limit 30, 23 chars)

```text
Codictate: AI-diktering
```

### Kort beskrivelse (limit 80, 80 chars)

```text
Diktér i alle apps. Talemodellerne kører på din telefon. Ingen sky, ingen konto.
```

Exactly at the limit. If Console counts it differently, trim "Talemodellerne" to "Modellerne".

### Fuld beskrivelse (limit 4000, 2147 chars)

```text
Codictate gør din stemme til tekst, direkte på din telefon.

Tryk på Dictate, tal, og teksten havner der, hvor du skriver. Talemodellen kører på telefonen, så din lyd forlader den aldrig. Der er ingen konto, og ingen reklamer, analyse eller sporing. Når en model er hentet, virker diktering uden forbindelse.

ET TASTATUR MED EN DICTATE-KNAP
Slå Codictate-tastaturet til og brug det i alle apps, hvor du kan skrive. Tryk på Dictate, tal, tryk igen, og ordene lander ved din markør. Det skriver også som et almindeligt tastatur, og du kan skifte talemodel direkte fra det. Det gemmer og sender ikke det, du skriver.

FELT I KVIKINDSTILLINGER
Føj Codictate-feltet til Kvikindstillinger og diktér hvor som helst. Tryk for at starte, tryk for at stoppe. Er Codictate-tastaturet åbent, går teksten direkte ind i feltet. Ellers bliver den kopieret, klar til at sætte ind.

STEMMEINPUT TIL ANDRE APPS
Mange tastaturer har en mikrofontast, der kan sende videre til Codictate, og apps, der beder Android om stemmeinput, kan også bruge den. Du kan også vælge Codictate som telefonens stemmeinput.

VÆLG DIN MODEL
Whisper Base er standard. Den er lille og forstår mange sprog. Parakeet V3 dækker 25 europæiske sprog og finder selv ud af sproget. Fluid Speech Pro er en tunet udgave af den. Cohere Transcribe 2 Nano kan 14 sprog og udelader fyldord som "øh". Til dansk er ekko og hviske lavet til formålet. Hver model hentes én gang og kører derefter på din telefon. Større modeller kræver mere hukommelse, så nogle telefoner ser kun de mindre.

PÆNERE ENGELSK MED S1-MINI
Slå S1-mini fra Superwhisper til, og din engelske diktering bliver ryddet op: tegnsætning, store bogstaver og en pæn sætning. Vælg en stil fra afslappet til formel, eller e-mail-tilstanden, der sætter hilsen og afslutning på hver sin linje. Den kører også på din telefon.

PRIVAT FRA START
Dine optagelser bliver til tekst på telefonen og bliver aldrig uploadet. Codictate har ingen server og ingen konto. Det eneste, den henter, er de modeller, du vælger, fra Hugging Face.

Gratis, uden køb i appen. Appen er på engelsk. Codictate findes også til Mac, Windows og iPhone: codictate.app
```

"Kvikindstillinger" is Android's Danish name for Quick Settings. Check: it
matches the Danish system UI on the test phone.

## Contact details (Store settings)

- Email (required): `emillykkeg@gmail.com` (the privacy policy's contact).
- Website: `https://codictate.app`
- Privacy policy: `https://codictate.app/privacy` (see
  [privacy-policy-additions.md](privacy-policy-additions.md) first).
- Category: Productivity (recommended default, still open in README.md). Tools
  is the other fit; iOS's JSON-LD says `UtilitiesApplication`.

## Graphics checklist

From [Play Console Help: preview assets](https://support.google.com/googleplay/android-developer/answer/9866151).

- [ ] **App icon:** 512 x 512, 32-bit PNG with alpha, at most 1024 KB. Use
  `assets/icon.iconset/icon_512x512.png` as is: checked 512 x 512, has alpha,
  every pixel opaque, 40,687 bytes. Play applies its own mask.
- [ ] **Feature graphic:** 1024 x 500, JPEG or 24-bit PNG with no alpha. Dark
  background to match the app, the icon, the wordmark and the site line "Your
  voice, your privacy." Keep text away from the edges; no phone frames. Play
  advises against plain black or dark gray backgrounds, so lift it with the
  wallpaper or a gradient.
- [ ] **Phone screenshots:** 2 to 8 (aim for 6), JPEG or 24-bit PNG without
  alpha, up to 8 MB each, every side 320 to 3,840 px, the long side at most 2.3
  times the short side. For promotion eligibility: at least 4, portrait at least
  1080 x 1920. Clean status bar (no notifications, full battery and signal).
  Captions under 20% of the image. No tablet screenshots.
- [ ] Optional: a YouTube preview video (public or unlisted, ads off).

### Six screenshots to take (portrait, 1080 x 1920 or the phone's native size)

1. **In-app dictation:** the main screen with a transcript in the draft and the
   record button. Caption: "Speak. Get text."
2. **The keyboard recording** in a notes or messages app, Dictate pill showing
   the level bars. Caption: "Dictate in any app."
3. **The keyboard's model panel** open over a text field. Caption: "Switch
   models from the keyboard."
4. **Quick Settings** pulled down with the Codictate tile active and the
   "Recording" notification with Stop below it. Caption: "Dictate from
   anywhere."
5. **Settings → Speech Models** with sizes and the Danish models in view.
   Caption: "Pick your model. It runs on your phone."
6. **Settings → Formatting** with S1-mini on and a style preview. Caption:
   "Cleaner English with S1-mini."

Capture on a phone that is not Memory Tier Low, or shots 5 and 6 miss
Parakeet V3, Fluid Speech Pro, Cohere Transcribe 2 Nano and S1-mini.
