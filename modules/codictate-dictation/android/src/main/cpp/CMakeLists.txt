cmake_minimum_required(VERSION 3.22.1)
project(codictate_dictation_jni CXX)

# The JNI wrappers around the engines. Gradle compiles only these; the engines
# themselves are our prebuilt libraries (docs/adr/0006), fetched into
# vendors/android/ by `bun run fetch-crispasr-android`,
# `bun run fetch-parakeet-android` and `bun run fetch-llama-android` and passed
# in by build.gradle as CODICTATE_VENDOR_ANDROID_DIR. One wrapper per engine
# library, each linked against only its own engine, so none sees another's
# symbols.
#
# Every engine comes in two CPU variants (scripts/android-cpu-variants.sh):
# tuned, libcodictate_<engine>.so (armv8.2-a+dotprod), and baseline,
# libcodictate_<engine>_v80.so (armv8-a). Each variant gets its own wrapper
# from the same sources (libcodictate_<engine>[_v80]_jni.so), whose DT_NEEDED
# names that variant, and the app loads one pair per engine by the CPU's
# features (engine/EngineLibraries.kt). The wrappers themselves are plain
# armv8-a.

if(NOT CODICTATE_VENDOR_ANDROID_DIR)
  message(FATAL_ERROR "CODICTATE_VENDOR_ANDROID_DIR is not set (build.gradle passes it)")
endif()

set(CODICTATE_CPU_VARIANT_SUFFIXES "" "_v80")

# Checks that both variants of an engine and its headers were fetched, and
# imports each variant with its SONAME, so a wrapper records a bare DT_NEEDED
# and AGP packages the library beside it.
function(codictate_import_engine name include_subdir header fetch_script)
  set(include_dir "${CODICTATE_VENDOR_ANDROID_DIR}/include/${include_subdir}")
  foreach(suffix IN LISTS CODICTATE_CPU_VARIANT_SUFFIXES)
    set(so "${CODICTATE_VENDOR_ANDROID_DIR}/${ANDROID_ABI}/lib${name}${suffix}.so")
    if(NOT EXISTS "${so}" OR NOT EXISTS "${include_dir}/${header}")
      message(FATAL_ERROR
        "lib${name}${suffix}.so for ${ANDROID_ABI} or ${header} is missing from ${CODICTATE_VENDOR_ANDROID_DIR}.\n"
        "Run `bun run ${fetch_script}` (`bun run prebuild:android` chains it).")
    endif()
    add_library(${name}${suffix} SHARED IMPORTED)
    set_target_properties(${name}${suffix} PROPERTIES
      IMPORTED_LOCATION "${so}"
      INTERFACE_INCLUDE_DIRECTORIES "${include_dir}")
  endforeach()
endfunction()

codictate_import_engine(codictate_crispasr crispasr crispasr.h fetch-crispasr-android)
codictate_import_engine(codictate_parakeet parakeet parakeet_capi.h fetch-parakeet-android)
codictate_import_engine(codictate_llama llama llama.h fetch-llama-android)

# One wrapper per variant of an engine, from the same sources. Only JNI_OnLoad
# and the Java_app_codictate_* functions (JNIEXPORT) are exported, and pages
# are 16 KB, like the engines'.
function(codictate_add_jni engine)
  foreach(suffix IN LISTS CODICTATE_CPU_VARIANT_SUFFIXES)
    set(target ${engine}${suffix}_jni)
    add_library(${target} SHARED ${ARGN})
    target_compile_features(${target} PRIVATE cxx_std_17)
    target_compile_options(${target} PRIVATE
      -fvisibility=hidden -fvisibility-inlines-hidden -Wall -Wextra)
    target_link_libraries(${target} PRIVATE ${engine}${suffix} log)
    target_link_options(${target} PRIVATE
      -Wl,-z,max-page-size=16384
      -Wl,-z,common-page-size=16384
      -Wl,--exclude-libs,ALL
      -Wl,--gc-sections
      -Wl,--no-undefined)
  endforeach()
endfunction()

# Whisper base, hviske and Cohere Transcribe 2 Nano.
codictate_add_jni(codictate_crispasr
  whisper_jni.cpp
  cohere_jni.cpp
  cohere_v2_jni.cpp
  wav_reader.cpp)

# Parakeet V3, Fluid Speech Pro and ekko. Shares only the WAV reader (compiled
# in again, hidden) with the crispasr wrapper.
codictate_add_jni(codictate_parakeet
  parakeet_jni.cpp
  wav_reader.cpp)

# S1-mini, the Formatting Model, on llama.cpp. s1mini.cpp has no JNI in it, so
# the standalone benchmark compiles the same file.
codictate_add_jni(codictate_llama
  s1mini_jni.cpp
  s1mini.cpp)
