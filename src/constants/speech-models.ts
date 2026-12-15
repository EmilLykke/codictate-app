import type { ModelVariant } from 'codictate-dictation'
import { Platform } from 'react-native'

/**
 * The Speech Model table: one row per set of weights the user can select, with
 * its copy, its download size and its Language Lock. Settings and the dictation
 * screen both read this, so there is one place to add a Speech Model.
 *
 * `acceptedLanguageIds` is the Language Lock: the Transcription Language ids the
 * Speech Model accepts, or `null` for "every id in TRANSCRIPTION_LANGUAGE_OPTIONS".
 * A Locked Speech Model disables the rows it cannot run instead of accepting a
 * selection and ignoring it, because English-only or Danish-only weights fed
 * another language return a fluent wrong-language transcript and never an error.
 * `auto` stays pickable: it is the absence of a choice. A Speech Model locked to
 * one language runs that language for it; one locked to several (Cohere
 * Transcribe) detects among them. See `resolveTranscriptionLanguageId`.
 *
 * Dictation Readiness is not computed here. The Host owns that verdict; this
 * table only decides what the UI offers.
 */
export type SpeechModel = {
  variant: ModelVariant
  label: string
  /** Second line in the model list: family and approximate download size. */
  meta: string
  /** Approximate download size in MB, for the download confirmation prompt. */
  sizeMb: string
  description: string
  acceptedLanguageIds: readonly string[] | null
  /**
   * Finished sentence shown above the language picker while the lock applies. It
   * states what will run, including what Auto-detect resolves to, so the picker
   * never implies a second trip is required.
   */
  lockNote: string | null
  /** Marks the Speech Model the app suggests for multilingual dictation. */
  recommended?: boolean
}

/** The Transcription Language id meaning "the user expressed no preference". */
const AUTO_LANGUAGE_ID = 'auto'

/**
 * Cohere Transcribe's 14 languages as picker ids (both Mandarin rows are its
 * `zh`). Keep in sync with `Variant.cohereTranscribeLanguages` in Swift.
 */
const COHERE_TRANSCRIBE_LANGUAGE_IDS = [
  'ar',
  'de',
  'el',
  'en',
  'es',
  'fr',
  'it',
  'ja',
  'ko',
  'nl',
  'pl',
  'pt',
  'vi',
  'zh-cn',
  'zh-tw',
] as const

/**
 * Whisper base's quantization: Android runs q8_0 (81,768,585 bytes, faster on a
 * phone CPU at the same English WER), iOS q5_1. Keep in step with
 * `SpeechModelCatalog.kt` and `SpeechModelCatalog.swift`.
 */
const WHISPER_BASE =
  Platform.OS === 'android'
    ? { quantization: 'Q8_0', sizeMb: '82' }
    : { quantization: 'Q5_1', sizeMb: '57' }

/**
 * Parakeet V3 and Fluid Speech Pro run on the GPU on iOS, where they are fast. Android runs
 * them on the CPU, where they are the slowest Speech Models (RTF 0.55 on the moto g06 power,
 * docs/android-model-measurements-2026-12.md).
 */
const PARAKEET_DESCRIPTION =
  process.env.EXPO_OS === 'android'
    ? "~675 MB. Takes about half the recording's length to transcribe on most phones. Detects the language itself."
    : '~675 MB. Fast, detects the language itself.'

export const SPEECH_MODELS: readonly SpeechModel[] = [
  {
    // NVIDIA's original Parakeet TDT 0.6B v3, from Codictate's mirror as a q4_k GGUF
    // (675,200,864 bytes). It takes no language input, so it is locked to automatic.
    variant: 'parakeet',
    label: 'Parakeet V3',
    meta: 'NVIDIA · 25 European languages',
    sizeMb: '675',
    description: PARAKEET_DESCRIPTION,
    acceptedLanguageIds: ['auto'],
    lockNote:
      'Parakeet V3 detects the language itself, so the language stays on Auto-detect.',
  },
  {
    // FluidVoice's fine-tune of Parakeet, not NVIDIA's: the copy always says so.
    // q4_k GGUF (675,201,184 bytes) from Codictate's mirror, locked to automatic.
    variant: 'fluid_speech_pro',
    label: 'Fluid Speech Pro',
    meta: "FluidVoice's Parakeet fine-tune · 25 European languages",
    sizeMb: '675',
    description: PARAKEET_DESCRIPTION,
    acceptedLanguageIds: ['auto'],
    lockNote:
      'Fluid Speech Pro detects the language itself, so the language stays on Auto-detect.',
    recommended: true,
  },
  {
    // Cohere Labs' Transcribe 2 Nano as a q4_k GGUF (283,641,920 bytes), downloaded
    // from crispasr's maintainer's repo at a pinned commit, with no Mirror. 14
    // languages, no Danish; it detects among them on Auto-detect, so `auto` stays
    // `auto`. Its Raw Transcript is always the clean one.
    variant: 'cohere_transcribe_2_nano',
    label: 'Cohere Transcribe 2 Nano',
    meta: 'Cohere Labs · 14 languages',
    sizeMb: '284',
    description: '14 languages, no Danish. Small and quick.',
    acceptedLanguageIds: COHERE_TRANSCRIBE_LANGUAGE_IDS,
    lockNote:
      'Cohere Transcribe 2 Nano transcribes 14 languages, and no Danish. Auto-detect picks among them.',
  },
  {
    variant: 'base',
    label: `Base (${WHISPER_BASE.quantization})`,
    meta: `Whisper · ~${WHISPER_BASE.sizeMb} MB`,
    sizeMb: WHISPER_BASE.sizeMb,
    description: 'Default model.',
    acceptedLanguageIds: null,
    lockNote: null,
  },
  {
    variant: 'base_en',
    label: `Base.en (${WHISPER_BASE.quantization})`,
    meta: `Whisper · ~${WHISPER_BASE.sizeMb} MB`,
    sizeMb: WHISPER_BASE.sizeMb,
    description: 'Good for English only.',
    acceptedLanguageIds: ['en'],
    lockNote: `Base.en (${WHISPER_BASE.quantization}) transcribes English only. Auto-detect runs as English.`,
  },
  {
    variant: 'hviske',
    label: 'Hviske V5 Tiny Q5',
    meta: '~181 MB',
    sizeMb: '181',
    description: 'Danish only. 11.3 WER.',
    acceptedLanguageIds: ['da'],
    lockNote:
      'Hviske V5 Tiny Q5 transcribes Danish only. Auto-detect runs as Danish.',
  },
  {
    // The size is the GGUF (134,710,976 bytes) plus the ekko-pnc runtime files
    // (24,726,887 bytes), 152 MiB: downloading ekko also fetches the Punctuation
    // Model, which always runs on its lowercase, unpunctuated Raw Transcript.
    // Both WERs are desktop's FLEURS da_dk Benchmark Runs on the Raw Transcript.
    variant: 'ekko',
    label: 'Ekko V1 Tiny Q5',
    meta: '~152 MB',
    sizeMb: '152',
    description:
      'Danish only. Best Danish accuracy, adds punctuation, 9.9 WER.',
    acceptedLanguageIds: ['da'],
    lockNote:
      'Ekko V1 Tiny Q5 transcribes Danish only. Auto-detect runs as Danish.',
  },
]

const BY_VARIANT = new Map(SPEECH_MODELS.map((m) => [m.variant, m]))

export function speechModelFor(variant: string): SpeechModel | undefined {
  return BY_VARIANT.get(variant as ModelVariant)
}

export function speechModelLabel(variant: string): string {
  return BY_VARIANT.get(variant as ModelVariant)?.label ?? variant
}

export function speechModelMeta(variant: string): string {
  return BY_VARIANT.get(variant as ModelVariant)?.meta ?? ''
}

export function speechModelSizeMb(variant: string): string {
  return BY_VARIANT.get(variant as ModelVariant)?.sizeMb ?? '?'
}

export function speechModelDescription(variant: string): string | undefined {
  return BY_VARIANT.get(variant as ModelVariant)?.description
}

export function isRecommendedSpeechModel(variant: string): boolean {
  return BY_VARIANT.get(variant as ModelVariant)?.recommended === true
}

/** `null` means the Speech Model accepts every Transcription Language. */
export function acceptedLanguageIdsFor(
  variant: string
): readonly string[] | null {
  return BY_VARIANT.get(variant as ModelVariant)?.acceptedLanguageIds ?? null
}

export function acceptsTranscriptionLanguage(
  variant: string,
  languageId: string
): boolean {
  // `auto` is the absence of a choice, not a conflicting one. A Speech Model locked
  // to one language takes it and runs that language instead, one locked to several
  // detects among them, so only an explicitly picked other language conflicts.
  if (languageId === AUTO_LANGUAGE_ID) return true
  const accepted = acceptedLanguageIdsFor(variant)
  return accepted == null || accepted.includes(languageId)
}

/**
 * The Transcription Language that will actually run: a Locked Speech Model resolves
 * `auto` to its pinned language, everything else keeps the stored id. Mirrors
 * `ModelManager.Variant.resolvedLanguageId` in Swift, which is where the value an
 * engine receives is decided; this copy exists only so the UI can say what will happen.
 */
export function resolveTranscriptionLanguageId(
  variant: string,
  languageId: string
): string {
  const pinned = lockedLanguageIdFor(variant)
  if (pinned == null || languageId !== AUTO_LANGUAGE_ID) return languageId
  return pinned
}

/**
 * The one language a Locked Speech Model pins to, or `null` when unlocked or
 * locked to several languages.
 */
export function lockedLanguageIdFor(variant: string): string | null {
  const accepted = acceptedLanguageIdsFor(variant)
  if (accepted == null || accepted.length !== 1) return null
  return accepted[0]
}

export function languageLockNoteFor(variant: string): string | null {
  return BY_VARIANT.get(variant as ModelVariant)?.lockNote ?? null
}
