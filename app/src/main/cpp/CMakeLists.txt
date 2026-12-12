cmake_minimum_required(VERSION 3.22.1)
project(delta_bridge LANGUAGES CXX)

add_library(delta_bridge SHARED retro_session.cpp)
target_compile_features(delta_bridge PRIVATE cxx_std_17)
target_compile_options(delta_bridge PRIVATE -Wall -Wextra)
target_link_libraries(delta_bridge PRIVATE dl EGL GLESv3 log)
