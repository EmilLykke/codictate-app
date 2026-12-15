# Speech Models on the moto g06 power (Android, 2026-12)

Issue #11, Android step 9. Load time, real-time factor (RTF) and peak memory for all seven Speech Models, ekko-pnc and S1-mini on the slowest phone we support, and what follows from the numbers.

Measured 2026-12-14 on a moto g06 power: Android 15, MediaTek Helio G85 (2x Cortex-A75 at 2.0 GHz, 6x Cortex-A55 at 1.7 GHz), 3.8 GB RAM (`MemTotal` 3,821,084 kB, which `ActivityManager.MemoryInfo.totalMem` reports as about 3.64 GiB), zram swap, CPU only. Every engine ran with `ENGINE_THREADS` = 6.

## Summary

- **Nothing needs hiding on this phone.** With Chrome open on a Wikipedia page, MemAvailable was 1.41 GB. Running Fluid Speech Pro and S1-mini at once on top of that, the lowest MemAvailable was 1.27 GB, and Chrome survived. Only cached background apps were killed.
- **Parakeet V3 and Fluid Speech Pro are the slowest Speech Models here, not the fast ones.** Both run at RTF 0.55: a minute of speech takes about 36 s to transcribe, five minutes take 2 min 45 s. The app calls them "Fast". Cohere Transcribe 2 Nano (RTF 0.21) and Whisper base (RTF 0.17 to 0.19 on long audio) are 2.5 to 3 times faster.
- **S1-mini roughly doubles the wait on long English turns.** After Fluid Speech Pro it takes 2 s for a 5 s turn, 33 s for a 60 s turn and 222 s for a 5 min turn.
- **Two engines on the CPU at the same time is very costly.** With both engines computing at full threads, Fluid Speech Pro ran at RTF 2.75 and S1-mini at 1.4 tokens/s (5 and 9 times slower). The app never lets them compute together, and S1-mini's page-in and load beside a transcription cost it at most 0.4 s (Engineering follow-ups, item 2). A 6 s Fluid Speech Pro turn in the app that ran at RTF 1.08 (2x) had S1-mini idle throughout; its weights missing from the page cache are the likelier cause (item 3).
- **hviske drops whole sentences on a 5 minute recording**: 417 words against ekko's 575 on the same clip, in six gaps of 12 to 45 words. 15 s and 60 s clips are complete. Raising its decoder's token cap does not change it. This is a correctness bug to fix, not a warning to show. Fixed 2026-12-15 by slicing (Engineering follow-ups, item 1).
- Memory is dominated by mapped weights for the parakeet.cpp models (file-backed, reclaimable) and by anonymous memory for the crispasr models, which grows with the recording: Cohere Transcribe 2 Nano reaches 621 MB of anonymous memory at 5 min, the largest of all.

## Results

### Load

Cold: the weights file was evicted from the page cache first (`posix_fadvise(POSIX_FADV_DONTNEED)`; `mincore` confirmed 0% resident before every cold load). This stands in for the first load after a reboot or after the kernel reclaimed the file; there was no root to drop all caches. Warm: the file was already cached. Medians of 3 processes each; ranges in brackets.

| Speech Model | Cold load | First 5 s turn after a cold load | Warm load | 5 s turn, model loaded |
|---|---|---|---|---|
| Whisper base (q8_0) | 0.67 s (0.61-0.71) | 2.35 s | 0.41 s | 2.34 s |
| Whisper base.en (q8_0) | 0.71 s (0.68-0.71) | 2.32 s | 0.40 s | 2.28 s |
| hviske | 0.06 s, the real load happens in the first transcription | 2.51 s (2.49-2.64) | 0.05 s | 1.59 s (first after load 1.70 s) |
| Cohere Transcribe 2 Nano | 1.80 s (1.77-1.81) | 1.15 s | 1.35 s | 1.14 s |
| Parakeet V3 | 2.25 s (2.24-2.25) | 3.31 s (2.93-4.61) | 0.30 s | 2.82 s |
| Fluid Speech Pro | 2.29 s (2.28-2.29) | 4.10 s (3.49-6.29) | 0.31 s | 2.82 s |
| ekko | 0.47 s (0.47-0.48) | 1.54 s | 0.09 s | 1.48 s |
| ekko-pnc | 1.0 s (0.96-1.14) | first call 0.08 s | | 0.02 s |
| S1-mini | page-in 1.6-1.8 s, load 1.0-2.2 s, prompt prefix 1.8-2.0 s: ready 4.6-6.0 s | | ready 2.9-3.4 s | see below |

The parakeet.cpp load includes the read-through of the whole file (`ReadThrough` in `parakeet_jni.cpp`): 2.2 s cold for the 675 MB Parakeet GGUFs, 0.4 s for ekko. Even so, the first turn after a cold load was 0.5 to 3.5 s slower than later turns for Parakeet V3 and Fluid Speech Pro, so part of the file was dropped again before the turn used it. Since these loads run in the warm-up while the user speaks, the user only waits for them on recordings shorter than the load.

Cohere Transcribe 2 Nano repacks its weights at load: process memory peaked at 567 MB during the load (292 MB anonymous plus the 271 MB file being read), then settled at 296 MB.

### Transcription speed, model loaded

Time from WAV to transcript, median of 3 runs (9 for the 5 s clips), with RTF = time / audio length. RTF varied by less than 0.03 between runs except where noted.

| Speech Model | 5 s | 15 s | 60 s | 5 min |
|---|---|---|---|---|
| Whisper base, English | 2.3 s (0.45) | 3.0 s (0.19) | 10.7 s (0.17) | 51 s (0.17) |
| Whisper base, Danish | 2.4 s (0.47) | 3.0 s (0.19) | 12.6 s (0.19) | 57 s (0.19) |
| Whisper base.en | 2.3 s (0.44) | 2.9 s (0.18) | 10.7 s (0.17) | 50 s (0.16) |
| hviske | 1.6 s (0.31) | 4.4 s (0.28) | 20.4 s (0.31) | 89 s (0.29), drops text |
| Cohere Transcribe 2 Nano, English | 1.1 s (0.22) | 3.4 s (0.22) | 13.5 s (0.21) | 63 s (0.21) |
| Parakeet V3, English | 2.8 s (0.54) | 8.6 s (0.54) | 35.7 s (0.56) | 166 s (0.55) |
| Parakeet V3, Danish | 2.0 s (0.38) | 8.5 s (0.54) | 34.3 s (0.52) | 161 s (0.53) |
| Fluid Speech Pro, English | 2.8 s (0.54) | 8.8 s (0.56) | 35.8 s (0.56) | 165 s (0.55) |
| Fluid Speech Pro, Danish | 2.0 s (0.39) | 8.4 s (0.54) | | |
| ekko | 1.5 s (0.29) | 3.9 s (0.25) | 16.6 s (0.25) | 75 s (0.25) |
| ekko-pnc on ekko's text | 0.02 s | 0.03 s | 0.12 s | 0.53 s |
| S1-mini on Fluid Speech Pro's text | 2.1 s | 5.3 s | 32.6 s | 222 s (2 chunks: 158 s + 64 s) |

Clip lengths: 5.2 s English and 5.1 s Danish, 15.7 s, 63 s and 66 s, 303 s and 304 s. The Danish 5 s clip has 1.6 s of trailing silence that AudioSlicer trims, which is why Parakeet's Danish 5 s RTF is lower.

- Whisper encodes a full 30 s window whatever the length, so every turn costs at least about 2.3 s; past 15 s it is the fastest model on long audio.
- Whisper with Auto-detect costs nothing extra: 15 s Danish at RTF 0.190 with `auto` and with `da` (our crispasr patch reuses the language detection's encode).
- S1-mini, default style (semi-formal, general), first run after its prompt prefix was cached, as in the app: generation ran at 12-13 tokens/s for short texts, 7.6 for the 60 s text (843 characters) and 4.3 to 6.1 for the 5 min chunks. Every run fit the Formatting Manager's budget (20 s + 80 ms per character: 87 s for the 60 s text, 347 s for the 5 min text).
- Thermal: three back-to-back 5 min runs of each model gave the same RTF within 0.01; no throttling showed.

### Peak memory

Process memory during the turn, sampled every 10 ms from `/proc/self/status`: peak anonymous memory (the engine's own heap; can only be swapped to zram) and peak file-backed memory (mapped weights; clean pages the kernel can drop and read again). Peak RSS is about their sum.

| Speech Model | Weights file | Anonymous, 5 s / 15 s / 60 s / 5 min | File-backed | Peak RSS, 5 min |
|---|---|---|---|---|
| Whisper base / base.en | 82 MB | 173 / 175 / 255 / 308 MB | 4 MB (weights read into the heap) | 312 MB |
| hviske | 190 MB | 101 / 252 / 449 / 474 MB | 175 MB | 652 MB |
| Cohere Transcribe 2 Nano | 284 MB | 338 / 387 / 490 / 621 MB (567 MB peak RSS during load) | 4 MB | 626 MB |
| Parakeet V3 / Fluid Speech Pro | 675 MB | 61 / 136 / 195 / 266 MB | 647 MB | 913 MB |
| ekko | 135 MB | 39 / 95 / 129 / 145 MB | 132 MB | 277 MB |
| ekko-pnc | 25 MB | about +60 MB | about +40 MB | about +95 MB over the JVM |
| S1-mini | 484 MB | 107 MB (5 s and 15 s), 136 MB (60 s), 220 MB (5 min) | 460-465 MB | 681 MB |

AudioSlicer is what keeps Parakeet's own memory small: 266 MB at 5 min (14 slices) where an unsliced 15 s once took 770 MB.

### In the app: Fluid Speech Pro and S1-mini loaded together

`dumpsys meminfo app.codictate` right after a real 6 s Fluid Speech Pro turn with S1-mini on (18:27, the user's own dictation):

| | |
|---|---|
| TOTAL PSS | 1,208 MB |
| Native heap PSS | 142 MB |
| Other mmap PSS (the two GGUFs) | 1,007 MB |
| RssAnon / RssFile | 171 MB / 1,080 MB |
| VmHWM | 1,419 MB |
| Swapped out | 59 MB |

The same turn's logcat shows the cost of overlap: the Fluid Speech Pro warm-up load took 4.1 s and S1-mini's 6.1 s (3.6 s page-in, 2.6 s load) at the same time; the 6.0 s recording then transcribed in 6.5 s (RTF 1.08, against 0.54 standalone) while S1-mini's prewarm held back; S1-mini then formatted in 3.2 s (English gate 0.34 s).

### Memory headroom

| State | MemAvailable |
|---|---|
| Idle (Codictate cached or holding Fluid Speech Pro and S1-mini) | 1.63-1.78 GB |
| Chrome in front with en.wikipedia.org/wiki/Denmark (Chrome's four processes about 840 MB PSS) | 1.41 GB |
| Chrome open, Fluid Speech Pro (60 s clip) and S1-mini (60 s text) running together | lowest 1.27 GB |

During the last run `am_low_memory` fired three times and lmkd killed cached background apps (Facebook services, Motorola helpers, Calendar provider); Chrome's processes were the same before and after. In that run both engines computed at once on 6 threads each: Fluid Speech Pro took 174 s for 63 s of audio (RTF 2.75) and S1-mini generated at 1.4 tokens/s. The app does not run them at the same time on purpose, but its warm-ups overlap a short recording's transcription, as the in-app numbers show.

## Method

Each engine ran in a standalone arm64 binary in `/data/local/tmp`, linked against the exact vendored libraries (`vendors/android/arm64-v8a/libcodictate_crispasr.so` v0.8.57, `libcodictate_parakeet.so` v0.6.1, `libcodictate_llama.so` b9999-r3) and calling the same C API as the app's JNI, with the same parameters:

- Whisper: `whisper_jni.cpp`'s context (CPU) and decode parameters (greedy, no timestamps, `no_context`, not single segment), valid UTF-8 segments joined and trimmed. Language `en` or `da`, plus one `auto` run.
- hviske: `cohere_jni.cpp` (`cohere_transcribe` with `da`). Cohere Transcribe 2 Nano: `cohere_v2_jni.cpp` (no word timestamps, clean mode, `en`).
- Parakeet V3, Fluid Speech Pro, ekko: `parakeet_jni.cpp` (read-through, then `parakeet_capi_set_threads` and `PARAKEET_ATT_CONTEXT`, `128` for ekko; one `parakeet_capi_transcribe_pcm` per slice after the 16-bit round trip; slices joined with one space; `parakeet_capi_release_backend` on free). Slices came from the app's own `AudioSlicer.kt`, compiled on the Mac and run over each clip (defaults for Parakeet V3 and Fluid Speech Pro, `EKKO` options for ekko).
- S1-mini: the app's `s1mini.cpp` compiled into the bench: `PageIn`, `Load` (prompt reuse on), `Prewarm` in 128-token steps, then `Format`; inputs were Fluid Speech Pro's transcripts of the English clips, cut into 2,800-character chunks as `S1MiniFormatter.chunks` does.
- ekko-pnc: the app's `PunctuationRestorer` and ONNX Runtime from the earlier ekko-pnc benchmark build (`PncBench` in its dex, run with `app_process`), on ekko's transcripts of the Danish clips; memory is the JVM process's peak minus a JVM that loads nothing.

Every model file matched its pin (hviske, which is unpinned, matched the current `main`). Audio was real speech: LibriSpeech test-clean (English) and FLEURS da_dk test (Danish) utterances, joined with 0.5 s pauses into 16 kHz mono WAVs. One process per measurement: load, then 3 transcriptions of the same clip. Before each process the runner waited until no process on the phone used more than 25% CPU, then 15 s more. The phone was shared with other work that day; host-side adb sometimes stalled for minutes, but every time above was taken inside the process on the phone.

Not measured:

- A true cold start after a reboot (eviction with `fadvise` instead, verified with `mincore`).
- Per-model PSS inside the app for anything but Fluid Speech Pro with S1-mini: the installed build is a release build, so `run-as` is refused and the app's models could not be read or driven per model.
- Phones with less RAM. The thresholds below 3.5 GiB in the proposal are reasoned from these numbers, not measured.
- Accuracy. Only completeness was checked (word counts against the other models), which is how the hviske gap showed.
- Battery.

## Proposal

Decisions per Speech Model, from the numbers above. The memory thresholds and the speed warnings and copy are implemented (2026-12-15): `host/PhoneProfile.kt` (Memory Tier and Measured Speed, GLOSSARY.md) and `host/LongRecordingCaution.kt`. Of the engineering follow-ups, the first two (hviske's lost text, overlap between engines) are done.

| Speech Model | Hide on low-memory phones | Warning on phones like this one |
|---|---|---|
| Whisper base, base.en | No | No. At most 2.3 s for a short turn, 0.17-0.19 RTF on long ones, 310 MB at 5 min |
| hviske | No | No warning; fix the dropped text first (below) |
| Cohere Transcribe 2 Nano | Below 2.5 GiB | No. The fastest model here; its 621 MB of anonymous memory at 5 min is the largest |
| Parakeet V3, Fluid Speech Pro | Below 2.5 GiB, or `isLowRamDevice()` | Yes: slow on this phone, and a long-recording caution |
| ekko (+ ekko-pnc) | No | No. RTF 0.25, punctuation adds at most 0.5 s |
| S1-mini | Below 2.5 GiB, or `isLowRamDevice()`; off by default below 3.5 GiB | Yes: say what it adds to long turns |

### Memory thresholds

Implemented as the Memory Tier. S1-mini was already off until the user turns it on, on every phone, so Limited phones only add the 700 MB note. A hidden Speech Model that is still the stored selection (a backup from a bigger phone) reads as Base, like an unknown id.

Read `ActivityManager.MemoryInfo.totalMem` once (bytes; this phone reports about 3.64 GiB) and `ActivityManager.isLowRamDevice()`.

- **3.5 GiB and up** (this phone and larger): offer everything, with no memory warning. The heaviest combination, Fluid Speech Pro plus S1-mini, keeps about 1.1 GB of weights in the page cache and 330-490 MB of anonymous memory, and this phone kept 1.27 GB available with Chrome open while both ran.
- **2.5 to 3.5 GiB** (3 GB phones): offer everything, but leave S1-mini off by default, and note that it needs about 700 MB while it runs. If this phone's system use is similar there, MemAvailable would be about 0.9 GB, enough for one of Parakeet's 900 MB working set or S1-mini's 680 MB, not both.
- **Below 2.5 GiB, or `isLowRamDevice()`**: hide Parakeet V3, Fluid Speech Pro, S1-mini and Cohere Transcribe 2 Nano. The parakeet.cpp models would keep refetching their 647 MB of weights from flash, and Cohere Transcribe's anonymous memory (567 MB at load, 621 MB at 5 min) cannot be dropped. Whisper base, base.en, hviske and ekko all stay under 480 MB of anonymous memory.

Hidden fits Dictation Readiness better than a weaker substitute: a hidden Speech Model is never offered, so no turn is blocked or silently changed.

### Speed: warnings and copy

Implemented, all four points, as Measured Speed and the Long-recording caution. Two choices beyond the text below: only turns of 10 s or more count toward the median (shorter ones overstate RTF, most of all Whisper's 30 s window), and the median is of the last five. The Android copy is "~675 MB. Takes about half the recording's length to transcribe on most phones. Detects the language itself."

- Replace "Fast" in Parakeet V3's and Fluid Speech Pro's Android descriptions. On this phone they are the slowest models. Something measured is better: "About half the recording's length to transcribe on most phones" would be true here.
- Base a "slow on this phone" note on the RTF the phone actually gets. The engines already log RTF for every turn; keep a running median per Speech Model in `HostSettings`. When the median is 0.4 or more, the Speech Model list says "Slow on this phone: about N s per minute of speech" (N = 60 x RTF; 33 s for Parakeet V3 here). Until a Speech Model has run three turns, assume this phone's RTF on phones with at most two cores at 2.0 GHz or faster (`cpuinfo_max_freq`), and no note on others.
- Long-recording caution: when the expected wait (recording length x that RTF, plus S1-mini's when it will format) passes 30 s, the recording notification and the Transcribing state show "Long recording: about N s". On this phone that is from about 55 s of speech with Parakeet V3 or Fluid Speech Pro, from about 25 s with Fluid Speech Pro plus S1-mini, from about 2 min with ekko, 2.5 min with Cohere Transcribe 2 Nano and 3 min with Whisper.
- S1-mini on this phone adds about half a minute per minute of speech and 3.7 min to a 5 min turn. Its settings note could say so when the RTF median says the phone is slow.

### Engineering follow-ups the numbers point to

1. **hviske loses text on long recordings. Fixed 2026-12-15.** Cause: `cohere_transcribe` cuts audio over 30 s into windows of at most 30 s itself (at the quietest 100 ms of each window's last 5 s) and decodes each alone. Nothing was lost at the window edges: inside a window that holds a long pause, hviske ends its text after one utterance and never writes the speech on the other side (the window at 56 to 86 s came back as 13 words). A token cap cannot help, since the decoder stops on its own. Fix, on both platforms: `CohereEngine` (Kotlin and Swift) cuts the recording with AudioSlicer (`Options.HVISKE` / `.hviske`: ekko's pause rule, any pause over 700 ms ends a slice, and a slice with under 1.5 s of speech joins a neighbour) and calls `cohere_transcribe` once per slice, texts joined with one space; no change to the vendored engine. Same bench and phone, before and after: 5 min 417 to 574 words (reference 577, ekko 575), 0 sentences lost, WER against the FLEURS text 0.376 to 0.092 (ekko 0.097), 89.6 s to 80.0 s (RTF 0.295 to 0.263), peak anonymous memory 473 to 291 MB (RSS 651 to 468 MB). 60 s: 115 words both, WER 0.068 to 0.094, 20.4 s to 17.3 s, 450 to 195 MB. 15 s: same text, 4.4 s to 4.0 s, 252 to 219 MB. 5 s: 12 to 11 words, 1.6 s to 1.2 s, 101 to 78 MB. 30 single FLEURS utterances of 5 to 23 s: WER 0.113 to 0.116, RTF 0.315 to 0.282. Two costs: a merge gap of 1000 ms still lost 2 sentences, so slices are short and hviske's periods between sentences mostly go (it rarely ends a slice with one); and alone, a breath or click after a pause came back as an invented word ("Ja", "DR2"), which the 1.5 s join removed on every clip measured. Desktop is not affected on long recordings: its crispasr command line turns on Silero VAD for the cohere backend above 30 s (the 5 min clip: 576 words, WER 0.106).
2. **Overlap between engines. Done 2026-12-15: S1-mini now loads when it is turned on; nothing else changed.** On 2 big plus 6 little cores, two ggml engines on 6 threads each slow each other down 5 to 9 times. The app already kept that from happening: S1-mini's prompt prefix stops inside its decode while a Speech Model transcribes (`S1MiniRunner.holdingPrewarm`). Only its page-in (one thread reading 461 MB) and load (one thread, 1 to 1.6 s) could still run beside a transcription, and only when the recording ended before they were done: about 2.7 s after the warm-up's start in the bench with S1-mini's file uncached, 4.3 s when the Speech Model loads at the same time, 6.1 s in the app. Two observations behind this item were not overlap:
    - The 6 s turn that ran at RTF 1.08 (18:27 above): its logcat shows S1-mini's load finished 0.16 s before the transcription started, and its prefix was held for the whole transcription. S1-mini computed nothing beside it.
    - The slow first turn after turning S1-mini on (format about 4.2 s) was the warm-up itself: the turn waited for S1-mini's page-in, load and prefix (about 4.4 s from flash in the bench, up to 8.9 s in the app).

    Method: one arm64 process holding both vendored libraries, Fluid Speech Pro run as `parakeet_jni.cpp` runs it and S1-mini through the app's `s1mini.cpp`, replaying the app's turn: at the recording's start the Speech Model's warm-up (read-through and load, skipped when loaded) and S1-mini's prewarm start together; at its end the hold goes on, the transcription waits for the warm-up and transcribes the clip's AudioSlicer slices, the hold goes off, and the format waits for the prewarm on S1-mini's one thread. Transcription time is from the recording's end to the transcript (including any wait for the Speech Model's load), format time from there to the formatted text. LibriSpeech clips of 3.2, 5.8 and 15.7 s, then a different clip of 3.5, 6.0 and 15.4 s for the later turn, so it does not reuse the first turn's cached transcript. Default style, 6 threads, median of 3 processes (2 for the Host start). Fluid Speech Pro's file was cached unless noted; S1-mini's file was dropped from the page cache first (`fadvise`), as after a reboot or once the kernel reclaimed it.

    Options measured, on the turns where they could matter (first turn, short recording):

    | Option | Transcription | Total | |
    |---|---|---|---|
    | Today's app, Host start (both models unloaded and uncached), 3.2 s | 2.27 s | 5.46 s | S1-mini's page-in slows Fluid Speech Pro's read-through from 2.4 to 3.6 s; the turn waits 0.4 s for it |
    | Start S1-mini's warm-up only after the Speech Model's load | 1.91 s | 6.73 s | S1-mini starts 2.4 s later and finishes after the turn |
    | S1-mini's thread in the idle I/O class (`ioprio_set`) | 2.10 s | 7.80 s | Fluid Speech Pro loads in 2.4 s, but S1-mini starves and finishes after the turn |
    | Today's app, recording ends 0.8 s after S1-mini's warm-up began | 2.04 s | 5.59 s | page-in and load run beside the transcription |
    | Hold the page-in (stopping between 1 MB reads) and the load too | 1.90 s | 6.77 s | both wait for the transcription, then the turn waits for them |
    | S1-mini's thread at nice 10, with the later start and the hold | no change | no change | with those, nothing of S1-mini runs beside a transcription |
    | Speech Model page-in before each transcription (mincore, read what is missing) | +0.03 to 0.05 s | | with 12% of Fluid Speech Pro's pages dropped, page by page: 5.0 s to 4.7 s for 5.8 s of audio; in 1 MB runs: 3.9 s to 4.2 s. Not adopted |

    Fewer threads for S1-mini were not tried: the only part of it on many threads, the prefix, already stops for a transcription. Every option that keeps the page-in and load away from the transcription saves it 0.1 to 0.4 s and makes the turn 1.2 to 2.3 s longer, since what S1-mini did not do while the user spoke it does after the transcription, while the user waits. So the page-in and load still run beside a transcription when they must.

    The fix: `FormattingManager.onSettingsChanged` now prewarms S1-mini when it is turned on (in the app or the keyboard's model panel), with the selected Speech Model's language rule, as a recording does. The first turn after turning it on then finds it ready, unless the user starts recording within about 4.5 s. Before and after, Fluid Speech Pro loaded, S1-mini turned on 5 s before the recording (after), transcription / format / total in seconds:

    | Turn | Recording | Before | After | S1-mini off |
    |---|---|---|---|---|
    | First after turning S1-mini on | 3.2 s | 1.88 / 3.15 / 5.04 | 1.87 / 1.39 / 3.26 | 1.85 |
    | | 5.8 s | 3.38 / 2.31 / 5.69 | 3.38 / 2.31 / 5.70 | 3.35 |
    | | 15.7 s | 8.60 / 5.30 / 13.90 | 8.55 / 5.30 / 13.86 | 8.58 |
    | Later | 3.5 s | 1.74 / 1.29 / 3.03 | 1.72 / 1.30 / 3.01 | 1.69 |
    | | 6.0 s | 3.24 / 2.41 / 5.66 | 3.23 / 2.42 / 5.65 | 3.23 |
    | | 15.4 s | 8.54 / 4.98 / 13.52 | 8.58 / 5.28 / 13.86 | 8.52 |

    From 5.8 s up, the prewarm finished during the recording before too, so only short first turns change. Later turns run the same code before and after (the prewarm finds everything done); the 15.4 s format's spread (4.95 to 5.31 s over six runs) is generation speed. The first turn after the Host starts is unchanged: 2.27 / 3.19 / 5.46 s at 3.2 s, 3.36 / 4.18 / 7.54 s at 5.8 s, 8.56 / 5.31 / 13.88 s at 15.7 s (S1-mini off: 1.86, 3.39 and 8.58 s).

    What does slow a transcription by seconds is Fluid Speech Pro's weights missing from the page cache (item 3), with or without S1-mini: in two runs the kernel had dropped 19% and 46% of its file between its load and the transcription, while S1-mini read nothing, and 5.8 s and 15.7 s took 4.24 and 11.80 s instead of 3.4 and 8.6 s. S1-mini's 461 MB page-in is one more source of that pressure: in one run, after it, 88% of Fluid Speech Pro's file was left cached and 15.7 s took 11.9 s. Not measured: the in-app path itself (the phone stayed locked, so the bench stands in for it), and how often the kernel drops pages in the app, where less memory is free than in the bench (1.6 to 1.9 GB available).
3. **Parakeet's read-through is not always enough.** The first turn after a cold load still took 0.5 to 3.5 s longer than later turns.
