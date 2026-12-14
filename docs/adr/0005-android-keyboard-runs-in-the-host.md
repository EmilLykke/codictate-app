# The Android keyboard runs inside the Host, with one path

Android is meant to match iOS feature for feature, but not mechanism for mechanism. On iOS the keyboard extension is its own process, with a tight memory ceiling and no microphone. That forced the Warm, Cold and In-keyboard paths, the App Group and the Dictation AU. An Android `InputMethodService` runs in the app's own process, can record while it is shown, and gets the app's memory. So on Android the Codictate keyboard is part of the Host. A keyboard Dictation turn records and transcribes in that process through the same Kotlin pipeline as in-app dictation, and the keyboard and the app read the same files and settings.

## Considered Options

- **Mirror the iOS split** (a separate keyboard process, a shared folder and a hand-off to the app). Rejected: it rebuilds workarounds for limits Android does not have, with more ways to fail.

## Consequences

- Warm path, Cold path, In-keyboard path, Dictation AU, keyboard warm session and Standby Live Activity are iOS-only terms.
- Every Speech Model, Punctuation Restoration and S1-mini load inside the process the keyboard lives in, so engines load lazily and are freed under memory pressure.
- Android adds entry points iOS lacks: **Voice input** (another keyboard's mic key) and the **Quick Settings tile**, which stands in for Action Button dictation. A recording notification stands in for the Live Activity.
- The tile and in-app turns record in a `microphone` foreground service, so leaving the app does not silence the microphone. Android refuses that service to a tile tap (the tile's process counts as background), so the tap opens a transparent Activity that starts it while visible. A shown keyboard holds the microphone by itself and needs neither.
- Voice input lives in the Codictate keyboard: other keyboards' mic keys switch to the input method that declares a subtype of mode `voice`, so the keyboard declares one and shows a recording panel instead of its keys. A `RecognitionService` (for `SpeechRecognizer` callers, once Codictate is the system's voice input) and a `RECOGNIZE_SPEECH` Activity reach the same `voice_input` turn. Gboard and Samsung Keyboard hand their mic key to no third party.
