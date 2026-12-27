cmake_minimum_required(VERSION 3.22.1)
project(camera_match_yuv LANGUAGES CXX)

add_library(camera_match_yuv SHARED yuv_jni.cpp)
target_compile_features(camera_match_yuv PRIVATE cxx_std_17)
target_compile_options(camera_match_yuv PRIVATE -O3 -Wall -Wextra)

# Gradle unpacks the official NCNN package before CMake runs.
set(ncnn_DIR "${NCNN_ROOT}/${ANDROID_ABI}/lib/cmake/ncnn")
if(NOT EXISTS "${ncnn_DIR}/ncnnConfig.cmake")
    message(FATAL_ERROR "NCNN is missing. Run gradlew :vision:unpackNcnn once.")
endif()
find_package(ncnn REQUIRED)
add_library(camera_match_ncnn SHARED ncnn_jni.cpp)
target_compile_features(camera_match_ncnn PRIVATE cxx_std_17)
target_compile_options(camera_match_ncnn PRIVATE -O3 -Wall -Wextra)
target_link_libraries(camera_match_ncnn PRIVATE ncnn)
target_link_options(camera_match_ncnn PRIVATE -static-openmp -Wl,--gc-sections -Wl,--exclude-libs,ALL)
