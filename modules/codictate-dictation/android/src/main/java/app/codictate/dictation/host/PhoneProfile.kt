package app.codictate.dictation.host

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import app.codictate.dictation.SpeechModel
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The phone's Memory Tier: how much RAM it has, read once per process from `ActivityManager`
 * (`MemoryInfo.totalMem` and `isLowRamDevice()`), and what that lets it offer
 * (docs/android-model-measurements-2026-12.md, "Memory thresholds"). `id` is the string JS reads.
 */
enum class MemoryTier(val id: String) {
  /** 3.5 GiB and up: everything, with no memory note. */
  FULL("full"),

  /** 2.5 to 3.5 GiB: everything, and S1-mini's setting says what it needs while it runs. */
  LIMITED("limited"),

  /**
   * Below 2.5 GiB, or a low-RAM device: Parakeet V3, Fluid Speech Pro, Cohere Transcribe 2
   * Nano and S1-mini are hidden, never offered anywhere.
   */
  LOW("low");

  fun offers(model: SpeechModel): Boolean = this != LOW || model !in HIDDEN_WHEN_LOW

  /** Whether S1-mini, the only Formatting Model, is offered. */
  val offersFormatting: Boolean
    get() = this != LOW

  companion object {
    private const val TAG = "CodictateHost"
    private const val GIB = 1024.0 * 1024 * 1024
    private val HIDDEN_WHEN_LOW = setOf(
      SpeechModel.PARAKEET,
      SpeechModel.FLUID_SPEECH_PRO,
      SpeechModel.COHERE_TRANSCRIBE_2_NANO,
    )

    fun of(totalBytes: Long, lowRamDevice: Boolean): MemoryTier = when {
      lowRamDevice || totalBytes < 2.5 * GIB -> LOW
      totalBytes < 3.5 * GIB -> LIMITED
      else -> FULL
    }

    fun read(context: Context): MemoryTier {
      val manager = context.getSystemService(ActivityManager::class.java) ?: return FULL
      val info = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
      val tier = of(info.totalMem, manager.isLowRamDevice)
      Log.i(
        TAG,
        "Memory Tier %s (%.2f GiB, low-RAM device %b)".format(
          Locale.ROOT, tier.id, info.totalMem / GIB, manager.isLowRamDevice,
        ),
      )
      return tier
    }
  }
}

/**
 * What this phone can run and how fast: the one place that answers the Memory Tier, which
 * Speech Models are offered, and the expected real-time factor (RTF: seconds of work per
 * second of speech) of each Speech Model and of S1-mini. The Speech Model list's "Slow on
 * this phone" note, S1-mini's settings note and the Long-recording caution all read it.
 *
 * The expected RTF is this phone's Measured Speed: the median of the last [KEPT_SAMPLES]
 * turns of at least [MIN_SAMPLE_AUDIO_SECONDS] (shorter turns overstate it: Whisper encodes a
 * full 30 s window whatever the length), kept in [HostSettings]. Until a Speech Model has
 * [MIN_SAMPLES] of them, a phone with at most two cores at 2.0 GHz or faster assumes the
 * moto g06 power's measured RTF, and any other phone assumes nothing.
 */
class PhoneProfile internal constructor(
  val memoryTier: MemoryTier,
  /** At most two cores reach 2.0 GHz; null when `cpufreq` could not be read. */
  private val fewFastCores: Boolean?,
  private val settings: HostSettings,
) {
  fun offers(model: SpeechModel): Boolean = memoryTier.offers(model)

  val offersFormatting: Boolean
    get() = memoryTier.offersFormatting

  /** Seconds of work per second of speech for [model] on this phone, or null when unknown. */
  fun expectedRtf(model: SpeechModel): Double? =
    median(settings.speedSamples(model.id)) ?: PRIOR_RTF[model]?.takeIf { fewFastCores == true }

  /** Seconds S1-mini adds per second of speech on this phone, or null when unknown. */
  fun expectedFormattingCost(): Double? =
    median(settings.speedSamples(S1_MINI_KEY)) ?: PRIOR_S1_MINI_COST.takeIf { fewFastCores == true }

  /** The Speech Model list's note, or null when the Speech Model is not slow here. */
  fun speedNote(model: SpeechModel): String? {
    val rtf = expectedRtf(model)?.takeIf { it >= SLOW_RTF } ?: return null
    return "Slow on this phone: about ${perMinute(rtf)} s per minute of speech"
  }

  /** S1-mini's settings note: the memory it needs on a Limited phone, and its cost on a slow one. */
  fun formattingNote(): String? {
    if (!offersFormatting) return null
    val parts = mutableListOf<String>()
    if (memoryTier == MemoryTier.LIMITED) parts += "Needs about 700 MB while it runs."
    expectedFormattingCost()?.takeIf { it >= SLOW_RTF }?.let {
      parts += "Adds about ${perMinute(it)} s per minute of speech on this phone."
    }
    return parts.joinToString(" ").ifEmpty { null }
  }

  /** One engine run of [model]: [seconds] of work for [audioSeconds] of speech. */
  fun recordTranscription(model: SpeechModel, audioSeconds: Double, seconds: Double) =
    record(model.id, audioSeconds, seconds)

  /** One S1-mini run on the transcript of [audioSeconds] of speech. */
  fun recordFormatting(audioSeconds: Double, seconds: Double) = record(S1_MINI_KEY, audioSeconds, seconds)

  private fun record(key: String, audioSeconds: Double, seconds: Double) {
    if (audioSeconds < MIN_SAMPLE_AUDIO_SECONDS || seconds <= 0) return
    val rtf = seconds / audioSeconds
    val samples = settings.addSpeedSample(key, rtf, KEPT_SAMPLES)
    Log.i(
      TAG,
      "[Speed] %s %.1f s audio in %.2f s (RTF %.3f); median %s of %d turns".format(
        Locale.ROOT, key, audioSeconds, seconds, rtf,
        median(samples)?.let { "%.3f".format(Locale.ROOT, it) } ?: "none yet", samples.size,
      ),
    )
  }

  companion object {
    private const val TAG = "CodictateHost"
    private const val S1_MINI_KEY = "s1-mini"
    /** An RTF from here up is slow enough to say so. */
    const val SLOW_RTF = 0.4
    private const val MIN_SAMPLES = 3
    private const val KEPT_SAMPLES = 5
    private const val MIN_SAMPLE_AUDIO_SECONDS = 10.0
    private const val FAST_CORE_KHZ = 2_000_000L

    /** The moto g06 power's RTF on long audio, model loaded (the measurements doc's speed table). */
    private val PRIOR_RTF = mapOf(
      SpeechModel.PARAKEET to 0.55,
      SpeechModel.FLUID_SPEECH_PRO to 0.55,
      SpeechModel.COHERE_TRANSCRIBE_2_NANO to 0.21,
      SpeechModel.BASE to 0.18,
      SpeechModel.BASE_EN to 0.17,
      SpeechModel.HVISKE to 0.30,
      SpeechModel.EKKO to 0.25,
    )

    /** S1-mini there: 33 s for a 63 s turn, about half a minute per minute of speech. */
    private const val PRIOR_S1_MINI_COST = 0.55

    /** Reads the cores' top speeds; once, as the Host starts. */
    internal fun read(memoryTier: MemoryTier, settings: HostSettings): PhoneProfile =
      PhoneProfile(memoryTier, readFewFastCores(), settings)

    /** Whether at most two cores reach 2.0 GHz, from `cpuinfo_max_freq`; null when unreadable. */
    private fun readFewFastCores(): Boolean? {
      val speeds = (File("/sys/devices/system/cpu").listFiles() ?: emptyArray())
        .filter { it.name.matches(Regex("cpu\\d+")) }
        .mapNotNull { core ->
          try {
            File(core, "cpufreq/cpuinfo_max_freq").readText().trim().toLongOrNull()
          } catch (_: Exception) {
            null
          }
        }
      if (speeds.isEmpty()) {
        Log.i(TAG, "Core speeds unreadable; no assumed speed")
        return null
      }
      val fast = speeds.count { it >= FAST_CORE_KHZ }
      Log.i(TAG, "${speeds.size} cores, $fast at 2.0 GHz or faster")
      return fast <= 2
    }

    fun median(samples: List<Double>): Double? {
      if (samples.size < MIN_SAMPLES) return null
      val sorted = samples.sorted()
      val middle = sorted.size / 2
      return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2
    }

    private fun perMinute(rtf: Double): Int = (60 * rtf).roundToInt()
  }
}
