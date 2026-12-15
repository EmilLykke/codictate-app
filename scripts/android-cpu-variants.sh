# shellcheck shell=bash
#
# The two CPU variants every Android engine library is built in (docs/adr/0006),
# sourced by scripts/build-{crispasr,parakeet,llama}-android.sh. Both variants
# ship in the APK; the app loads one per process
# (modules/codictate-dictation/android/.../engine/EngineLibraries.kt).
#
#   tuned     -march=armv8.2-a+dotprod, libcodictate_<engine>.so. ggml's quantized
#             matrix kernels use sdot/udot. Phones with Cortex-A55/A75 and newer.
#   baseline  -march=armv8-a, libcodictate_<engine>_v80.so. No dotprod, no FP16
#             arithmetic, no i8mm: runs on every arm64 CPU, including
#             Cortex-A53-only phones, which would die with SIGILL in the tuned one.
#
# Only ggml-cpu is compiled with the -march (GGML_CPU_ARM_ARCH; GGML_NATIVE=OFF,
# no KleidiAI, no GGML_CPU_ALL_VARIANTS); everything else gets the NDK's
# armv8-a default in both. ggml picks its kernels by the compile-time
# __ARM_FEATURE_* macros, so the baseline compiles in only the plain NEON paths.

ANDROID_CPU_VARIANTS=(tuned baseline)

# -march for ggml-cpu (GGML_CPU_ARM_ARCH).
android_cpu_arch() {
  case "$1" in
    tuned) echo "armv8.2-a+dotprod" ;;
    baseline) echo "armv8-a" ;;
    *) echo "unknown CPU variant $1" >&2; return 1 ;;
  esac
}

# Library name (no lib prefix, no .so) of an engine's variant. The suffix must
# match EngineLibraries.kt, the module's CMakeLists.txt and vendor-manifest.ts.
android_variant_lib() {
  case "$2" in
    tuned) echo "$1" ;;
    baseline) echo "${1}_v80" ;;
    *) echo "unknown CPU variant $2" >&2; return 1 ;;
  esac
}

# Suffix for a variant's build and inject directories. The tuned variant keeps
# the directory names it was always built in, so a rebuild of it stays
# byte-identical to the published library.
android_variant_dir_suffix() {
  case "$1" in
    tuned) echo "" ;;
    baseline) echo "-v80" ;;
    *) echo "unknown CPU variant $1" >&2; return 1 ;;
  esac
}

# Fails when a baseline library holds an instruction an ARMv8.0 CPU lacks:
# dotprod (sdot, udot), i8mm, BF16, SVE, or FP16 arithmetic (any FP instruction
# on half-precision registers except fcvt/fcvtl/fcvtn, the ARMv8.0 conversions
# ggml uses to read f16 data). For the tuned library it only counts sdot/udot,
# as a check that the disassembly sees them at all.
#   check_cpu_instructions <so> <variant> <llvm-bin-dir> <log-prefix>
check_cpu_instructions() {
  local so="$1" variant="$2" llvm_bin="$3" prefix="$4"
  local disasm dot fp16 other
  disasm="$(mktemp)"
  # Every extension enabled, so the disassembler names the instructions
  # instead of printing <unknown>.
  "$llvm_bin/llvm-objdump" -d --no-show-raw-insn \
    --mattr=+v9.4a,+dotprod,+fullfp16,+fp16fml,+i8mm,+bf16,+sve,+sve2 "$so" > "$disasm"
  dot="$(grep -cE $'\t(sdot|udot)\t' "$disasm" || true)"
  if [[ "$variant" == "tuned" ]]; then
    rm -f "$disasm"
    [[ "$dot" -gt 0 ]] \
      || { echo "error: $(basename "$so") (tuned) has no sdot/udot; the instruction check cannot see them" >&2; return 1; }
    printf '[%s] %s: %s sdot/udot (tuned, armv8.2-a+dotprod)\n' "$prefix" "$(basename "$so")" "$dot"
    return 0
  fi
  fp16="$(grep -E $'\t(f[a-z0-9]+)\t' "$disasm" \
    | grep -vE $'\t(fcvt|fcvtl|fcvtl2|fcvtn|fcvtn2)\t' \
    | grep -E '(\bh[0-9]{1,2}\b|\.[48]h\b|\.h\[)' || true)"
  other="$(grep -E $'\t(smmla|ummla|usmmla|usdot|sudot|bfdot|bfmmla|bfmlalb|bfmlalt|bfcvt|bfcvtn|bfcvtn2|ptrue|whilelo|ld1w|st1w)\t' "$disasm" || true)"
  rm -f "$disasm"
  if [[ "$dot" -gt 0 || -n "$fp16" || -n "$other" ]]; then
    echo "error: $(basename "$so") (baseline, armv8-a) holds instructions an ARMv8.0 CPU lacks:" >&2
    echo "  sdot/udot: $dot" >&2
    [[ -z "$fp16" ]] || { echo "  FP16 arithmetic:" >&2; head -10 <<< "$fp16" >&2; }
    [[ -z "$other" ]] || { echo "  i8mm/BF16/SVE:" >&2; head -10 <<< "$other" >&2; }
    return 1
  fi
  printf '[%s] %s: no sdot/udot, FP16 arithmetic, i8mm, BF16 or SVE (baseline, armv8-a)\n' \
    "$prefix" "$(basename "$so")"
}
