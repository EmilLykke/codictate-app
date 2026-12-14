#include "wav_reader.h"

#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>

namespace codictate {
namespace {

constexpr int kTargetRate = 16000;

constexpr uint16_t kFormatPCM = 0x0001;
constexpr uint16_t kFormatFloat = 0x0003;
constexpr uint16_t kFormatExtensible = 0xFFFE;

uint16_t U16(const uint8_t* p) { return uint16_t(p[0] | (p[1] << 8)); }
uint32_t U32(const uint8_t* p) {
    return uint32_t(p[0]) | (uint32_t(p[1]) << 8) | (uint32_t(p[2]) << 16) | (uint32_t(p[3]) << 24);
}

bool ReadFile(const std::string& path, std::vector<uint8_t>& bytes, std::string& error) {
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) {
        error = "Could not open the audio file.";
        return false;
    }
    uint8_t chunk[64 * 1024];
    size_t n;
    while ((n = std::fread(chunk, 1, sizeof chunk, f)) > 0) bytes.insert(bytes.end(), chunk, chunk + n);
    const bool failed = std::ferror(f) != 0;
    std::fclose(f);
    if (failed) {
        error = "Could not read the audio file.";
        return false;
    }
    return true;
}

// One sample of the first channel at frame `i`, as float in [-1, 1].
float SampleAt(const uint8_t* frame, bool is_float, int bits) {
    if (is_float) {
        if (bits == 32) {
            float v;
            std::memcpy(&v, frame, 4);
            return v;
        }
        double v;
        std::memcpy(&v, frame, 8);
        return float(v);
    }
    switch (bits) {
    case 8:
        return (float(frame[0]) - 128.0f) / 128.0f; // 8-bit WAV is unsigned
    case 16:
        return float(int16_t(U16(frame))) / 32768.0f;
    case 24: {
        int32_t v = int32_t(frame[0] | (frame[1] << 8) | (frame[2] << 16));
        if (v & 0x800000) v |= ~0xFFFFFF;
        return float(v) / 8388608.0f;
    }
    default: // 32
        return float(double(int32_t(U32(frame))) / 2147483648.0);
    }
}

// Band-limited resampling with a Hann-windowed sinc, low-passed at the lower of
// the two Nyquist rates so 44.1/48 kHz input does not alias into speech. Only
// non-16 kHz files take this path; the Host records at 16 kHz.
std::vector<float> Resample(const std::vector<float>& in, int from_rate) {
    const double ratio = double(kTargetRate) / double(from_rate);
    const size_t out_len = size_t(std::floor(double(in.size()) * ratio));
    std::vector<float> out(out_len);
    const double cutoff = ratio < 1.0 ? ratio : 1.0;
    constexpr int kZeroCrossings = 16;
    const int half_width = int(std::ceil(kZeroCrossings / cutoff));
    const long n_in = long(in.size());

    for (size_t n = 0; n < out_len; ++n) {
        const double t = double(n) / ratio;
        const long center = long(std::floor(t));
        double acc = 0.0;
        for (long k = center - half_width + 1; k <= center + half_width; ++k) {
            if (k < 0 || k >= n_in) continue;
            const double x = t - double(k);
            const double w = x / double(half_width);
            if (w <= -1.0 || w >= 1.0) continue;
            const double window = 0.5 * (1.0 + std::cos(M_PI * w));
            const double arg = M_PI * cutoff * x;
            const double sinc = arg == 0.0 ? 1.0 : std::sin(arg) / arg;
            acc += double(in[size_t(k)]) * cutoff * sinc * window;
        }
        out[n] = float(acc);
    }
    return out;
}

} // namespace

bool ReadWavAsPCMF32(const std::string& path, std::vector<float>& out, std::string& error) {
    out.clear();
    std::vector<uint8_t> bytes;
    if (!ReadFile(path, bytes, error)) return false;

    const size_t size = bytes.size();
    const uint8_t* data = bytes.data();
    if (size < 12 || std::memcmp(data, "RIFF", 4) != 0 || std::memcmp(data + 8, "WAVE", 4) != 0) {
        error = "The audio file is not a WAV file.";
        return false;
    }

    bool have_fmt = false;
    uint16_t format = 0, channels = 0, bits = 0, block_align = 0;
    uint32_t rate = 0;
    const uint8_t* samples = nullptr;
    size_t samples_size = 0;

    size_t pos = 12;
    while (pos + 8 <= size) {
        const uint8_t* id = data + pos;
        const uint32_t chunk_size = U32(data + pos + 4);
        const size_t body = pos + 8;
        const size_t available = size - body;

        if (std::memcmp(id, "fmt ", 4) == 0) {
            if (chunk_size < 16 || available < 16) break;
            format = U16(data + body);
            channels = U16(data + body + 2);
            rate = U32(data + body + 4);
            block_align = U16(data + body + 12);
            bits = U16(data + body + 14);
            if (format == kFormatExtensible && chunk_size >= 40 && available >= 40) {
                // The SubFormat GUID's first two bytes are the real format tag.
                format = U16(data + body + 24);
            }
            have_fmt = true;
        } else if (std::memcmp(id, "data", 4) == 0) {
            samples = data + body;
            // A writer that stopped before finalising the header leaves 0 or
            // 0xFFFFFFFF here; the samples run to the end of the file.
            samples_size = (chunk_size == 0 || chunk_size > available) ? available : chunk_size;
            break;
        }
        if (chunk_size > available) break;
        pos = body + chunk_size + (chunk_size & 1); // chunks are padded to even sizes
    }

    if (!have_fmt || !samples) {
        error = "The WAV file has no audio data.";
        return false;
    }
    const bool is_float = format == kFormatFloat;
    const bool supported = (format == kFormatPCM && (bits == 8 || bits == 16 || bits == 24 || bits == 32)) ||
                           (is_float && (bits == 32 || bits == 64));
    if (!supported || channels == 0 || rate == 0) {
        error = "The WAV file's sample format is not supported.";
        return false;
    }
    const size_t frame_bytes = block_align ? block_align : size_t(channels) * (bits / 8);
    if (frame_bytes < size_t(channels) * (bits / 8)) {
        error = "The WAV file's sample format is not supported.";
        return false;
    }

    const size_t frames = samples_size / frame_bytes;
    std::vector<float> mono(frames);
    for (size_t i = 0; i < frames; ++i) mono[i] = SampleAt(samples + i * frame_bytes, is_float, bits);

    out = rate == kTargetRate ? std::move(mono) : Resample(mono, int(rate));
    if (out.empty()) {
        error = "Failed to read audio file.";
        return false;
    }
    return true;
}

} // namespace codictate
