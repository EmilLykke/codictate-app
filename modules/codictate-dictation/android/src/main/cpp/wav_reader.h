#pragma once

#include <string>
#include <vector>

namespace codictate {

// Reads a WAV file into float32 PCM at exactly 16 000 Hz, mono: what every
// crispasr backend's `const float *samples` wants (none resamples for you).
// The Android counterpart of targets/codictateapp/WavPCMReader.mm, shared by
// every bridge so they cannot drift.
//
// Like the iOS reader (AVAudioFile + AVAudioConverter) it takes more than the
// recorder's own 16 kHz mono PCM16: 8/16/24/32-bit integer and 32/64-bit float
// samples, WAVE_FORMAT_EXTENSIBLE, any sample rate (resampled) and any channel
// count. With several channels it keeps the first, as AVAudioConverter does
// with its default (no downmix) channel mapping. A data chunk whose size the
// writer never filled in (0 or 0xFFFFFFFF, a recording cut short) is read to
// the end of the file.
//
// Returns false and sets `error` when the file cannot be read or holds no
// samples; the bridges treat both as a failed Dictation, as iOS does.
bool ReadWavAsPCMF32(const std::string& path, std::vector<float>& out, std::string& error);

} // namespace codictate
