cmake_minimum_required(VERSION 3.22.1)
project("kashif_ai_native")

# Native JNI bridge for Kashif Shield v2.2+ On-Device AI:
#   - Drop whisper.cpp into third_party/whisper.cpp and enable -DKASHIF_ENABLE_WHISPER=ON
#   - Drop llama.cpp   into third_party/llama.cpp   and enable -DKASHIF_ENABLE_LLAMA=ON
# Builds cleanly out-of-the-box with Android NDK (arm64-v8a & armeabi-v7a).

option(KASHIF_ENABLE_WHISPER "Link whisper.cpp native Arabic STT" OFF)
option(KASHIF_ENABLE_LLAMA   "Link llama.cpp native GGUF LLM"     OFF)

add_library(kashif_ai_native SHARED kashif_ai_jni.cpp)

find_library(log-lib log)
target_link_libraries(kashif_ai_native ${log-lib})

if(KASHIF_ENABLE_WHISPER AND EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/whisper.cpp/CMakeLists.txt")
    add_subdirectory(third_party/whisper.cpp)
    target_compile_definitions(kashif_ai_native PRIVATE KASHIF_HAS_WHISPER=1)
    target_link_libraries(kashif_ai_native whisper)
endif()

if(KASHIF_ENABLE_LLAMA AND EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/llama.cpp/CMakeLists.txt")
    add_subdirectory(third_party/llama.cpp)
    target_compile_definitions(kashif_ai_native PRIVATE KASHIF_HAS_LLAMA=1)
    target_link_libraries(kashif_ai_native llama)
endif()
