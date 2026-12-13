cmake_minimum_required(VERSION 3.22.1)
project(smoothrec_native LANGUAGES CXX)

add_library(smoothrec_native SHARED audio_mixer.cpp)
target_compile_features(smoothrec_native PRIVATE cxx_std_17)
target_compile_options(smoothrec_native PRIVATE -Wall -Wextra -Werror)
