package app.codictate.dictation.engine.formatting

/**
 * `libcodictate_llama_jni.so` (src/main/cpp/s1mini_jni.cpp over s1mini.cpp), linked only
 * against our llama.cpp build, `libcodictate_llama.so` (docs/adr/0006). Loading this object
 * loads both libraries; [S1MiniRunner] is its only caller.
 */
internal object S1MiniNative {
    init {
        System.loadLibrary("codictate_llama")
        System.loadLibrary("codictate_llama_jni")
    }

    /**
     * Maps the GGUF and loads it on the CPU. `repack` copies the Q4_K and Q6_K weights into
     * llama.cpp's dotprod layout (anonymous memory) instead of running from the mapped file.
     * The handle also holds the context [format] keeps between calls. Throws
     * [IllegalStateException] when it cannot load.
     */
    external fun load(modelPath: String, repack: Boolean): Long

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
