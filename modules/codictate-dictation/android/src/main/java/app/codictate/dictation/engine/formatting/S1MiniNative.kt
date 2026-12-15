package app.codictate.dictation.engine.formatting

import app.codictate.dictation.engine.EngineLibrary

/**
 * `libcodictate_llama_jni.so` (src/main/cpp/s1mini_jni.cpp over s1mini.cpp), linked only
 * against our llama.cpp build, `libcodictate_llama.so` (docs/adr/0006), or their `_v80` baseline
 * variants on an ARMv8.0 CPU ([EngineLibrary]). Loading this object loads both libraries;
 * [S1MiniRunner] is its only caller.
 */
internal object S1MiniNative {
    init {
        EngineLibrary.LLAMA.load()
    }

    /**
     * Maps the GGUF and loads it on the CPU. `repack` copies the Q4_K and Q6_K weights into
     * llama.cpp's dotprod layout (anonymous memory) instead of running from the mapped file.
     * The handle also holds the context [format] keeps between calls. Throws
     * [IllegalStateException] when it cannot load.
     */
    external fun load(modelPath: String, repack: Boolean): Long

    /**
     * Reads the parts of the GGUF at [modelPath] that are not in the page cache, once and in
     * order, so the weights' first use does not page them in from flash. Returns {file bytes,
     * bytes cached before, bytes read, milliseconds}. Never throws; a file it cannot read is
     * left to the page faults.
     */
    external fun pageIn(modelPath: String): LongArray

    /**
     * Reads the next piece (at most [maxTokens]) of the prompt prefix every [format] with
     * [styling] and [context] starts with (the system prompt and the control line) into the
     * kept context. Returns {tokens still to read (0: all cached; -2: stopped by
     * [setPrewarmYield], call again once it is off; -1: failed or cancelled, see
     * [cancelPending]), prefix tokens, tokens cached before, tokens read}.
     */
    external fun prewarm(handle: Long, styling: String, context: String, threads: Int, epoch: Long, maxTokens: Int): IntArray

    /** Frees the model behind [handle] and the context kept with it. Never while a [format] on it runs. */
    external fun free(handle: Long)

    /** Read when a request is made, and passed to [format]. */
    external fun cancelEpoch(): Long

    /**
     * Abandons every [format] whose epoch was read before this call: a running one stops at
     * its next token, or inside the decode it is in, and throws "cancelled".
     */
    external fun cancelPending()

    /**
     * While on, a [prewarm] stops inside the decode it is in and starts none (it returns -2).
     * Process-wide. Never stops a [format].
     */
    external fun setPrewarmYield(yield: Boolean)

    /**
     * Cleans one chunk with S1-mini's documented prompt (`[Structure: lists]` always). Returns
     * the trimmed result as UTF-8 (empty: a successful cleanup with no output). Throws
     * [IllegalStateException] with the reason on any fault. Reads only the part of the prompt
     * that differs from the previous call's (the system prompt, and the control line while
     * `styling` and `context` stay, are read once), with the same output as reading it all.
     */
    external fun format(
        handle: Long,
        transcriptUtf8: ByteArray,
        styling: String,
        context: String,
        threads: Int,
        epoch: Long,
    ): ByteArray
}
