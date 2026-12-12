cmake_minimum_required(VERSION 3.22)
project(muse_local LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
add_compile_options($<$<CONFIG:Debug>:-O2> $<$<CONFIG:Debug>:-g0>)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
foreach(option LLAMA_BUILD_TESTS LLAMA_BUILD_EXAMPLES LLAMA_BUILD_TOOLS LLAMA_BUILD_SERVER
               LLAMA_BUILD_APP LLAMA_BUILD_UI LLAMA_OPENSSL GGML_NATIVE GGML_OPENMP
               GGML_BACKEND_DL GGML_VULKAN GGML_AVX GGML_AVX2 GGML_FMA GGML_F16C GGML_BMI2)
    set(${option} OFF CACHE BOOL "" FORCE)
endforeach()
include(FetchContent)
FetchContent_Declare(llama
    URL https://codeload.github.com/ggml-org/llama.cpp/tar.gz/62e9a6c5690a52758c4c0e0ae2512b3f5ddb6d1c
    TLS_VERIFY ON
    URL_HASH SHA256=7401564c7315114c54ab7ad26ae7663ceb06fcccbda218bf0b4848da0f9e9fec)
FetchContent_MakeAvailable(llama)
add_library(muse_local SHARED local.cpp)
target_link_libraries(muse_local PRIVATE llama llama-common mtmd android log)
