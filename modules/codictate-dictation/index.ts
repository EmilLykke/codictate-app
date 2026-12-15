import {
  NativeModule,
  requireNativeModule,
  type EventSubscription,
} from "expo-modules-core";

export type DictationPhase =
  | "idle"
  | "start"
  | "recording"
  | "stop_requested"
  | "processing"
  | "ready"
  | "failed";

export type DictationSource = "host" | "keyboard" | "intent" | "voice_input";

export type DictationStateSnapshot = {
  phase: DictationPhase;
  transcript: string | null;
  error: string | null;
  source: DictationSource | null;
  /** Android: "Long recording: about N s" while a long turn transcribes. */
  caution?: string | null;
};

export type StateChangeEvent = {
  phase: DictationPhase;
  error?: string;
  /** Android, with `processing`: "Long recording: about N s" when the wait will be long. */
  caution?: string;
};

export type TranscriptEvent = { transcript: string };
export type ErrorEvent = { message: string };

export type ModelVariant =
  | "parakeet"
  | "base"
  | "base_en"
  | "hviske"
  | "ekko"
  | "fluid_speech_pro"
  | "cohere_transcribe_2_nano";
export type ModelProgressEvent = { variant: ModelVariant; progress: number };
export type ModelDownloadEndedEvent = { variant: ModelVariant };
export type PreferredModelChangeEvent = { variant: string };
export type ModelInfo = {
  variant: ModelVariant;
  ready: boolean;
  size: number;
  /** Android: a download is in flight, with its last progress (0 to 1). */
  downloading?: boolean;
  progress?: number | null;
  /**
   * Android: "Slow on this phone: about N s per minute of speech", from the phone's measured
   * speed. Android also leaves out the Speech Models its Memory Tier hides.
   */
  speedNote?: string | null;
};

export type FormattingModel = "off" | "s1-mini";
export type FormattingStyle =
  | "casual"
  | "semi-casual"
  | "semi-formal"
  | "formal";
export type FormattingContext = "general" | "email";
export type FormattingModelProgressEvent = { progress: number };
export type FormattingSettingsChangeEvent = { model: FormattingModel };
export type FormattingModelStatus = {
  ready: boolean;
  downloading: boolean;
  size: number;
  expectedSize: number;
  path: string | null;
  /** Android: the running download's last progress (0 to 1), while `downloading`. */
  progress?: number;
  error?: string;
  /** Android: false where the phone's Memory Tier hides S1-mini. */
  offered?: boolean;
  /** Android: S1-mini's note for this phone (memory it needs, time it adds), or null. */
  note?: string | null;
};

/** Closed set. The Host produces the message for each one; JS only renders it. */
export type DictationBlockedReason =
  | "weightsMissing"
  | "downloadInProgress"
  | "languageUnsupportedByModel"
  | "micPermissionMissing";

/**
 * Whether the current (Speech Model, Transcription Language, permissions)
 * combination can start a Dictation turn. Computed in the Host, because keyboard
 * and Action Button dictation run with no React Native process alive.
 */
export type DictationReadiness =
  | { blocked: false; reason: null; message: null }
  | { blocked: true; reason: DictationBlockedReason; message: string };

type CodictateDictationEvents = {
  onStateChange: (event: StateChangeEvent) => void;
  onTranscript: (event: TranscriptEvent) => void;
  onError: (event: ErrorEvent) => void;
  onModelProgress: (event: ModelProgressEvent) => void;
  onModelDownloadEnded: (event: ModelDownloadEndedEvent) => void;
  onFormattingModelProgress: (event: FormattingModelProgressEvent) => void;
  onFormattingModelStatus: (event: FormattingModelStatus) => void;
  onPreferredModelChange: (event: PreferredModelChangeEvent) => void;
  onFormattingSettingsChange: (event: FormattingSettingsChangeEvent) => void;
  "codictate.readiness.changed": (event: DictationReadiness) => void;
};

declare class CodictateDictationNativeModule extends NativeModule<CodictateDictationEvents> {
  start(source?: DictationSource): Promise<void>;
  stop(): Promise<void>;
  cancel(): Promise<void>;
  getState(): Promise<DictationStateSnapshot>;
  consumeTranscript(): Promise<string | null>;
  acknowledgeError(): Promise<void>;
  isModelReady(variant?: ModelVariant): Promise<boolean>;
  ensureModel(variant?: ModelVariant): Promise<void>;
  deleteModel(variant?: ModelVariant): Promise<void>;
  listModels(): Promise<ModelInfo[]>;
  getPreferredModel(): Promise<ModelVariant>;
  setPreferredModel(variant: ModelVariant): Promise<void>;
  getTranscriptionLanguageId(): string;
  setTranscriptionLanguageId(id: string): void;
  getDictationReadiness(): DictationReadiness;
  getFormattingModel(): FormattingModel;
  setFormattingModel(model: FormattingModel): void;
  getFormattingStyle(): FormattingStyle;
  setFormattingStyle(style: FormattingStyle): void;
  getFormattingContext(): FormattingContext;
  setFormattingContext(context: FormattingContext): void;
  isFormattingModelReady(): Promise<boolean>;
  ensureFormattingModel(): Promise<string>;
  deleteFormattingModel(): Promise<void>;
  getFormattingModelStatus(): Promise<FormattingModelStatus>;
  getKeyboardWarmDuration(): Promise<number>;
  setKeyboardWarmDuration(seconds: number): Promise<void>;
  isKeyboardWarmSessionActive(): Promise<boolean>;
  endKeyboardWarmSession(): Promise<void>;
  getKeyboardStatus(): KeyboardStatus;
  openKeyboardSettings(): Promise<void>;
  showKeyboardPicker(): Promise<void>;
  requestAddQuickSettingsTile(): Promise<QuickSettingsTileRequestResult>;
}

const Native =
  requireNativeModule<CodictateDictationNativeModule>("CodictateDictation");

export async function start(source: DictationSource = "host"): Promise<void> {
  return Native.start(source);
}

export async function stop(): Promise<void> {
  return Native.stop();
}

export async function cancel(): Promise<void> {
  return Native.cancel();
}

export async function getState(): Promise<DictationStateSnapshot> {
  return Native.getState();
}

/** Reads + clears any "ready" transcript sitting in App Group. Returns null when nothing is queued. */
export async function consumeTranscript(): Promise<string | null> {
  return Native.consumeTranscript();
}

export async function acknowledgeError(): Promise<void> {
  return Native.acknowledgeError();
}

export function onStateChange(
  listener: (event: StateChangeEvent) => void,
): EventSubscription {
  return Native.addListener("onStateChange", listener);
}

export function onTranscript(
  listener: (event: TranscriptEvent) => void,
): EventSubscription {
  return Native.addListener("onTranscript", listener);
}

export function onError(
  listener: (event: ErrorEvent) => void,
): EventSubscription {
  return Native.addListener("onError", listener);
}

export function onModelProgress(
  listener: (event: ModelProgressEvent) => void,
): EventSubscription {
  return Native.addListener("onModelProgress", listener);
}

/** A Speech Model download finished or failed, whichever screen started it. */
export function onModelDownloadEnded(
  listener: (event: ModelDownloadEndedEvent) => void,
): EventSubscription {
  return Native.addListener("onModelDownloadEnded", listener);
}

/**
 * The Speech Model changed outside JS: the keyboard's model switcher wrote it while
 * the Host was running. Re-read it with `getPreferredModel`. A suspended app misses
 * this, so callers also re-read on foreground.
 */
export function onPreferredModelChange(
  listener: (event: PreferredModelChangeEvent) => void,
): EventSubscription {
  return Native.addListener("onPreferredModelChange", listener);
}

/**
 * A formatting setting changed in the App Group: from JS or from the keyboard's
 * S1-mini switch. Re-read the settings.
 */
export function onFormattingSettingsChange(
  listener: (event: FormattingSettingsChangeEvent) => void,
): EventSubscription {
  return Native.addListener("onFormattingSettingsChange", listener);
}

export function onFormattingModelProgress(
  listener: (event: FormattingModelProgressEvent) => void,
): EventSubscription {
  return Native.addListener("onFormattingModelProgress", listener);
}

export function onFormattingModelStatus(
  listener: (event: FormattingModelStatus) => void,
): EventSubscription {
  return Native.addListener("onFormattingModelStatus", listener);
}

export async function isModelReady(
  variant: ModelVariant = "base",
): Promise<boolean> {
  return Native.isModelReady(variant);
}

export async function ensureModel(
  variant: ModelVariant = "base",
): Promise<void> {
  return Native.ensureModel(variant);
}

export async function deleteModel(
  variant: ModelVariant = "base",
): Promise<void> {
  return Native.deleteModel(variant);
}

export async function listModels(): Promise<ModelInfo[]> {
  return Native.listModels();
}

const KNOWN_VARIANTS: ModelVariant[] = [
  "parakeet",
  "base",
  "base_en",
  "hviske",
  "ekko",
  "fluid_speech_pro",
  "cohere_transcribe_2_nano",
];

export async function getPreferredModel(): Promise<ModelVariant> {
  const v = await Native.getPreferredModel();
  return KNOWN_VARIANTS.includes(v as ModelVariant)
    ? (v as ModelVariant)
    : "base";
}

export async function setPreferredModel(variant: ModelVariant): Promise<void> {
  return Native.setPreferredModel(variant);
}

/**
 * The Transcription Language id, from `TRANSCRIPTION_LANGUAGE_OPTIONS` or "auto".
 * Synchronous: it is a single App Group UserDefaults read, and the Host needs the
 * same value with no JS process alive.
 */
export function getTranscriptionLanguageId(): string {
  return Native.getTranscriptionLanguageId();
}

export function setTranscriptionLanguageId(id: string): void {
  Native.setTranscriptionLanguageId(id);
}

export function getDictationReadiness(): DictationReadiness {
  return Native.getDictationReadiness();
}

export function addDictationReadinessListener(
  listener: (readiness: DictationReadiness) => void,
): EventSubscription {
  return Native.addListener("codictate.readiness.changed", listener);
}

export function getFormattingModel(): FormattingModel {
  return Native.getFormattingModel();
}

export function setFormattingModel(model: FormattingModel): void {
  Native.setFormattingModel(model);
}

export function getFormattingStyle(): FormattingStyle {
  return Native.getFormattingStyle();
}

export function setFormattingStyle(style: FormattingStyle): void {
  Native.setFormattingStyle(style);
}

export function getFormattingContext(): FormattingContext {
  return Native.getFormattingContext();
}

export function setFormattingContext(context: FormattingContext): void {
  Native.setFormattingContext(context);
}

export async function isFormattingModelReady(): Promise<boolean> {
  return Native.isFormattingModelReady();
}

export async function ensureFormattingModel(): Promise<string> {
  return Native.ensureFormattingModel();
}

export async function deleteFormattingModel(): Promise<void> {
  return Native.deleteFormattingModel();
}

export async function getFormattingModelStatus(): Promise<FormattingModelStatus> {
  return Native.getFormattingModelStatus();
}

export async function getKeyboardWarmDuration(): Promise<number> {
  return Native.getKeyboardWarmDuration();
}

export async function setKeyboardWarmDuration(seconds: number): Promise<void> {
  return Native.setKeyboardWarmDuration(seconds);
}

export async function isKeyboardWarmSessionActive(): Promise<boolean> {
  return Native.isKeyboardWarmSessionActive();
}

export async function endKeyboardWarmSession(): Promise<void> {
  return Native.endKeyboardWarmSession();
}

/**
 * Android only: whether the Codictate keyboard is turned on in the system's keyboard
 * settings, and whether it is the keyboard text fields open with now.
 */
export type KeyboardStatus = { enabled: boolean; selected: boolean };

/** Android only. */
export function getKeyboardStatus(): KeyboardStatus {
  return Native.getKeyboardStatus();
}

/** Android only: the system's list of on-screen keyboards, where Codictate is turned on. */
export async function openKeyboardSettings(): Promise<void> {
  return Native.openKeyboardSettings();
}

/** Android only: the system's keyboard picker. */
export async function showKeyboardPicker(): Promise<void> {
  return Native.showKeyboardPicker();
}

/**
 * What the system's add-tile prompt answered. `unsupported` below Android 13, which has no
 * prompt, and when the system refused to show one.
 */
export type QuickSettingsTileRequestResult =
  | "added"
  | "alreadyAdded"
  | "notAdded"
  | "unsupported";

/**
 * Android only: asks for notifications (the tile's recording notification), then shows the
 * system's prompt to add the Codictate tile to Quick Settings.
 */
export async function requestAddQuickSettingsTile(): Promise<QuickSettingsTileRequestResult> {
  return Native.requestAddQuickSettingsTile();
}
