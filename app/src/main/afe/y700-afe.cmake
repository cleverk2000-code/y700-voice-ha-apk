enable_language(C)
set(afe "${CMAKE_CURRENT_LIST_DIR}")
set(speex "${afe}/vendor/speexdsp-1.2.1")
add_library(y700voiceafe SHARED
  "${afe}/y700_afe.c" "${afe}/y700_afe_jni.c"
  "${speex}/libspeexdsp/preprocess.c"
  "${speex}/libspeexdsp/filterbank.c"
  "${speex}/libspeexdsp/fftwrap.c"
  "${speex}/libspeexdsp/smallft.c"
  "${speex}/libspeexdsp/mdf.c")
target_include_directories(y700voiceafe PRIVATE "${afe}" "${speex}/include" "${speex}/libspeexdsp")
target_compile_definitions(y700voiceafe PRIVATE FLOATING_POINT USE_SMALLFT VAR_ARRAYS EXPORT=)
target_compile_options(y700voiceafe PRIVATE -O2 -fvisibility=hidden)
target_link_libraries(y700voiceafe PRIVATE m)

# Diagnostic input only, separately loaded on API 34+; never changes production capture.
add_library(y700aaudioprobe SHARED "${afe}/y700_aaudio_probe.c")
target_compile_features(y700aaudioprobe PRIVATE c_std_11)
target_compile_options(y700aaudioprobe PRIVATE -O2 -fvisibility=hidden -Wall -Wextra)
target_link_libraries(y700aaudioprobe PRIVATE aaudio dl)
