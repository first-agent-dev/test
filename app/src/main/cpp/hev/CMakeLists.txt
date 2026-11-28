# CMake port of the pinned upstream Android.mk source lists. Keep the source
# set local and deterministic; the bundled upstream JNI entrypoint is excluded
# because it binds to an unrelated Java class and reports thread creation as
# running rather than truthful tunnel readiness.
set(HEV_REVISION "867e1e59dcf30ed75c0ee840991e441539fafb92")
set(HEV_ROOT "${CMAKE_CURRENT_SOURCE_DIR}")

function(hev_collect_sources output directory)
    file(GLOB_RECURSE sources CONFIGURE_DEPENDS
        "${directory}/*.c"
        "${directory}/*.S"
    )
    # Windows file globbing is case-insensitive, so *.S also collects every
    # lowercase, architecture-specific *.s backend. Those are included by the
    # single preprocessed hev-task-execute.S dispatcher and must not be built
    # as independent sources (the wrong ISA and ABI would be assembled).
    list(FILTER sources EXCLUDE REGEX "\\.s$")
    list(SORT sources)
    set(${output} "${sources}" PARENT_SCOPE)
endfunction()

hev_collect_sources(HEV_SOURCES "${HEV_ROOT}/src")
list(REMOVE_ITEM HEV_SOURCES "${HEV_ROOT}/src/hev-jni.c")
hev_collect_sources(HEV_TASK_SYSTEM_SOURCES "${HEV_ROOT}/third-part/hev-task-system/src")
hev_collect_sources(HEV_LWIP_SOURCES "${HEV_ROOT}/third-part/lwip/src")
hev_collect_sources(HEV_YAML_SOURCES "${HEV_ROOT}/third-part/yaml/src")

add_library(hev_task_system STATIC ${HEV_TASK_SYSTEM_SOURCES})
set_target_properties(hev_task_system PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_include_directories(hev_task_system PUBLIC
    "${HEV_ROOT}/third-part/hev-task-system/src"
    "${HEV_ROOT}/third-part/hev-task-system/include"
)
target_compile_definitions(hev_task_system PRIVATE
    ENABLE_STACK_OVERFLOW_DETECTION
    ENABLE_IO_SPLICE_SYSCALL
    CONFIG_STACK_BACKEND=STACK_MMAP
    CONFIG_STACK_OVERFLOW_DETECTION=1
    CONFIG_MEMALLOC_SLICE_ALIGN=16
    CONFIG_MEMALLOC_SLICE_MAX_SIZE=4096
    CONFIG_MEMALLOC_SLICE_MAX_COUNT=1000
    CONFIG_SCHED_CLOCK=CLOCK_NONE
    CONFIG_SCHED_IO_POLL_INTERVAL=50000
)
target_compile_options(hev_task_system PRIVATE -fno-stack-clash-protection -fvisibility=hidden)

add_library(hev_lwip STATIC ${HEV_LWIP_SOURCES})
set_target_properties(hev_lwip PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_include_directories(hev_lwip PUBLIC
    "${HEV_ROOT}/third-part/lwip/src/include"
    "${HEV_ROOT}/third-part/lwip/src/ports/include"
)
target_compile_definitions(hev_lwip PRIVATE FD_SET_DEFINED SOCKLEN_T_DEFINED)
target_compile_options(hev_lwip PRIVATE -fno-stack-clash-protection)

add_library(hev_yaml STATIC ${HEV_YAML_SOURCES})
set_target_properties(hev_yaml PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_include_directories(hev_yaml PUBLIC
    "${HEV_ROOT}/third-part/yaml/src"
    "${HEV_ROOT}/third-part/yaml/include"
)
target_compile_definitions(hev_yaml PRIVATE
    YAML_VERSION_MAJOR=0
    YAML_VERSION_MINOR=2
    YAML_VERSION_PATCH=5
    YAML_VERSION_STRING="0.2.5"
)
target_compile_options(hev_yaml PRIVATE -fno-stack-clash-protection)

add_library(hev_socks5_tunnel SHARED
    ${HEV_SOURCES}
    "${CMAKE_CURRENT_LIST_DIR}/../hev_jni.c"
)
target_include_directories(hev_socks5_tunnel PRIVATE
    "${HEV_ROOT}/src"
    "${HEV_ROOT}/src/misc"
    "${HEV_ROOT}/src/core/include"
    "${HEV_ROOT}/third-part/yaml/include"
    "${HEV_ROOT}/third-part/lwip/src/include"
    "${HEV_ROOT}/third-part/lwip/src/ports/include"
    "${HEV_ROOT}/third-part/hev-task-system/include"
)
target_compile_definitions(hev_socks5_tunnel PRIVATE
    ANDROID
    ENABLE_LIBRARY
    FD_SET_DEFINED
    SOCKLEN_T_DEFINED
    HEV_PINNED_REVISION="${HEV_REVISION}"
)
target_compile_options(hev_socks5_tunnel PRIVATE
    -Wall
    -Wextra
    -fno-stack-clash-protection
)
target_link_options(hev_socks5_tunnel PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
)
target_link_libraries(hev_socks5_tunnel PRIVATE
    hev_yaml
    hev_lwip
    hev_task_system
    log
)
