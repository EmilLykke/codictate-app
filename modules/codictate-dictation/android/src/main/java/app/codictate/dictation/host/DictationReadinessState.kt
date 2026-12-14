package app.codictate.dictation.host

import app.codictate.dictation.SpeechModel

/**
 * Why a Dictation turn cannot start. A closed set of exactly four, the port of
 * `targets/codictateapp/DictationReadinessState.swift`; the ids are the contract with the
 * `DictationBlockedReason` union in `modules/codictate-dictation/index.ts`. Do not add a
 * fifth without adding it there and on iOS too.
 */
enum class DictationBlockedReason(val id: String) {
  WEIGHTS_MISSING("weightsMissing"),
  DOWNLOAD_IN_PROGRESS("downloadInProgress"),
  LANGUAGE_UNSUPPORTED_BY_MODEL("languageUnsupportedByModel"),
  MIC_PERMISSION_MISSING("micPermissionMissing"),
}

/**
 * The answer to "can a Dictation turn start right now": runnable, or blocked with exactly
 * one reason. No third state, no substitution of a different Speech Model, no fallback.
 */
data class DictationReadinessState(
  val blocked: Boolean,
  val reason: DictationBlockedReason?,
  val message: String?,
) {
  /** `reason` and `message` are present but null when nothing is blocked. */
  fun toMap(): Map<String, Any?> = mapOf(
    "blocked" to blocked,
    "reason" to reason?.id,
    "message" to message,
  )

  companion object {
    val RUNNABLE = DictationReadinessState(false, null, null)

    /**
     * Exactly one reason is reported, and the order decides which, as on iOS: a denied
     * microphone blocks every Speech Model; a Language Lock conflict is next, because no
     * download fixes it; a download in flight shadows the `weightsMissing` it is handling.
     *
     * Android only: a Speech Model whose engine is not built for Android yet is
     * `weightsMissing` with its own message, after the Language Lock and before any
     * download state, since no download can make it run.
     */
    fun resolve(
      model: SpeechModel,
      languageId: String,
      micPermissionDenied: Boolean,
      engineAvailable: Boolean,
      downloadInProgress: Boolean,
      modelIsReady: () -> Boolean,
    ): DictationReadinessState {
      if (micPermissionDenied) return blocked(DictationBlockedReason.MIC_PERMISSION_MISSING, model)
      if (!model.accepts(languageId)) {
        return blocked(DictationBlockedReason.LANGUAGE_UNSUPPORTED_BY_MODEL, model)
      }
      if (!engineAvailable) {
        return DictationReadinessState(
          true,
          DictationBlockedReason.WEIGHTS_MISSING,
          notOnAndroidYetMessage(model),
        )
      }
      if (downloadInProgress) return blocked(DictationBlockedReason.DOWNLOAD_IN_PROGRESS, model)
      if (!modelIsReady()) return blocked(DictationBlockedReason.WEIGHTS_MISSING, model)
      return RUNNABLE
    }

    fun notOnAndroidYetMessage(model: SpeechModel): String =
      "${model.label} is not available on Android yet."

    private fun blocked(reason: DictationBlockedReason, model: SpeechModel) =
      DictationReadinessState(true, reason, message(reason, model))

    /** Exhaustive by construction: a fifth reason cannot compile without its message. */
    fun message(reason: DictationBlockedReason, model: SpeechModel): String = when (reason) {
      DictationBlockedReason.WEIGHTS_MISSING -> "${model.label} is not downloaded yet."
      DictationBlockedReason.DOWNLOAD_IN_PROGRESS -> "${model.label} is still downloading."
      DictationBlockedReason.LANGUAGE_UNSUPPORTED_BY_MODEL ->
        "${model.label} only supports ${model.languageLockLabel}. Change the language in Settings."
      DictationBlockedReason.MIC_PERMISSION_MISSING ->
        "Microphone access is off. Turn it on in Settings > Apps > Codictate > Permissions."
    }
  }
}
