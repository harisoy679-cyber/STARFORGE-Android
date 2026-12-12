cmake_minimum_required(VERSION 3.22.1)

project(starforge_native LANGUAGES CXX)

# DSS 6.3+ uses the Skyshot C++ astrometric solver for plate-solving.
# Pin the same upstream revision so Android builds are reproducible.
# The upstream repository keeps its CMake project under cpp/ (no root CMakeLists).
include(FetchContent)
set(SKYSHOT_BUILD_CLI OFF CACHE BOOL "" FORCE)
set(SKYSHOT_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(SKYSHOT_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(SKYSHOT_INSTALL OFF CACHE BOOL "" FORCE)
FetchContent_Declare(
    skyshot
    GIT_REPOSITORY https://github.com/perdrix52/skyshot-solver.git
    GIT_TAG 97f65a400852ff4cc3aba0328910509a34e4fbdc
    GIT_SHALLOW FALSE
)
FetchContent_GetProperties(skyshot)
if(NOT skyshot_POPULATED)
    FetchContent_Populate(skyshot)
endif()
add_subdirectory("${skyshot_SOURCE_DIR}/cpp" "${skyshot_BINARY_DIR}/cpp")

set(LIBRAW_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/third_party/libraw")

add_library(libraw STATIC IMPORTED)

set_target_properties(libraw PROPERTIES
    IMPORTED_LOCATION "${LIBRAW_ROOT}/lib/${ANDROID_ABI}/libraw.a"
    INTERFACE_INCLUDE_DIRECTORIES "${LIBRAW_ROOT}/include"
)

add_library(starforge_native SHARED
    native_bridge.cpp
    stacking_engine.cpp
    stacking_jni.cpp
    raw16_demosaic.cpp
    stacking_engine16.cpp
    stacking_jni16.cpp
    dss_android_adapter.cpp
    dss_affine_registration.cpp
)

target_compile_features(starforge_native PRIVATE cxx_std_23)

# Keep native image-processing kernels optimized even in the debug APK.
# This materially reduces CPU time in calibration, registration and stacking.
target_compile_options(starforge_native PRIVATE
    -Wall -Wextra -Wpedantic
    -O3
    -fno-math-errno
)

target_link_libraries(starforge_native PRIVATE libraw skyshot z android log)
