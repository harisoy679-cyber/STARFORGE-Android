cmake_minimum_required(VERSION 3.22.1)

project(starforge_native LANGUAGES CXX)

# DSS 6.3+ uses the Skyshot C++ astrometric solver for plate-solving.
# Pin the same upstream revision so Android builds are reproducible.
# The upstream repository keeps its CMake project under cpp/ (no root CMakeLists).
# Optimize native dependencies in Android debug builds so star detection does not time out.
set(CMAKE_C_FLAGS_DEBUG "-O2 -g0 -DNDEBUG")
set(CMAKE_CXX_FLAGS_DEBUG "-O2 -g0 -DNDEBUG")
set(CMAKE_C_FLAGS_RELWITHDEBINFO "-O2 -g0 -DNDEBUG")
set(CMAKE_CXX_FLAGS_RELWITHDEBINFO "-O2 -g0 -DNDEBUG")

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

# Android NDK r27 libc++ does not provide floating-point std::from_chars.
# Patch Skyshot's small decimal parser in the fetched build tree to use
# strtod after its own strict grammar validation. This keeps the upstream
# source pinned and avoids maintaining a fork just for this portability fix.
set(SKYSHOT_COMMON_CPP "${skyshot_SOURCE_DIR}/cpp/src/common.cpp")
file(READ "${SKYSHOT_COMMON_CPP}" SKYSHOT_COMMON_CONTENT)
set(SKYSHOT_FROM_CHARS_BLOCK [=[
  auto r = std::from_chars(norm.data(), norm.data() + norm.size(), v);
  if (r.ec == std::errc::result_out_of_range) {
    // Overflow -> inf, underflow -> 0 (as Rust does).
    v = std::strtod(norm.c_str(), nullptr);
  } else if (r.ec != std::errc()) {
    return std::nullopt;
  }
]=])
set(SKYSHOT_STRTOD_BLOCK [=[
  char* parseEnd = nullptr;
  v = std::strtod(norm.c_str(), &parseEnd);
  if (parseEnd != norm.c_str() + norm.size()) {
    return std::nullopt;
  }
]=])
string(FIND "${SKYSHOT_COMMON_CONTENT}" "${SKYSHOT_FROM_CHARS_BLOCK}" SKYSHOT_FROM_CHARS_OFFSET)
if(SKYSHOT_FROM_CHARS_OFFSET EQUAL -1)
    message(FATAL_ERROR "Skyshot parse_f64 compatibility patch no longer matches pinned upstream source")
endif()
string(REPLACE "${SKYSHOT_FROM_CHARS_BLOCK}" "${SKYSHOT_STRTOD_BLOCK}" SKYSHOT_COMMON_CONTENT "${SKYSHOT_COMMON_CONTENT}")
file(WRITE "${SKYSHOT_COMMON_CPP}" "${SKYSHOT_COMMON_CONTENT}")

# Skyshot's JSON parser also uses floating-point from_chars, unavailable in
# Android NDK r27 libc++. Its tokenizer validates JSON number grammar first,
# so strtod plus an end-pointer check is a safe portable conversion.
set(SKYSHOT_JSON_CPP "${skyshot_SOURCE_DIR}/cpp/src/json.cpp")
file(READ "${SKYSHOT_JSON_CPP}" SKYSHOT_JSON_CONTENT)
set(SKYSHOT_JSON_FROM_CHARS [=[
    auto r = std::from_chars(num.data(), num.data() + num.size(), d);
    if (r.ec == std::errc::result_out_of_range) fail("number out of range");
    if (r.ec != std::errc()) fail("invalid number");
]=])
set(SKYSHOT_JSON_STRTOD [=[
    std::string numString(num);
    char* parseEnd = nullptr;
    d = std::strtod(numString.c_str(), &parseEnd);
    if (parseEnd != numString.c_str() + numString.size()) fail("invalid number");
    if (!std::isfinite(d)) fail("number out of range");
]=])
string(FIND "${SKYSHOT_JSON_CONTENT}" "${SKYSHOT_JSON_FROM_CHARS}" SKYSHOT_JSON_FROM_CHARS_OFFSET)
if(SKYSHOT_JSON_FROM_CHARS_OFFSET EQUAL -1)
    message(FATAL_ERROR "Skyshot JSON floating parser compatibility patch no longer matches pinned upstream source")
endif()
string(REPLACE "${SKYSHOT_JSON_FROM_CHARS}" "${SKYSHOT_JSON_STRTOD}" SKYSHOT_JSON_CONTENT "${SKYSHOT_JSON_CONTENT}")
file(WRITE "${SKYSHOT_JSON_CPP}" "${SKYSHOT_JSON_CONTENT}")

add_subdirectory("${skyshot_SOURCE_DIR}/cpp" "${skyshot_BINARY_DIR}/cpp")

set(LIBRAW_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/third_party/libraw")

add_library(libraw STATIC IMPORTED)

set_target_properties(libraw PROPERTIES
    IMPORTED_LOCATION "${LIBRAW_ROOT}/lib/${ANDROID_ABI}/libraw.a"
    INTERFACE_INCLUDE_DIRECTORIES "${LIBRAW_ROOT}/include"
)

# LibRaw uses libjpeg-turbo for lossy-compressed DNG and zlib for Deflate DNG.
add_library(starforge_jpeg STATIC IMPORTED)
set_target_properties(starforge_jpeg PROPERTIES
    IMPORTED_LOCATION "${LIBRAW_ROOT}/lib/${ANDROID_ABI}/libjpeg.a"
    INTERFACE_INCLUDE_DIRECTORIES "${LIBRAW_ROOT}/jpeg/${ANDROID_ABI}"
)

set(STARFORGE_RUST_LIB "${CMAKE_CURRENT_SOURCE_DIR}/rust-libs/${ANDROID_ABI}/libstarforge_core.a")
if(NOT EXISTS "${STARFORGE_RUST_LIB}")
    message(FATAL_ERROR "Missing Rust core for ${ANDROID_ABI}: ${STARFORGE_RUST_LIB}. Build the Rust Android targets before CMake.")
endif()
add_library(starforge_rust STATIC IMPORTED GLOBAL)
set_target_properties(starforge_rust PROPERTIES IMPORTED_LOCATION "${STARFORGE_RUST_LIB}")

add_library(starforge_native SHARED
    native_bridge.cpp
    stacking_engine.cpp
    stacking_jni.cpp
    raw16_demosaic.cpp
    stacking_engine16_rust.cpp
    stacking_jni16.cpp
    dss_android_adapter.cpp
    dss_affine_registration.cpp
    astro_postprocessing16.cpp
)

target_include_directories(starforge_native PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../../../../rust/include")
target_compile_features(starforge_native PRIVATE cxx_std_23)

# Keep native image-processing kernels optimized even in the debug APK.
# This materially reduces CPU time in calibration, registration and stacking.
target_compile_options(starforge_native PRIVATE
    -Wall -Wextra -Wpedantic
    -O3
    -fno-math-errno
)

target_link_libraries(starforge_native PRIVATE starforge_rust libraw starforge_jpeg skyshot z android log dl m)
