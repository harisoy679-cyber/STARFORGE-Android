
cmake_minimum_required(VERSION 3.22.1)

project("starforge_native")

set(CMAKE_CXX_STANDARD 23)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(starforge_native SHARED
    native_bridge.cpp
    stacking_engine.cpp
    stacking_jni.cpp
    raw16_demosaic.cpp
)

target_include_directories(starforge_native PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party/libraw/include
)

find_library(log-lib log)
find_library(android-lib android)

add_library(raw SHARED IMPORTED)
set_target_properties(raw PROPERTIES
    IMPORTED_LOCATION
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party/libraw/libs/${ANDROID_ABI}/libraw.so
)

target_link_libraries(starforge_native
    raw
    z
    ${log-lib}
    ${android-lib}
)
