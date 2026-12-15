package app.codictate.dictation.engine

import android.util.Log
import java.io.File

/**
 * The native engines, each built in two CPU variants (docs/adr/0006,
 * scripts/android-cpu-variants.sh): tuned (`libcodictate_<engine>.so`, armv8.2-a with dotprod)
 * and baseline (`libcodictate_<engine>_v80.so`, plain armv8-a). The tuned one dies with SIGILL
 * on an ARMv8.0 CPU (Cortex-A53-only phones), which Google Play cannot filter out, so the
 * CPU's features choose the variant here, once per process, before any engine loads. Every
 * JNI object loads its engine through [load]; nothing else calls `System.loadLibrary` for an
 * engine.
 */
internal enum class EngineLibrary(private val baseName: String) {
    /** Whisper base, hviske and Cohere Transcribe 2 Nano. */
    CRISPASR("codictate_crispasr"),

    /** Parakeet V3, Fluid Speech Pro and ekko. */
    PARAKEET("codictate_parakeet"),

    /** S1-mini. */
    LLAMA("codictate_llama");

    /**
     * Loads the engine and its JNI wrapper in this phone's [CpuVariant]. Each wrapper is linked
     * against its own variant, so the pair always matches. A second call is a no-op.
     */
    @Synchronized
    fun load() {
        if (loaded) return
        val variant = CpuVariant.current
        val name = baseName + variant.suffix
        System.loadLibrary(name)
        System.loadLibrary("${name}_jni")
        loaded = true
        Log.i(TAG, "Loaded lib$name.so (${variant.label})")
    }

    private var loaded = false

    private companion object {
        const val TAG = "CodictateHost"
    }
}

internal enum class CpuVariant(val suffix: String, val label: String) {
    TUNED("", "tuned variant, armv8.2-a+dotprod"),
    BASELINE("_v80", "baseline variant, armv8-a");

    companion object {
        private const val TAG = "CodictateHost"

        /**
         * What the tuned variant needs beyond ARMv8.0, as /proc/cpuinfo names them: dotprod
         * (ggml's kernels) and the ARMv8.1 atomics and rounding multiply the compiler may emit
         * for armv8.2-a.
         */
        private val TUNED_FEATURES = listOf("asimddp", "atomics", "asimdrdm")

        /** This phone's variant, decided on first use and logged once. */
        val current: CpuVariant by lazy { detect() }

        /**
         * From the "Features" line of /proc/cpuinfo, the kernel's AT_HWCAP in words (the same
         * for every core). An app cannot open /proc/self/auxv (SELinux), and getauxval would
         * need a native library loaded before the choice. Unreadable means baseline, which
         * runs everywhere.
         */
        private fun detect(): CpuVariant {
            val features = try {
                File("/proc/cpuinfo").useLines { lines ->
                    lines.firstOrNull { it.startsWith("Features") }
                        ?.substringAfter(':')?.trim()?.split(Regex("\\s+"))?.toSet()
                }
            } catch (error: Exception) {
                Log.w(TAG, "Cannot read /proc/cpuinfo: $error")
                null
            }
            val missing = TUNED_FEATURES.filterNot { features?.contains(it) == true }
            val variant = if (missing.isEmpty()) TUNED else BASELINE
            val reason = when {
                features == null -> "no CPU features found"
                missing.isEmpty() -> "CPU has ${TUNED_FEATURES.joinToString(", ")}"
                else -> "CPU lacks ${missing.joinToString(", ")}"
            }
            Log.i(TAG, "Engine libraries: ${variant.label} ($reason)")
            return variant
        }
    }
}
