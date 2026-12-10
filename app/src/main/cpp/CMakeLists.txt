cmake_minimum_required(VERSION 3.22.1)
project(starforge_native LANGUAGES CXX)

add_library(starforge_native SHARED
    native_bridge.cpp
)

target_compile_features(starforge_native PRIVATE cxx_std_23)

target_compile_options(starforge_native PRIVATE
    -Wall
    -Wextra
    -Wpedantic
)

# DSS kernel sources and their dependencies are intentionally not linked yet.
# Add them only after the Android compatibility/dependency audit is complete.
target_link_libraries(starforge_native PRIVATE android log)
