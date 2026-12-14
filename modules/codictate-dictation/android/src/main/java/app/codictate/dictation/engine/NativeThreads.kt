package app.codictate.dictation.engine

/**
 * The thread count every engine decodes with, crispasr's (Whisper, hviske, Cohere Transcribe)
 * and parakeet.cpp's (Parakeet V3, Fluid Speech Pro, ekko): all cores but two, between 4
 * (iOS's WhisperBridge.mm count, or every core of a smaller phone) and 8. On the moto g06
 * power (2x A75 + 6x A55) 6 threads are 25-30% faster than 4 for Whisper. 8 were a little
 * faster again on an idle phone, but ggml's threads wait for each other at every step, so with
 * any other app busy a decode at 8 took 5-7x longer; two spare cores keep that from happening.
 * parakeet.cpp's own default is 8, so its engine always sets this
 * (`parakeet_capi_set_threads`, our patch).
 *
 * Top level, not in an engine's native object, so reading it loads no library.
 */
internal val ENGINE_THREADS: Int = Runtime.getRuntime().availableProcessors().let { cores ->
    (cores - 2).coerceIn(minOf(cores, 4), 8)
}
