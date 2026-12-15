# Codictate domain glossary

## Dictation turn

One speak-to-text cycle: start recording, stop, transcribe, deliver the transcript (keyboard insert, clipboard, or in-app draft).

## Cold path

Keyboard signals the host by opening `codictateapp://keyboard-record`. Used when no valid keyboard warm session exists and the In-keyboard path is not eligible, or when an In-keyboard capture fails to start. iOS only.

## Warm path

Keyboard writes `phase=start` to the App Group and posts a Darwin notification. The host must already be running a **listen session** (continuous `AVAudioEngine` + `UIBackgroundModes: audio`). A background `DispatchSourceTimer` polls App Group phase every ~250ms (Darwin alone is unreliable while backgrounded). The keyboard must **not** call `extensionContext.open` on the warm path. A valid warm session takes precedence over the In-keyboard path, so the keyboard and the Host never both own the microphone. iOS only.

## In-keyboard path

The keyboard records and transcribes a Dictation turn without opening the Host, even when
the app is closed, with any Speech Model. It captures with `getUserMedia` in a hidden
`WKWebView` (WebKit records in its own process, so the keyboard's microphone restriction
does not apply) into a WAV in the App Group. Every Speech Model then runs in the Dictation
AU, which reads the WAV and answers with the finished text; nothing is transcribed inside
the keyboard itself. It writes no phase to the App Group. Eligible only with Full Access,
the Speech Model's files in the App Group, a Transcription Language its Language Lock
accepts, the Host's published Dictation Readiness not blocked, microphone granted, no Host
warm session, and an idle shared phase. Otherwise the keyboard uses the Warm or Cold path.
S1-mini does not block it: a warm Host records and formats as before, and without one the
Dictation AU formats the text. A capture that fails to start hands that tap to the Cold
path; a failed load or transcription shows "Transcription failed" and sets the path aside
for that Speech Model in the keyboard process, so the next tap goes to the Host. iOS only:
the Android keyboard is part of the Host and has a single path.
_Avoid_: local dictation, keyboard ASR.

## Dictation AU

The `CodictateFormattingAU` extension (it kept the target name and bundle id it had as the
Formatting AU): an Audio Unit with no interface and no audio work that the keyboard hosts
out of process, so an In-keyboard Dictation turn gets every Speech Model and S1-mini
without the Host. It is the kind of Audio Unit extension iOS gives no hard memory ceiling,
unlike the keyboard. It runs the Host's own transcription on the App Group's files, so a
turn is decoded and formatted exactly as in the Host: for every Speech Model it
transcribes, restores punctuation for ekko and formats, in one request. It loads the Speech
Model and S1-mini while the user speaks, holds one Speech Model at a time, and frees
everything when the keyboard goes away or memory runs short. It uses the GPU as the Host
does and drops to the CPU for the rest of its life if the GPU fails. Formatting never fails a Dictation turn: on any fault or
after its timeout the keyboard inserts the unformatted text. Internal vocabulary; it never
appears in user-facing copy. iOS only; Android has no counterpart.
_Avoid_: plugin, effect, Formatting AU (its former name).

## Keyboard warm session / listen session

After the first completed keyboard dictation, the host starts a continuous AVAudioEngine listen session (orange mic indicator), sets `kbdListenSessionReady` only when the engine is running, and shows a Live Activity in **standby** ("Listening for the keyboard"). Subsequent dictations capture from the engine tap while the user stays in another app. User dismissing the standby Live Activity ends the session.

Warm-window validity is determined by `kbdWarmSessionActive` + `kbdWarmSessionExpiry`, not by engine readiness alone.

iOS only: the Android keyboard records by itself, so it needs no warm session.

## Standby Live Activity

Passive Dynamic Island / lock-screen state after keyboard dictation completes. Shows the keyboard warm session is armed. No `widgetURL` (tap does not open the app). Swiping it away ends the warm session. iOS only.

## Keyboard dictate button (visual states)

On the Codictate keyboard extension, the Dictate button is a small capsule (`DictatePill`) at the right of a quiet 44 pt strip above the keys, with the dismiss glyph and the Keyboard model panel's chip at the strip's left. It carries no text: each phase has a fill and a glyph. **Idle** is a key-colored capsule (white in light mode, the dark key grey in dark mode, with the keys' shadow) and a mic. **Recording** is red with five white level bars (they follow the audio on the In-keyboard path and breathe slowly on the Warm and Cold paths, where the keyboard hears nothing). **Transcribing** is orange with a white spinner; a delivered transcript shows a checkmark on the idle capsule for about a second. Besides the Keyboard model panel's chip, an error is the only text the strip ever shows: one short red line between the chip and the capsule that fades out after about 3 seconds, with the capsule back at idle. Distinct from the host app's orange mic indicator during a keyboard warm session.

## Keyboard model panel

The keyboard's way to change the Speech Model without opening Codictate. A quiet chip right
of the dismiss glyph names the current Speech Model (its short name: "Parakeet", "Fluid
Pro", "Whisper base", "hviske") with a small up-down chevron; it dims while a Dictation turn
runs. Tapping it swaps the keys for the panel at the same height. The panel never scrolls
and its layout never shifts: the installed Speech Models are key-like tiles, three to a row,
room for nine (name over a short hint, such as its languages or whose model it is; the
current one tinted with a small checkmark), each dimmed with the reason ("Not for Danish")
when its Language Lock rejects the stored Transcription Language. Below them, past a
hairline, comes S1-mini's row with its switch when S1-mini is downloaded; a tap anywhere on
the row flips it. A whole tile is its tap target. Picking a tile selects the Speech Model
exactly as the app does and loads it for the next tap; the switch selects S1-mini. The app and a running Host pick up both changes
(see AGENTS.md, Settings with two writers).
_Avoid_: model picker, model menu.

## Host

The Codictate app process that owns recording, transcription and Speech Model downloads, without needing React Native. On iOS it is the main app process running `KeyboardHostRecorder`, separate from the keyboard extension, and also owns warm session state. On Android the keyboard runs inside the Host, so a keyboard Dictation turn records and transcribes there directly.

## Action Button dictation

On iOS, an independent toggle via `AudioRecordingIntent`. Starting Action Button dictation **ends** any active keyboard warm session (listen engine stopped, warm flags cleared). The keyboard can still stop an in-progress Action Button recording via the Dictate button (writes `stop_requested` + Darwin stop wake). Its Android counterpart is the **Quick Settings tile**.

## Voice input

Android's way for another keyboard's mic key, such as Gboard's, to hand one Dictation turn to Codictate and get the transcript back, without the user switching to the Codictate keyboard. Android only.
_Avoid_: voice IME, voice subtype.

## Quick Settings tile

Android's system-wide way to start and stop a Dictation turn without opening Codictate, standing in for **Action Button dictation**.
Its turns carry the Action Button's source (`intent`) and deliver the same way: the
transcript goes into the field of a showing Codictate keyboard, else to the clipboard, never
the app's draft. A tap while any turn records stops
it, even on the lock screen. A tap that would start a turn while the phone is locked with a PIN, pattern or
password asks to unlock first and starts the turn only after: it never records from the
lock screen. The tile shows the Host's state (off, Recording, Transcribing), and a blocked Dictation
Readiness shows its reason on the tile; a tap then opens the app instead of failing. The
app's Settings offers to add it (Android 13 and later). Android only.
_Avoid_: shortcut, toggle.

## Recording notification

Android's stand-in for the Live Activity: the ongoing notification of an in-app or Quick
Settings tile Dictation turn, Recording with the elapsed time and a Stop action, then
Transcribing (with the Long-recording caution when the wait will be long). Only a failure stays behind as a notice. Keyboard turns have none, since the
keyboard shows its own state. Android only.

## Memory Tier

How much memory an Android phone has, read once per process from `ActivityManager`
(`MemoryInfo.totalMem` and `isLowRamDevice()`), and what it may offer. **Full** (3.5 GiB and
up) offers everything. **Limited** (2.5 to 3.5 GiB) offers everything too, and S1-mini's
setting says it needs about 700 MB while it runs. **Low** (below 2.5 GiB, or a low-RAM
device) hides Parakeet V3, Fluid Speech Pro, Cohere Transcribe 2 Nano and S1-mini. Hidden
means never offered: not in the app's Speech Model list, the formatting settings or the
Keyboard model panel. A hidden Speech Model that is still the stored selection (restored from
a bigger phone's backup) reads as Base, like an unknown id, so Dictation Readiness and every
entry point agree, and the app downloads Base as on a fresh install. S1-mini then reads as
off. S1-mini is off until the user turns it on, on every tier. Android only.
_Avoid_: RAM class, device class.

## Measured Speed

A Speech Model's real-time factor (RTF: seconds of work per second of speech) on this phone:
the median of its last five turns of 10 s or more, kept in the Host's settings and dropped
when the settings come from another phone. Until a Speech Model has three such turns, a phone
with at most two cores at 2.0 GHz or faster assumes the moto g06 power's measured RTF, and
any other phone assumes nothing. S1-mini has one too, per second of the recording it formats.
At 0.4 or more the Speech Model list says "Slow on this phone: about N s per minute of
speech". `host/PhoneProfile.kt` answers it, with the Memory Tier. Android only.

## Long-recording caution

"Long recording: about N s" in the recording notification's and the app's Transcribing state,
when a turn's expected wait passes 30 s: the recording's length times the Speech Model's
Measured Speed, plus S1-mini's when it may format the turn. No Measured Speed, no caution.
Android only.

## Speech Model

One set of ASR weights the user can select, together with its id, its download and its
declared capabilities. Parakeet V3, Fluid Speech Pro, Cohere Transcribe 2 Nano, Whisper
base, Whisper base.en, hviske and ekko are Speech Models.
_Avoid_: model variant, engine (a Speech Model is not the runtime that executes it).

## Parakeet

Two things, kept apart. As a Speech Engine, Parakeet is NVIDIA's Parakeet speech
recognition architecture, which Codictate runs on parakeet.cpp; Parakeet V3 and Fluid Speech
Pro both run on it. In anything a user reads, a bare "Parakeet" means only NVIDIA's
original, the Speech Model Parakeet V3. ekko is its own Speech Engine and is never called
Parakeet, whatever it was derived from.
_Avoid_: Parakeet for Fluid Speech Pro or for ekko, Parakeet TDT v3 (its former name in the
app).

## Parakeet V3

The Speech Model that is NVIDIA's original Parakeet TDT 0.6B v3: 25 European languages,
detects the language itself (locked to Auto-detect), no Punctuation Restoration. Downloaded
from a Mirror.
_Avoid_: Parakeet TDT v3, Parakeet GGUF.

## Fluid Speech Pro

The Speech Model that is FluidVoice's fine-tune of Parakeet, built on NVIDIA Parakeet TDT
0.6B v3 and Moondream Parakeet Ultra: 25 European languages, detects the language itself
(locked to Auto-detect), no Punctuation Restoration. The app recommends it for multilingual
dictation. Copy always credits FluidVoice, never NVIDIA alone, and never calls it plain
Parakeet. Its short name is "Fluid Pro". Downloaded from a Mirror.
_Avoid_: Parakeet Pro, Fluid Parakeet.

## Cohere Transcribe

The Speech Engine running Cohere Labs' Transcribe 2 weights on crispasr's `cohere_v2`
backend. On iOS its one Speech Model is Cohere Transcribe 2 Nano (q4_k, short name "Cohere
Nano"): 14 languages (Arabic, Chinese, Dutch, English, French, German, Greek, Italian,
Japanese, Korean, Polish, Portuguese, Spanish and Vietnamese) and no Danish. On Auto-detect
it detects among them, so automatic stays automatic. Its Raw Transcript is always the clean
one, without fillers, false starts or repeated words; there is no setting for the verbatim
one. Downloaded from crispasr's maintainer's repo at a pinned commit, with no Mirror. hviske
descends from an earlier Cohere release but is never called Cohere Transcribe.
_Avoid_: Cohere (alone), cohere_v2 (the backend's code name).

## Mirror

Codictate's hosted copy of a third-party model, pinned to one exact file, so a download
never depends on the upstream repository staying unchanged or online. A Mirror carries the
upstream licence and attribution and says what, if anything, was changed.
_Avoid_: fork, re-upload.

## Formatting Model

The model the user selects to rewrite a transcript before delivery, such as S1-mini by
Superwhisper. Distinct from the Speech Model, which recognises speech.
S1-mini always receives its `lists` structure control (iOS and Android): it adds bullets
when the content calls for a list and otherwise returns prose. Structure is not a user
setting.

## ASR Harness

The runtime library that loads a Speech Model's weights and produces a transcript.
Codictate iOS has two: **crispasr** runs Whisper base, Whisper base.en, hviske and Cohere
Transcribe 2 Nano, and
**parakeet.cpp** runs Parakeet V3, Fluid Speech Pro and ekko. ONNX Runtime, which runs the Punctuation Model, is not a Harness either: it
recognises no speech. Harness is internal vocabulary and never appears in user-facing copy.
_Avoid_: backend, engine, whisper.cpp (the last is a Harness implementation detail).

## Language Lock

A Speech Model's declaration of which Transcription Languages it accepts. `hviske`
and `ekko` lock to Danish, `base_en` to English, Cohere Transcribe 2 Nano to its 14
languages, Parakeet V3 and Fluid Speech Pro lock to automatic because they take no language
input at all, and `base` accepts the full list. A Locked Speech Model
disables the languages it cannot run rather than silently ignoring a selection,
because feeding a Speech Model a language it does not support yields a fluent
wrong-language transcript and never an error.

Auto-detect is the absence of a choice, not a conflicting one: every Speech Model accepts
it. One locked to a single language runs that language, resolved once in the Host before
any engine sees it; one locked to several (Cohere Transcribe) detects among them.
`languageUnsupportedByModel` therefore fires only on a language the user picked
explicitly, such as French while hviske is the Speech Model, or Danish while Cohere
Transcribe 2 Nano is.

## Raw Transcript

The text a Speech Model produced, before any rewriting. ekko's is lowercase with no
punctuation.

## Punctuation Restoration

Adding punctuation and capital letters to a Raw Transcript, never removing a capital and
never changing, adding or removing any word. Danish only. On iOS it is always applied to
`ekko`, whose Raw Transcript has neither, and to no other Speech Model (iOS has no Add
punctuation switch for hviske). It runs in the Host (or, for an In-keyboard turn, the
Dictation AU) on the Raw Transcript before S1-mini formatting. It never fails a Dictation turn: on any fault the words are delivered as the
Speech Model wrote them, with no error. Not a Formatting Model: it does not rewrite.

## Punctuation Model

The weights that perform Punctuation Restoration (ekko-pnc), run on ONNX Runtime.
Distinct from a Speech Model, which recognises speech, and a Formatting Model, which
rewrites text. On iOS it is part of `ekko`'s download rather than a choice of its own:
`ekko` is ready only with it installed, and deleting `ekko` deletes it.

## Dictation Readiness

Whether the current (Speech Model, Transcription Language, permissions) combination can
start a Dictation turn right now. Computed in the Host, never in React Native, because
keyboard and Action Button dictation run with no JS process alive. Either runnable, or
blocked with exactly one reason from a closed set; there is no third state and no
substitution of a different Speech Model. The Host publishes it to the App Group; the
keyboard reads that before an In-keyboard turn, and the Dictation AU checks the same rule
(`DictationReadinessState.resolve`) before it runs a Speech Model.
_Avoid_: fallback, degraded mode.
