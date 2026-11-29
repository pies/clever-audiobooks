# Spoken-language detection with whisper.cpp (third_party/whisper.cpp, a git submodule).
cmake_minimum_required(VERSION 3.22)
project(langid C CXX)

set(WHISPER_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/whisper.cpp)

# Only the library, static, CPU, no OpenMP (threads come from ggml's own pool).
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
# Pixel 7 class CPUs (and most phones since 2018): dot product and half floats.
set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
# Optimised even in debug builds: unoptimised ggml is many times slower.
add_compile_options(-O3)

add_subdirectory(${WHISPER_DIR} whisper EXCLUDE_FROM_ALL)

add_library(langid SHARED langid.cpp)
target_link_libraries(langid PRIVATE whisper log)
