# libhexposure.so: the engine (stable-diffusion.cpp + ggml with the Hexagon backend) behind a
# small JNI bridge. tools/build-native.sh runs this inside the build-env container.
cmake_minimum_required(VERSION 3.22)
project(hexposure C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(SD_BUILD_EXAMPLES ${HEXPOSURE_CLI} CACHE BOOL "" FORCE)
set(SD_WEBM OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
add_subdirectory(sdcpp)

if (ANDROID)
  add_library(hexposure SHARED src/bridge.cpp)
  target_link_libraries(hexposure PRIVATE stable-diffusion log android)
  target_compile_options(hexposure PRIVATE -Wall -Wextra)
  # 16 KB pages are required on new Android versions. Only the JNI entry points are exported.
  target_link_options(hexposure PRIVATE
    -Wl,-z,max-page-size=16384 -Wl,--gc-sections
    -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/src/exports.map)
endif()
