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
target_compile_options(
    linkpoint_texcomp
    PRIVATE
    $<$<CONFIG:Debug>:-O1>
    $<$<CONFIG:Release>:-O3>
    $<$<CONFIG:RelWithDebInfo>:-O3>
    -Wall
    -Wextra
    -fvisibility=hidden
)
target_link_options(linkpoint_texcomp PRIVATE -Wl,-z,max-page-size=16384)

add_library(
    openjp2_static
    STATIC
    third_party/openjpeg/openjp2_amalgam.c
)

target_include_directories(openjp2_static PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/third_party/openjpeg)
target_compile_definitions(openjp2_static PUBLIC OPJ_STATIC)
target_compile_options(
    openjp2_static
    PRIVATE
    $<$<CONFIG:Debug>:-O1>
    $<$<CONFIG:Release>:-O3>
    $<$<CONFIG:RelWithDebInfo>:-O3>
    -fvisibility=hidden
)

add_library(
    linkpoint_j2k
    SHARED
    linkpoint_j2k.cpp
    linkpoint_j2k_jni.cpp
)

target_compile_features(linkpoint_j2k PRIVATE cxx_std_17)
target_compile_options(
    linkpoint_j2k
    PRIVATE
    $<$<CONFIG:Debug>:-O1>
    $<$<CONFIG:Release>:-O3>
    $<$<CONFIG:RelWithDebInfo>:-O3>
    -Wall
    -Wextra
    -fvisibility=hidden
)
target_link_options(linkpoint_j2k PRIVATE -Wl,-z,max-page-size=16384)
target_link_libraries(
    linkpoint_j2k
    PRIVATE
    openjp2_static
    m
)

add_library(
    ogg_static
    STATIC
    third_party/ogg/ogg_amalgam.c
)

target_include_directories(ogg_static PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/third_party/ogg)
target_compile_options(
    ogg_static
    PRIVATE
    $<$<CONFIG:Debug>:-O1>
    $<$<CONFIG:Release>:-O3>
    $<$<CONFIG:RelWithDebInfo>:-O3>
    -fvisibility=hidden
)

add_library(
    vorbis_static
    STATIC
    third_party/vorbis/vorbis_amalgam.c
)

target_include_directories(vorbis_static PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/third_party/vorbis)
target_link_libraries(vorbis_static PUBLIC ogg_static)
target_compile_options(
    vorbis_static
    PRIVATE
    $<$<CONFIG:Debug>:-O1>
    $<$<CONFIG:Release>:-O3>
    $<$<CONFIG:RelWithDebInfo>:-O3>
    -fvisibility=hidden
)

add_library(
    linkpoint_vorbis
    SHARED
    linkpoint_vorbis.cpp
    linkpoint_vorbis_jni.cpp
)

target_compile_features(linkpoint_vorbis PRIVATE cxx_std_17)
target_compile_options(
    linkpoint_vorbis
    PRIVATE
    $<$<CONFIG:Debug>:-O1>
    $<$<CONFIG:Release>:-O3>
    $<$<CONFIG:RelWithDebInfo>:-O3>
    -Wall
    -Wextra
    -fvisibility=hidden
)
target_link_options(linkpoint_vorbis PRIVATE -Wl,-z,max-page-size=16384)
target_link_libraries(
    linkpoint_vorbis
    PRIVATE
    vorbis_static
    ogg_static
    m
)


