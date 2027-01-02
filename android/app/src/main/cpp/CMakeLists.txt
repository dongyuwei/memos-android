cmake_minimum_required(VERSION 3.22)
project(tinyasr_jni C)

# 预编译的 tinyasr 静态库（scripts/build-tinyasr.sh 产出，不进 git）。
add_library(tinyasr STATIC IMPORTED)
set_target_properties(tinyasr PROPERTIES
    IMPORTED_LOCATION ${CMAKE_CURRENT_SOURCE_DIR}/libs/${ANDROID_ABI}/libtinyasr.a)

add_library(tinyasr_jni SHARED tinyasr_jni.c)
target_include_directories(tinyasr_jni PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_link_libraries(tinyasr_jni tinyasr)
