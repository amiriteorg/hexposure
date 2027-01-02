# libgravenwords.so: llama.cpp for the small prompt helper, on the processor cores. It is its own library, because the engine
# beside it has its own copy of ggml. tools/build-words.sh builds it, for phones and for a test on a computer.
cmake_minimum_required(VERSION 3.22)
project(gravenwords C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(BUILD_SHARED_LIBS OFF)
foreach (part LLAMA_BUILD_COMMON LLAMA_BUILD_TESTS LLAMA_BUILD_TOOLS LLAMA_BUILD_EXAMPLES LLAMA_BUILD_SERVER LLAMA_BUILD_APP LLAMA_CURL LLAMA_OPENSSL
    GGML_NATIVE GGML_LLAMAFILE GGML_OPENMP GGML_METAL GGML_BLAS GGML_ACCELERATE)
  set(${part} OFF CACHE BOOL "" FORCE)
endforeach ()
add_subdirectory(../llama llama)

if (ANDROID)
  add_library(gravenwords SHARED words.cpp door.cpp)
  target_link_libraries(gravenwords PRIVATE llama log)
  target_compile_options(gravenwords PRIVATE -Wall -Wextra)
  target_link_options(gravenwords PRIVATE
    -Wl,-z,max-page-size=16384 -Wl,--gc-sections
    -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/../src/exports.map)
else ()
  add_executable(words-test words.cpp ../tests/words.cpp)
  target_link_libraries(words-test PRIVATE llama)
  target_compile_options(words-test PRIVATE -Wall -Wextra)
endif ()
