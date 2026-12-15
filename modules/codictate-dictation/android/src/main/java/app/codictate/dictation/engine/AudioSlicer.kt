package app.codictate.dictation.engine

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

/**
 * Where Codictate cuts a recording before parakeet.cpp or hviske sees it. A Kotlin port of
 * `targets/codictateapp/AudioSlicer.swift`, itself a port of desktop's `planVadSlices`
 * (codictate `src/bun/utils/whisper/engines/vad-slices.ts`), loudness path only: there is no
 * Silero pass, so speech always comes from loudness. Pure: samples in, slices out. Keep it in
 * step with both; the slice boundaries must match them sample for sample.
 *
 * The plan is WhisperX's cut-and-merge with faster-whisper's split rule:
 * 1. Loudness in 10 ms frames finds the pauses: a frame is silent when it is within a few dB
 *    of the recording's own noise floor (with `pauseBelowSpeechDb`, ekko's only, also when it
 *    is that far under the recording's speech level).
 * 2. Speech is the runs of loud frames with pauses shorter than `minPauseMs` bridged.
 * 3. Neighbouring speech is merged into slices. A pause up to `maxMergeGapMs` can stay in a
 *    slice; a longer one always ends it. Speech that fits under the cap is one slice.
 * 4. Speech that does not fit is cut in the back half of the cap, at the longest pause there
 *    (a gap between speech runs or a pause inside one; the later of two equal ones), else at
 *    the centre of the quietest 100 ms.
 * 5. Slices with too little speech are dropped, and each slice keeps `padMs` of real audio on
 *    both sides, never overlapping a neighbour and never past the cap. With `minSoloSpeechMs`
 *    (hviske's only, not desktop's), a slice with little speech first joins a neighbour.
 */
internal object AudioSlicer {

    /** Sample offsets at the audio's own rate. [endSample] is exclusive. */
    data class Slice(val startSample: Int, val endSample: Int)

    data class Options(
        /** No slice is longer than this, padding included. */
        val maxSliceSeconds: Double = 30.0,
        /** The shortest silence that counts as a pause. */
        val minPauseMs: Double = 98.0,
        /** Real audio kept on each side of a slice, where there is room for it. */
        val padMs: Double = 200.0,
        /** A slice with less speech than this is dropped (a click, a cough). */
        val minSpeechMs: Double = 250.0,
        /** A pause longer than this always ends a slice; up to this it can stay inside one. */
        val maxMergeGapMs: Double = 1500.0,
        /**
         * When set, a frame this many dB or more under the recording's speech level (the 90th
         * percentile of its frame levels) is silent too, however far it is above the noise floor.
         */
        val pauseBelowSpeechDb: Double? = null,
        /**
         * When set, a slice with less speech than this is never decoded alone: it joins the slice
         * before it (the first one joins the one after it) when the two fit under the cap.
         */
        val minSoloSpeechMs: Double? = null,
    ) {
        companion object {
            /** Desktop's `DEFAULT_VAD_SLICE_OPTIONS`: Parakeet V3 and Fluid Speech Pro. */
            val DEFAULTS = Options()

            /**
             * Desktop's defaults with `EKKO_VAD_SLICE_OPTIONS` on top: room noise 35 dB or more
             * under the speech is a pause, so a long noisy pause between sentences ends a slice.
             * ekko-v1-tiny drops the first words of a sentence that follows a long pause inside
             * one slice (desktop #108).
             */
            val EKKO = Options(pauseBelowSpeechDb = 35.0)

            /**
             * hviske's slices, which desktop does not have (desktop's crispasr cuts hviske's
             * recordings over 30 s with Silero VAD instead): ekko's pause rule, and any pause
             * over 700 ms ends a slice. hviske writes about one utterance per decode: given a
             * slice with a long pause in it, it often stops at the pause and drops the speech on
             * one side of it. On a 5 min Danish FLEURS clip, 1500 ms (ekko's) lost 4 sentences,
             * 1000 ms lost 2, 700 ms none; 500 ms lost none either but cut more sentences in two.
             * Alone, a breath or click after a pause comes back as an invented word ("Ja",
             * "DR2"), so a slice with under 1.5 s of speech joins a neighbour, where hviske
             * ignores it as it did before slicing (docs/android-model-measurements-2026-12.md).
             */
            val HVISKE = Options(maxMergeGapMs = 700.0, pauseBelowSpeechDb = 35.0, minSoloSpeechMs = 1500.0)
        }
    }

    /** Plans the slices of `samples[0, count)`. Returns an empty list when there is no speech. */
    fun plan(
        samples: FloatArray,
        sampleRate: Int,
        options: Options = Options.DEFAULTS,
        count: Int = samples.size,
    ): List<Slice> {
        require(sampleRate > 0 && options.maxSliceSeconds > 0) {
            "cannot plan slices at $sampleRate Hz with a ${options.maxSliceSeconds} s cap"
        }
        val loudness = frameLoudness(samples, count, sampleRate, options.pauseBelowSpeechDb)
            ?: return emptyList()

        val rate = sampleRate.toDouble()
        val toSamples = { ms: Double -> max(0, jsRound((ms / 1000) * rate)) }
        val minPauseSamples = toSamples(options.minPauseMs)
        val pad = toSamples(options.padMs)
        val cap = floor(options.maxSliceSeconds * rate).toInt()
        // Plan the speech short enough that both pads still fit under the cap.
        val speechCap = floor(max(cap.toDouble() / 2, (cap - 2 * pad).toDouble())).toInt()

        val speech = loudSpeech(loudness, minPauseSamples, count)
        val planned = mergeAndCut(speech, speechCap, toSamples(options.maxMergeGapMs)) { next, sliceStart ->
            cutPoint(loudness, speech, next, sliceStart, speechCap, minPauseSamples, sampleRate)
        }

        // A piece of a cut-up stretch of speech is never dropped, however short: it is that
        // speech's end.
        val minSpeech = toSamples(options.minSpeechMs)
        val filtered = planned.filterIndexed { i, slice ->
            val nextStartsAtCut = i + 1 < planned.size && planned[i + 1].startsAtCut
            slice.startsAtCut || nextStartsAtCut ||
                speechWithin(speech, Span(slice.start, slice.end)) >= minSpeech
        }
        val kept = options.minSoloSpeechMs?.let { joinShortSlices(filtered, speech, toSamples(it), speechCap) }
            ?: filtered

        // Each side of a gap takes up to `pad` of it, and the rest is in no slice. A gap too
        // short for both pads is split at its middle, so at a forced cut neighbours meet there.
        val midpoints = (1 until kept.size).map { floorHalf(kept[it - 1].end + kept[it].start) }
        return kept.mapIndexed { i, slice ->
            var startSample = max(slice.start - pad, if (i > 0) midpoints[i - 1] else 0)
            var endSample = min(slice.end + pad, if (i < midpoints.size) midpoints[i] else count)
            // The cap wins over the padding: the end pad gives way first.
            if (endSample - startSample > cap) {
                endSample = max(slice.end, startSample + cap)
                startSample = max(startSample, endSample - cap)
            }
            Slice(startSample, endSample)
        }
    }

    // -- Loudness --------------------------------------------------------------------------

    private const val FRAME_SECONDS = 0.01
    private const val QUIET_WINDOW_SECONDS = 0.1
    /** The noise floor is this percentile of the frame levels. */
    private const val NOISE_FLOOR_PERCENTILE = 0.1
    /** With `pauseBelowSpeechDb`, the speech level is this percentile of the frame levels. */
    private const val SPEECH_LEVEL_PERCENTILE = 0.9
    /** How far above the noise floor a frame may be and still be silent. */
    private const val SILENCE_MARGIN_DB = 6.0
    /** A frame within this of the loudest frame, and louder than [LOUD_FRAME_DB], is always speech. */
    private const val SPEECH_HEADROOM_DB = 10.0
    private const val LOUD_FRAME_DB = -30.0
    /** Frames at or below this are digital silence and are left out of the noise floor. */
    private const val DIGITAL_SILENCE_DB = -80.0
    /** A recording whose loudest frame is below this has nothing to decode. */
    private const val SILENT_CLIP_DB = -60.0

    private class Loudness(
        val frameLength: Int,
        /** Mean square of each frame. */
        val energy: DoubleArray,
        /** True where the frame is silent. */
        val silent: BooleanArray,
    )

    /** Frame levels and which frames are silent, or null when the whole recording is silent. */
    private fun frameLoudness(
        samples: FloatArray,
        count: Int,
        sampleRate: Int,
        pauseBelowSpeechDb: Double?,
    ): Loudness? {
        val frameLength = max(1, jsRound(sampleRate * FRAME_SECONDS))
        val frameCount = (count + frameLength - 1) / frameLength
        val energy = DoubleArray(frameCount)
        val levels = DoubleArray(frameCount)
        var loudest = Double.NEGATIVE_INFINITY
        for (f in 0 until frameCount) {
            val start = f * frameLength
            val end = min(count, start + frameLength)
            var sum = 0.0
            for (i in start until end) {
                val s = samples[i].toDouble()
                sum += s * s
            }
            energy[f] = sum / (end - start)
            // 1e-20 keeps a frame of zeros finite (-200 dB).
            levels[f] = 10 * log10(max(energy[f], 1e-20))
            loudest = max(loudest, levels[f])
        }
        if (!(loudest >= SILENT_CLIP_DB)) return null

        val audible = levels.filter { it > DIGITAL_SILENCE_DB }.sorted()
        val floorLevel = audible[floor((audible.size - 1) * NOISE_FLOOR_PERCENTILE).toInt()]
        val aboveFloor = if (pauseBelowSpeechDb != null) {
            val speechLevel = audible[floor((audible.size - 1) * SPEECH_LEVEL_PERCENTILE).toInt()]
            max(floorLevel + SILENCE_MARGIN_DB, speechLevel - pauseBelowSpeechDb)
        } else {
            floorLevel + SILENCE_MARGIN_DB
        }
        val threshold = min(aboveFloor, max(loudest - SPEECH_HEADROOM_DB, LOUD_FRAME_DB))
        return Loudness(frameLength, energy, BooleanArray(frameCount) { levels[it] < threshold })
    }

    // -- Speech and cuts -------------------------------------------------------------------

    private data class Span(var start: Int, var end: Int)

    /** Runs of loud frames as samples, with pauses shorter than `minPauseSamples` bridged. */
    private fun loudSpeech(loudness: Loudness, minPauseSamples: Int, sampleCount: Int): List<Span> {
        val frameLength = loudness.frameLength
        val silent = loudness.silent
        val spans = mutableListOf<Span>()
        var f = 0
        while (f < silent.size) {
            if (silent[f]) {
                f += 1
                continue
            }
            var end = f
            while (end < silent.size && !silent[end]) end += 1
            val span = Span(f * frameLength, min(sampleCount, end * frameLength))
            val last = spans.lastOrNull()
            if (last != null && span.start - last.end < minPauseSamples) {
                last.end = span.end
            } else {
                spans.add(span)
            }
            f = end
        }
        return spans
    }

    /** Where a slice can end. */
    private class Cut(
        /** The end of the slice before the cut. */
        val end: Int,
        /** The start of the slice after it. */
        val resume: Int,
        /** Samples of pause the cut sits in; 0 for a forced cut. */
        val length: Int,
        /** The cut is inside a run of speech (forced, or at a silence in it): the slices meet there. */
        val inSpeech: Boolean,
    )

    /** The later of two equally long pauses wins. */
    private fun longer(a: Cut?, b: Cut): Cut {
        if (a == null) return b
        return if (b.length > a.length || (b.length == a.length && b.end > a.end)) b else a
    }

    /**
     * The longest run of silent frames wholly inside `[from, to)`, at least `minPause` long.
     * `from` and `to` are fractional on purpose: desktop halves the cap in floating point.
     */
    private fun longestSilence(loudness: Loudness, from: Double, to: Double, minPauseSamples: Int): Cut? {
        val frameLength = loudness.frameLength
        val silent = loudness.silent
        val first = ceil(from / frameLength).toInt()
        val last = floor(to / frameLength).toInt()
        var longest: Cut? = null
        var f = first
        while (f < last) {
            if (!silent[f]) {
                f += 1
                continue
            }
            var end = f
            while (end < last && silent[end]) end += 1
            val length = (end - f) * frameLength
            if (length >= minPauseSamples) {
                val centre = floorHalf((f + end) * frameLength)
                longest = longer(longest, Cut(centre, centre, length, inSpeech = true))
            }
            f = end
        }
        return longest
    }

    /**
     * Where to cut speech that runs past the cap from `sliceStart`, given the speech from index
     * `next` on: between half the cap and the cap, at the longest pause, a gap between two
     * speech runs or a silence inside one (the later of two equal ones), else at the centre of
     * the quietest 100 ms. A gap counts where the slice before it would end.
     */
    private fun cutPoint(
        loudness: Loudness,
        speech: List<Span>,
        next: Int,
        sliceStart: Int,
        cap: Int,
        minPauseSamples: Int,
        sampleRate: Int,
    ): Cut {
        val from = sliceStart.toDouble() + cap.toDouble() / 2
        val to = (sliceStart + cap).toDouble()

        var longest: Cut? = null
        var i = next
        while (i < speech.size && speech[i].start.toDouble() < to) {
            longestSilence(
                loudness,
                max(from, speech[i].start.toDouble()),
                min(to, speech[i].end.toDouble()),
                minPauseSamples,
            )?.let { longest = longer(longest, it) }
            if (i + 1 < speech.size) {
                val following = speech[i + 1]
                val end = speech[i].end.toDouble()
                if (end >= from && end <= to && following.start - speech[i].end >= minPauseSamples) {
                    longest = longer(
                        longest,
                        Cut(speech[i].end, following.start, following.start - speech[i].end, inSpeech = false),
                    )
                }
            }
            i += 1
        }
        longest?.let { return it }

        val forced = quietestPoint(loudness, sliceStart, from, to, sampleRate)
        return Cut(forced, forced, 0, inSpeech = true)
    }

    /** The centre of the quietest 100 ms wholly inside `[from, to)`. */
    private fun quietestPoint(loudness: Loudness, sliceStart: Int, from: Double, to: Double, sampleRate: Int): Int {
        val frameLength = loudness.frameLength
        val energy = loudness.energy
        // Frames wholly inside the range.
        val first = ceil(from / frameLength).toInt()
        val last = floor(to / frameLength).toInt()
        val window = max(1, jsRound((QUIET_WINDOW_SECONDS * sampleRate) / frameLength))
        if (last - first < window) return max(sliceStart + 1, last * frameLength)
        var sum = 0.0
        for (i in first until first + window) sum += energy[i]
        var quietest = sum
        var quietestStart = first
        var i = first + 1
        while (i + window <= last) {
            sum += energy[i + window - 1] - energy[i - 1]
            if (sum < quietest) {
                quietest = sum
                quietestStart = i
            }
            i += 1
        }
        return floorHalf((quietestStart * 2 + window) * frameLength)
    }

    private class PlannedSlice(
        val start: Int,
        val end: Int,
        /** The slice starts where a cut inside speech ended the one before it. */
        val startsAtCut: Boolean,
    )

    /**
     * Speech merged into slices of at most `cap` samples. A pause longer than `maxGap` samples
     * always ends a slice; speech that runs past the cap is cut where [cutAt] says.
     */
    private fun mergeAndCut(
        speech: List<Span>,
        cap: Int,
        maxGap: Int,
        cutAt: (next: Int, sliceStart: Int) -> Cut,
    ): List<PlannedSlice> {
        val slices = mutableListOf<PlannedSlice>()
        var next = 0
        var start = speech.firstOrNull()?.start ?: 0
        var startsAtCut = false
        while (next < speech.size) {
            // The speech this slice could hold: up to the first pause longer than `maxGap`.
            var last = next
            while (last + 1 < speech.size && speech[last + 1].start - speech[last].end <= maxGap) {
                last += 1
            }
            if (speech[last].end - start <= cap) {
                slices.add(PlannedSlice(start, speech[last].end, startsAtCut))
                next = last + 1
                if (next < speech.size) {
                    start = speech[next].start
                    startsAtCut = false
                }
                continue
            }
            val cut = cutAt(next, start)
            slices.add(PlannedSlice(start, cut.end, startsAtCut))
            start = cut.resume
            startsAtCut = cut.inSpeech
            while (next < speech.size && speech[next].end <= start) next += 1
        }
        return slices
    }

    /**
     * Each slice with less than `minSolo` samples of speech joined to the slice before it, or the
     * first one to the slice after it, when the joined slice spans at most `cap` samples.
     */
    private fun joinShortSlices(
        slices: List<PlannedSlice>,
        speech: List<Span>,
        minSolo: Int,
        cap: Int,
    ): List<PlannedSlice> {
        val isShort = { slice: PlannedSlice -> speechWithin(speech, Span(slice.start, slice.end)) < minSolo }
        val joined = mutableListOf<PlannedSlice>()
        for (slice in slices) {
            val last = joined.lastOrNull()
            if (last != null && slice.end - last.start <= cap && (isShort(slice) || (joined.size == 1 && isShort(last)))) {
                joined[joined.size - 1] = PlannedSlice(last.start, slice.end, last.startsAtCut)
            } else {
                joined.add(slice)
            }
        }
        return joined
    }

    /** How many samples of `speech` (sorted, disjoint) fall inside `span`. */
    private fun speechWithin(speech: List<Span>, span: Span): Int {
        var total = 0
        for (region in speech) {
            if (region.start >= span.end) break
            total += max(0, min(region.end, span.end) - max(region.start, span.start))
        }
        return total
    }

    // -- JavaScript arithmetic -------------------------------------------------------------

    /** `Math.round`: the nearest integer, halves toward +infinity. */
    private fun jsRound(x: Double): Int {
        val r = floor(x)
        return (if (x - r >= 0.5) r + 1 else r).toInt()
    }

    /** `Math.floor(n / 2)` for an integer `n`. */
    private fun floorHalf(n: Int): Int = floor(n.toDouble() / 2).toInt()
}
