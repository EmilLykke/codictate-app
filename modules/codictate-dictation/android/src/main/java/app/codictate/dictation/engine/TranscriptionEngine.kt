package app.codictate.dictation.engine

/**
 * One ASR backend, the Android counterpart of `targets/codictateapp/TranscriptionEngine.swift`.
 *
 * `languageId` is a Transcription Language picker id, already resolved against the selected
 * Speech Model (a Speech Model with a pinned language never receives a bare `auto`). Each
 * engine converts it to its Harness's language code at its own boundary.
 *
 * `wavPath` is a 16 kHz mono 16-bit PCM WAV file. The Host serializes calls, so only one
 * transcription runs at a time. Engines never download: they are given the weights' path.
 */
interface TranscriptionEngine {
    /** Returns the transcript. Throws [NoSpeechException] when the run heard no words. */
    suspend fun transcribe(wavPath: String, languageId: String): String

    /** Loads the weights ahead of the first [transcribe], while the user speaks. */
    suspend fun warmUp() {}

    /** Frees the weights and native memory. The engine is unusable afterwards. */
    fun release()
}

/** The run succeeded but heard no words. Its message is the one the Host shows. */
class NoSpeechException : Exception("No speech detected.")
