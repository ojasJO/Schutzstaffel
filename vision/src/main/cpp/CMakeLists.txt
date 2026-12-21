cmake_minimum_required(VERSION 3.22.1)
project(camera_match_yuv LANGUAGES CXX)

add_library(camera_match_yuv SHARED yuv_jni.cpp)
target_compile_features(camera_match_yuv PRIVATE cxx_std_17)
target_compile_options(camera_match_yuv PRIVATE -O3 -Wall -Wextra)
