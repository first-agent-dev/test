cmake_minimum_required(VERSION 3.22.1)
project(byedpi_android LANGUAGES C ASM)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_C_EXTENSIONS ON)

# Align ELF LOAD segments to 16 KB for Android 15+ 16 KB page-size devices (Nothing Phone 3a).
add_link_options("-Wl,-z,max-page-size=16384")

add_library(byedpi SHARED
    byedpi_jni.c
    tcp_sockets.c
    byedpi/main.c
    byedpi/packets.c
    byedpi/conev.c
    byedpi/proxy.c
    byedpi/desync.c
    byedpi/mpool.c
    byedpi/extend.c
)

target_include_directories(byedpi PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/byedpi")
target_compile_definitions(byedpi PRIVATE _DEFAULT_SOURCE ANDROID_APP FAKE_SUPPORT)
target_compile_options(byedpi PRIVATE -Wall -Wextra -Wno-unused-parameter)
target_link_libraries(byedpi PRIVATE log)

# Q28-selected, immutable HEV TUN-to-SOCKS adapter. This is a separate shared
# library; VPN service lifecycle and truthful READY signaling are implemented
# above this native seam and are not implied by successful compilation.
add_subdirectory(hev)
