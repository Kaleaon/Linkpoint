cmake_minimum_required(VERSION 3.22.1)
project(linkpoint_native LANGUAGES CXX)

add_library(
    linkpoint_voice_apm
    SHARED
    linkpoint_voice_apm.cpp
)

target_compile_features(linkpoint_voice_apm PRIVATE cxx_std_17)
target_compile_options(linkpoint_voice_apm PRIVATE -Wall -Wextra -fvisibility=hidden)
target_link_options(linkpoint_voice_apm PRIVATE -Wl,-z,max-page-size=16384)

find_library(log-lib log)

target_link_libraries(
    linkpoint_voice_apm
    ${log-lib}
    dl
)

add_library(
    linkpoint_texcomp
    SHARED
    linkpoint_texcomp.cpp
    linkpoint_texcomp_jni.cpp
)

target_compile_features(linkpoint_texcomp PRIVATE cxx_std_17)
target_compile_options(linkpoint_texcomp PRIVATE -O3 -Wall -Wextra -fvisibility=hidden)
target_link_options(linkpoint_texcomp PRIVATE -Wl,-z,max-page-size=16384)

