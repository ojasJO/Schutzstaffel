cmake_minimum_required(VERSION 3.22.1)
project(camera_match_yuv LANGUAGES CXX)

add_library(camera_match_yuv SHARED yuv_jni.cpp)
target_compile_features(camera_match_yuv PRIVATE cxx_std_17)
target_compile_options(camera_match_yuv PRIVATE -O3 -Wall -Wextra)

# Optional NCNN FP16 CPU library (built for arm64-v8a when NCNN_ANDROID_DIR is supplied).
if(DEFINED NCNN_ANDROID_DIR AND EXISTS "${NCNN_ANDROID_DIR}/${ANDROID_ABI}/lib/libncnn.a")
    set(NCNN_ROOT "${NCNN_ANDROID_DIR}/${ANDROID_ABI}")
    add_library(camera_match_ncnn SHARED ncnn_jni.cpp)
    target_compile_features(camera_match_ncnn PRIVATE cxx_std_17)
    target_compile_options(camera_match_ncnn PRIVATE -O3 -Wall -Wextra -fopenmp)
    target_include_directories(camera_match_ncnn PRIVATE "${NCNN_ROOT}/include/ncnn")
    target_link_libraries(
        camera_match_ncnn
        PRIVATE
        "${NCNN_ROOT}/lib/libncnn.a"
        "${NCNN_ROOT}/lib/libglslang.a"
        "${NCNN_ROOT}/lib/libSPIRV.a"
        "${NCNN_ROOT}/lib/libGenericCodeGen.a"
        "${NCNN_ROOT}/lib/libMachineIndependent.a"
        "${NCNN_ROOT}/lib/libOSDependent.a"
        vulkan
        android
        log
        -fopenmp
        -static-openmp
    )
    message(STATUS "Building camera_match_ncnn for ${ANDROID_ABI} from ${NCNN_ROOT}")
else()
    message(STATUS "Skipping camera_match_ncnn for ${ANDROID_ABI} (NCNN_ANDROID_DIR not set or ABI missing)")
endif()
