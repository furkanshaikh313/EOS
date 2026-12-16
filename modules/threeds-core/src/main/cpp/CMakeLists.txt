cmake_minimum_required(VERSION 3.22.1)
project(threeds_bridge LANGUAGES CXX)
add_library(threeds_bridge SHARED bridge.cpp)
target_compile_features(threeds_bridge PRIVATE cxx_std_17)
target_compile_options(threeds_bridge PRIVATE -Wall -Wextra)
target_link_libraries(threeds_bridge PRIVATE dl EGL GLESv3 android aaudio log)
# Debug builds too: searching the console's memory takes most of a minute without it.
target_compile_options(threeds_bridge PRIVATE -O2)
