cmake_minimum_required(VERSION 3.22.1)
project(codictate_dictation_jni CXX)

# The JNI wrappers around the engines. Gradle compiles only these; the engines
# themselves are our prebuilt libraries (docs/adr/0006), fetched into
# vendors/android/ by `bun run fetch-crispasr-android`,
# `bun run fetch-parakeet-android` and `bun run fetch-llama-android` and passed
# in by build.gradle as CODICTATE_VENDOR_ANDROID_DIR. One wrapper per engine
# library, each linked against only its own engine, so none sees another's
# symbols.

if(NOT CODICTATE_VENDOR_ANDROID_DIR)
  message(FATAL_ERROR "CODICTATE_VENDOR_ANDROID_DIR is not set (build.gradle passes it)")
endif()
set(CRISPASR_SO "${CODICTATE_VENDOR_ANDROID_DIR}/${ANDROID_ABI}/libcodictate_crispasr.so")
set(CRISPASR_INCLUDE "${CODICTATE_VENDOR_ANDROID_DIR}/include/crispasr")
if(NOT EXISTS "${CRISPASR_SO}" OR NOT EXISTS "${CRISPASR_INCLUDE}/crispasr.h")
  message(FATAL_ERROR
    "crispasr for ${ANDROID_ABI} is missing from ${CODICTATE_VENDOR_ANDROID_DIR}.\n"
    "Run `bun run fetch-crispasr-android` (`bun run prebuild:android` chains it).")
endif()
set(PARAKEET_SO "${CODICTATE_VENDOR_ANDROID_DIR}/${ANDROID_ABI}/libcodictate_parakeet.so")
set(PARAKEET_INCLUDE "${CODICTATE_VENDOR_ANDROID_DIR}/include/parakeet")
if(NOT EXISTS "${PARAKEET_SO}" OR NOT EXISTS "${PARAKEET_INCLUDE}/parakeet_capi.h")
  message(FATAL_ERROR
    "parakeet.cpp for ${ANDROID_ABI} is missing from ${CODICTATE_VENDOR_ANDROID_DIR}.\n"
    "Run `bun run fetch-parakeet-android` (`bun run prebuild:android` chains it).")
endif()

set(LLAMA_SO "${CODICTATE_VENDOR_ANDROID_DIR}/${ANDROID_ABI}/libcodictate_llama.so")
set(LLAMA_INCLUDE "${CODICTATE_VENDOR_ANDROID_DIR}/include/llama")
if(NOT EXISTS "${LLAMA_SO}" OR NOT EXISTS "${LLAMA_INCLUDE}/llama.h")
  message(FATAL_ERROR
    "llama.cpp for ${ANDROID_ABI} is missing from ${CODICTATE_VENDOR_ANDROID_DIR}.\n"
    "Run `bun run fetch-llama-android` (`bun run prebuild:android` chains it).")
endif()

# IMPORTED with their SONAMEs (libcodictate_crispasr.so, libcodictate_parakeet.so,
# libcodictate_llama.so),
# so each wrapper records a bare DT_NEEDED and AGP packages the library beside it.
add_library(codictate_crispasr SHARED IMPORTED)
set_target_properties(codictate_crispasr PROPERTIES
  IMPORTED_LOCATION "${CRISPASR_SO}"
  INTERFACE_INCLUDE_DIRECTORIES "${CRISPASR_INCLUDE}")
add_library(codictate_parakeet SHARED IMPORTED)
set_target_properties(codictate_parakeet PROPERTIES
  IMPORTED_LOCATION "${PARAKEET_SO}"
  INTERFACE_INCLUDE_DIRECTORIES "${PARAKEET_INCLUDE}")

add_library(codictate_llama SHARED IMPORTED)
set_target_properties(codictate_llama PROPERTIES
  IMPORTED_LOCATION "${LLAMA_SO}"
  INTERFACE_INCLUDE_DIRECTORIES "${LLAMA_INCLUDE}")

add_library(codictate_crispasr_jni SHARED
  whisper_jni.cpp
  cohere_jni.cpp
  cohere_v2_jni.cpp
  wav_reader.cpp)
target_compile_features(codictate_crispasr_jni PRIVATE cxx_std_17)
target_compile_options(codictate_crispasr_jni PRIVATE
  -fvisibility=hidden -fvisibility-inlines-hidden -Wall -Wextra)
target_link_libraries(codictate_crispasr_jni PRIVATE codictate_crispasr log)
# 16 KB pages, like libcodictate_crispasr.so. Only JNI_OnLoad and the
# Java_app_codictate_* functions (JNIEXPORT) are exported.
target_link_options(codictate_crispasr_jni PRIVATE
  -Wl,-z,max-page-size=16384
  -Wl,-z,common-page-size=16384
  -Wl,--exclude-libs,ALL
  -Wl,--gc-sections
  -Wl,--no-undefined)

# Parakeet V3, Fluid Speech Pro and ekko. Shares only the WAV reader (compiled
# in again, hidden) with the crispasr wrapper.
add_library(codictate_parakeet_jni SHARED
  parakeet_jni.cpp
  wav_reader.cpp)
target_compile_features(codictate_parakeet_jni PRIVATE cxx_std_17)
target_compile_options(codictate_parakeet_jni PRIVATE
  -fvisibility=hidden -fvisibility-inlines-hidden -Wall -Wextra)
target_link_libraries(codictate_parakeet_jni PRIVATE codictate_parakeet log)
target_link_options(codictate_parakeet_jni PRIVATE
  -Wl,-z,max-page-size=16384
  -Wl,-z,common-page-size=16384
  -Wl,--exclude-libs,ALL
  -Wl,--gc-sections
  -Wl,--no-undefined)

# S1-mini, the Formatting Model, on llama.cpp. s1mini.cpp has no JNI in it, so
# the standalone benchmark compiles the same file.
add_library(codictate_llama_jni SHARED
  s1mini_jni.cpp
  s1mini.cpp)
target_compile_features(codictate_llama_jni PRIVATE cxx_std_17)
target_compile_options(codictate_llama_jni PRIVATE
  -fvisibility=hidden -fvisibility-inlines-hidden -Wall -Wextra)
target_link_libraries(codictate_llama_jni PRIVATE codictate_llama log)
target_link_options(codictate_llama_jni PRIVATE
  -Wl,-z,max-page-size=16384
  -Wl,-z,common-page-size=16384
  -Wl,--exclude-libs,ALL
  -Wl,--gc-sections
  -Wl,--no-undefined)
