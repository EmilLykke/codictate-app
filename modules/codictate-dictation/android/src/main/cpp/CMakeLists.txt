cmake_minimum_required(VERSION 3.22.1)
project(codictate_crispasr_jni CXX)

# The JNI wrapper around crispasr. Gradle compiles only this; crispasr itself
# is our prebuilt libcodictate_crispasr.so (docs/adr/0006), fetched into
# vendors/android/ by `bun run fetch-crispasr-android` and passed in by
# build.gradle as CODICTATE_VENDOR_ANDROID_DIR.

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

# IMPORTED with a SONAME of libcodictate_crispasr.so, so the wrapper records a
# bare DT_NEEDED and AGP packages the library beside it.
add_library(codictate_crispasr SHARED IMPORTED)
set_target_properties(codictate_crispasr PROPERTIES
  IMPORTED_LOCATION "${CRISPASR_SO}"
  INTERFACE_INCLUDE_DIRECTORIES "${CRISPASR_INCLUDE}")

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
