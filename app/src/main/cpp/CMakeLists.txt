cmake_minimum_required(VERSION 3.22.1)
project(questmic)

find_package(shadowhook REQUIRED CONFIG)
find_library(aaudio-lib aaudio REQUIRED)
find_library(android-lib android REQUIRED)
find_library(log-lib log REQUIRED)

add_library(questmic SHARED native_mic.cpp)

target_link_libraries(questmic
        shadowhook::shadowhook
        ${aaudio-lib}
        ${android-lib}
        ${log-lib})
