cmake_minimum_required(VERSION 3.22.1)
project(linkpoint_native LANGUAGES C CXX)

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

add_library(
    openjp2_static
    STATIC
    third_party/openjpeg/bio.c
    third_party/openjpeg/cio.c
    third_party/openjpeg/dwt.c
    third_party/openjpeg/event.c
    third_party/openjpeg/function_list.c
    third_party/openjpeg/ht_dec.c
    third_party/openjpeg/image.c
    third_party/openjpeg/invert.c
    third_party/openjpeg/j2k.c
    third_party/openjpeg/jp2.c
    third_party/openjpeg/mct.c
    third_party/openjpeg/mqc.c
    third_party/openjpeg/openjpeg.c
    third_party/openjpeg/opj_clock.c
    third_party/openjpeg/opj_malloc.c
    third_party/openjpeg/pi.c
    third_party/openjpeg/sparse_array.c
    third_party/openjpeg/t1.c
    third_party/openjpeg/t2.c
    third_party/openjpeg/tcd.c
    third_party/openjpeg/tgt.c
    third_party/openjpeg/thread.c
)

target_include_directories(openjp2_static PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/third_party/openjpeg)
target_compile_definitions(openjp2_static PUBLIC OPJ_STATIC)
target_compile_options(openjp2_static PRIVATE -O3 -fvisibility=hidden)

add_library(
    linkpoint_j2k
    SHARED
    linkpoint_j2k.cpp
    linkpoint_j2k_jni.cpp
)

target_compile_features(linkpoint_j2k PRIVATE cxx_std_17)
target_compile_options(linkpoint_j2k PRIVATE -O3 -Wall -Wextra -fvisibility=hidden)
target_link_options(linkpoint_j2k PRIVATE -Wl,-z,max-page-size=16384)
target_link_libraries(
    linkpoint_j2k
    PRIVATE
    openjp2_static
    m
)


