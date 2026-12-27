cmake_minimum_required(VERSION 3.22.1)
project("gamyhub_uinput" LANGUAGES CXX)

add_library(
    gamyhub_uinput
    SHARED
    uinput_engine.cpp
    evdev_monitor.cpp
    native_bridge.cpp
)

find_library(log-lib log)

target_link_libraries(
    gamyhub_uinput
    ${log-lib}
)
