package app.codictate.dictation.host

import app.codictate.dictation.SpeechEngine
import app.codictate.dictation.SpeechModel
import app.codictate.dictation.engine.CohereEngine
import app.codictate.dictation.engine.CohereTranscribeEngine
import app.codictate.dictation.engine.TranscriptionEngine
import app.codictate.dictation.engine.WhisperEngine

/** Builds the engine for one installed Speech Model's weights. */
fun interface EngineProvider {
  fun create(modelPath: String): TranscriptionEngine
}

/**
 * The Speech Engines built for Android. A Speech Model whose engine is missing here is "not
 * available on Android yet": Dictation Readiness blocks it and `ensureModel` rejects it.
 * Adding an engine is one line here (its catalog entry, URL and pins already exist).
 */
internal object EngineFactory {
  private val providers: Map<SpeechEngine, EngineProvider> = mapOf(
    // Whisper base and base.en, on crispasr's whisper backend.
    SpeechEngine.WHISPER to EngineProvider { path -> WhisperEngine(path) },
    // The Danish hviske, on crispasr's cohere backend.
    SpeechEngine.COHERE to EngineProvider { path -> CohereEngine(path) },
    // Cohere Transcribe 2 Nano, on crispasr's cohere_v2 backend.
    SpeechEngine.COHERE_TRANSCRIBE to EngineProvider { path -> CohereTranscribeEngine(path) },
  )

  fun supports(model: SpeechModel): Boolean = providers.containsKey(model.engine)

  fun create(model: SpeechModel, modelPath: String): TranscriptionEngine {
    val provider = providers[model.engine]
      ?: throw HostException(DictationReadinessState.notOnAndroidYetMessage(model))
    return provider.create(modelPath)
  }
}
