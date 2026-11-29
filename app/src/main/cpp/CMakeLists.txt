cmake_minimum_required(VERSION 3.22.1)
project("native_sink")

add_library(native_sink SHARED native_sink.cpp)

find_library(aaudio-lib aaudio)
find_library(log-lib log)

target_link_libraries(native_sink ${aaudio-lib} ${log-lib})
