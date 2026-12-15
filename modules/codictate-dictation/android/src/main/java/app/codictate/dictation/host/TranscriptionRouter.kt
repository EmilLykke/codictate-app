package app.codictate.dictation.host

import android.util.Log
import app.codictate.dictation.SpeechEngine
import app.codictate.dictation.SpeechModel
import app.codictate.dictation.engine.TranscriptionEngine
import app.codictate.dictation.engine.punctuation.PunctuationRestorer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Holds the loaded engines and runs one transcription at a time. The port of the
 * `TranscriptionRouter` in `targets/codictateapp/KeyboardHostRecorder.swift`: one engine per
 * Speech Engine, loaded lazily with the selected Speech Model's weights and kept until the
 * Speech Model changes, is deleted, or memory runs short.
 *
 * Every engine call (load, warm-up, transcribe, release) runs under one [Mutex], so a
 * release waits for the transcription already running on it.
 */
class TranscriptionRouter internal constructor(
  private val models: ModelManager,
  private val formatting: FormattingManager,
  private val profile: PhoneProfile,
  private val scope: CoroutineScope,
) {
  private class Loaded(val path: String, val engine: TranscriptionEngine)

  private val mutex = Mutex()

  /** ekko-pnc for ekko's Raw Transcript. Loads on first use; serializes its own calls. */
  private val punctuation = PunctuationRestorer(models.punctuationModelDirectory.path)

  /** Guarded by [mutex]. */
  private val loaded = mutableMapOf<SpeechEngine, Loaded>()

  /** The steps after recording, with this router's engines. */
  fun pipeline(readiness: DictationReadiness): TranscriptionPipeline = TranscriptionPipeline(
    readiness = { model, languageId -> readiness.resolve(model, languageId) },
    engine = { model -> engineFor(model) },
    punctuation = punctuation,
    format = { text, languageId, audioSeconds ->
      formatting.formatIfEligible(text, languageId) { seconds -> profile.recordFormatting(audioSeconds, seconds) }
    },
    timed = profile::recordTranscription,
  )

  /** Runs [pipeline] for one turn, after any transcription already running. */
  suspend fun transcribe(
    pipeline: TranscriptionPipeline,
    wavPath: String,
    model: SpeechModel,
    languageId: String,
  ): TranscriptionPipeline.Outcome = mutex.withLock {
    pipeline.transcribe(wavPath, model, languageId)
  }

  /**
   * Starts loading the selected Speech Model when recording starts, so the load runs while
   * the user speaks: the engines iOS warms (Parakeet V3, Fluid Speech Pro and ekko) and,
   * unlike iOS, Whisper, whose load on a phone's CPU would otherwise add to the wait after
   * every first turn. hviske and Cohere Transcribe are not warmed.
   *
   * Fire-and-forget: it returns at once and touches the disk only on [scope]. It runs under
   * [mutex], so a [transcribe] of the same turn waits for it rather than loading again, and
   * [engineFor] frees the other Speech Model on the same engine (Base or Base.en), so only
   * the selected one is held.
   *
   * S1-mini loads beside it, on its own thread, when it is on and the turn can be English.
   */
  fun warmUpForRecording(model: SpeechModel) {
    formatting.prewarmForRecording(model)
    if (model.engine !in WARMED_ENGINES || !EngineFactory.supports(model)) return
    if (model.engine == SpeechEngine.EKKO) {
      // Its own worker, not the engine mutex: it loads beside the engine, as on iOS.
      scope.launch { if (models.isReady(model)) punctuation.warmUp() }
    }
    scope.launch {
      if (!models.isReady(model)) return@launch
      try {
        mutex.withLock { engineFor(model).warmUp() }
      } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
      } catch (error: Throwable) {
        Log.w(TAG, "${model.id} warm-up failed: ${error.message}")
      }
    }
  }

  /** Frees the engine running this Speech Model, after any transcription queued on it. */
  fun release(model: SpeechModel) {
    Log.i(TAG, "Releasing ${model.engine.id} before ${model.id} is deleted")
    releaseEngines(setOf(model.engine))
    if (model.engine == SpeechEngine.EKKO) punctuation.release()
  }

  /**
   * Frees what iOS frees on a memory warning (ekko, Parakeet, Cohere Transcribe), ekko-pnc and
   * S1-mini; Whisper and hviske stay.
   */
  fun releaseUnderMemoryPressure() {
    releaseEngines(MEMORY_PRESSURE_RELEASED)
    punctuation.release()
    formatting.releaseUnderMemoryPressure()
  }

  private fun releaseEngines(kinds: Set<SpeechEngine>) {
    scope.launch {
      mutex.withLock {
        for (kind in kinds) loaded.remove(kind)?.engine?.release()
      }
    }
  }

  /** Under [mutex]. The engine loaded with this Speech Model's installed weights. */
  private fun engineFor(model: SpeechModel): TranscriptionEngine {
    val path = models.installedPath(model)
      ?: throw HostException(DictationReadinessState.message(DictationBlockedReason.WEIGHTS_MISSING, model))
    loaded[model.engine]?.let { current ->
      if (current.path == path) return current.engine
      // Another Speech Model on the same engine (Base and Base.en): one loaded at a time.
      current.engine.release()
      loaded.remove(model.engine)
    }
    val engine = EngineFactory.create(model, path)
    loaded[model.engine] = Loaded(path, engine)
    return engine
  }

  private companion object {
    const val TAG = "CodictateRouter"
    val WARMED_ENGINES = setOf(SpeechEngine.PARAKEET, SpeechEngine.EKKO, SpeechEngine.WHISPER)
    val MEMORY_PRESSURE_RELEASED = setOf(SpeechEngine.EKKO, SpeechEngine.PARAKEET, SpeechEngine.COHERE_TRANSCRIBE)
  }
}
