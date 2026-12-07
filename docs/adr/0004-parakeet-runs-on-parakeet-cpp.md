# Parakeet runs on parakeet.cpp, with our mmap patch; FluidAudio is gone

Parakeet used to run on Core ML through FluidAudio (ADR-0001 kept it there because the
Neural Engine was measured and a ggml Metal path was not). On a real iPhone the Neural
Engine path had two costs we could not engineer around. iOS recompiles the Core ML models
for the Neural Engine per process and evicts that cache, so a cold Parakeet load took about
**16.5 s** where parakeet.cpp on Metal takes **1.27 s** for the same q4_k weights. And the
keyboard could not hold the compiled models in its memory limit, so Parakeet needed its own
In-keyboard load path, a Neural Engine and memory gate, a "preparing" state after every
update and a first-use notice.

We now run Parakeet on **parakeet.cpp**, the Harness that already runs ekko (ADR-0003), with
two Speech Models on it: **Parakeet V3** (NVIDIA's original Parakeet TDT 0.6B v3) and **Fluid
Speech Pro** (FluidVoice's fine-tune), both q4_k GGUFs from our Mirrors, pinned by size and
sha256. Both run in the Host and, for In-keyboard turns, in the Dictation AU, like every
other Speech Model. parakeet.cpp is built with one patch of ours,
`third-party/parakeet.cpp/0001-mmap-weights-zero-copy-metal.patch`: the GGUF is mapped
instead of read into the heap, and on Metal the mapping is the weight buffer, with no copy.
With it the Dictation AU's footprint for a Parakeet turn fell from about **1.3 GB to 67 MB**.

## Considered Options

- **Keep FluidAudio.** Rejected: the 16.5 s cold load recurs whenever iOS evicts the Neural
  Engine cache (per process name and path, so the Host, keyboard and AU each pay it), and the
  keyboard-only load path, its gates and its preparing UI were the most fragile code in the
  app. The Neural Engine's better battery use did not outweigh a dictation that starts
  16 seconds late.
- **parakeet.cpp unpatched.** Tried first (the `parakeet_cpp` test build). Upstream reads
  the whole GGUF into the heap and, on Metal, copies it again into GPU buffers. The Dictation AU then held about 1.3 GB and iOS killed it under
  memory pressure during In-keyboard turns.
- **parakeet.cpp on the CPU only.** Rejected: it avoids the Metal copy but gives up the GPU
  that makes parakeet.cpp fast here, and without the patch it still reads the weights into
  the heap.

## Consequences

- **A patch we maintain.** Bumping parakeet.cpp means re-applying the patch (the build script
  applies it and stops if it no longer applies), rebuilding with
  `scripts/build-parakeet-xcframework.sh`, publishing a new release asset and re-pinning its
  sha256. `PARAKEET_NO_MMAP` in the environment turns the patch off for diagnosis. We do not
  send it upstream, by choice: it is shaped for our iOS memory limits, and carrying it is
  cheaper than steering it through review.
- **FluidAudio is gone**, with its Swift package, Core ML models, Neural Engine and memory
  gates, the after-update preparation and the first-use copy. Parakeet downloads now show a
  real percentage. On update the old Core ML folders and flags are deleted, but only after
  a Parakeet V3 or Fluid Speech Pro GGUF is installed and verified, so nobody loses a working Parakeet to a
  failed download. A stored `parakeet` selection stays Parakeet V3 and needs the new
  download, like any selected but missing Speech Model; nothing falls back to Whisper.
- **Every In-keyboard turn goes through the Dictation AU.** The keyboard no longer runs any
  Speech Model itself, so its own memory limit stops mattering for transcription.
- **One Harness for three Speech Models.** parakeet.cpp now runs ekko, Parakeet V3 and Fluid
  Speech Pro; crispasr runs Whisper and hviske. ADR-0001's reason to keep FluidAudio no longer
  holds.
- **Metal in the background stays unverified**, as for every ggml Speech Model (ADR-0003):
  iOS does not run GPU work submitted from the background. The Dictation AU falls back to
  the CPU for the rest of its life when Metal fails.
