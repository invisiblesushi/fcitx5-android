# Prefer: -DECM_DIR=... (Gradle), then ECM_DIR env, then common install locations.
# ECM is host-only; Android's default package find mode often ignores host paths.
set(_fcitx5_ecm_saved_find_root_path_mode_package "${CMAKE_FIND_ROOT_PATH_MODE_PACKAGE}")
set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE BOTH)

set(_fcitx5_ecm_dir "")
if(DEFINED ENV{ECM_DIR} AND NOT "$ENV{ECM_DIR}" STREQUAL "" AND EXISTS "$ENV{ECM_DIR}/ECMConfig.cmake")
    set(_fcitx5_ecm_dir "$ENV{ECM_DIR}")
elseif(DEFINED ECM_DIR AND EXISTS "${ECM_DIR}/ECMConfig.cmake")
    set(_fcitx5_ecm_dir "${ECM_DIR}")
elseif(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/../../../vendor/ecm/share/ECM/cmake/ECMConfig.cmake")
    # Populated by :lib:fcitx5:prepareBundledEcm (Windows) before configureCMake; avoids relying on Gradle -D timing.
    set(_fcitx5_ecm_dir "${CMAKE_CURRENT_SOURCE_DIR}/../../../vendor/ecm/share/ECM/cmake")
elseif(CMAKE_HOST_WIN32)
    set(_fcitx5_ecm_msys_roots "")
    if(DEFINED ENV{MSYS2_PREFIX} AND NOT "$ENV{MSYS2_PREFIX}" STREQUAL "")
        file(TO_CMAKE_PATH "$ENV{MSYS2_PREFIX}" _fcitx5_msys2_prefix)
        list(APPEND _fcitx5_ecm_msys_roots "${_fcitx5_msys2_prefix}/share/ECM/cmake")
    endif()
    list(APPEND _fcitx5_ecm_msys_roots
        "C:/msys64/ucrt64/share/ECM/cmake"
        "C:/msys64/mingw64/share/ECM/cmake"
        "C:/msys64/clang64/share/ECM/cmake"
        "D:/msys64/ucrt64/share/ECM/cmake"
        "D:/msys64/mingw64/share/ECM/cmake"
        "D:/msys64/clang64/share/ECM/cmake")
    foreach(_ecm_root IN LISTS _fcitx5_ecm_msys_roots)
        if(_ecm_root AND EXISTS "${_ecm_root}/ECMConfig.cmake")
            set(_fcitx5_ecm_dir "${_ecm_root}")
            break()
        endif()
    endforeach()
elseif(CMAKE_HOST_APPLE)
    if(CMAKE_HOST_SYSTEM_PROCESSOR STREQUAL "arm64")
        set(_fcitx5_ecm_try /opt/homebrew/share/ECM/cmake)
    else()
        set(_fcitx5_ecm_try /usr/local/share/ECM/cmake)
    endif()
    if(EXISTS "${_fcitx5_ecm_try}/ECMConfig.cmake")
        set(_fcitx5_ecm_dir "${_fcitx5_ecm_try}")
    endif()
else()
    if(EXISTS "/usr/share/ECM/cmake/ECMConfig.cmake")
        set(_fcitx5_ecm_dir "/usr/share/ECM/cmake")
    endif()
endif()

if(NOT _fcitx5_ecm_dir STREQUAL "")
    find_package(ECM REQUIRED CONFIG PATHS "${_fcitx5_ecm_dir}" NO_DEFAULT_PATH)
else()
    if(CMAKE_HOST_WIN32)
        message(FATAL_ERROR
            "KDE Extra CMake Modules (ECM) not found. The Android SDK \"CMake\" package does not install ECM.\n"
            "Per README: in MSYS2 UCRT64 run:\n"
            "  pacman -S mingw-w64-ucrt-x86_64-extra-cmake-modules mingw-w64-ucrt-x86_64-gettext\n"
            "Or set in the repo root local.properties (forward slashes):\n"
            "  ecm.dir=C:/msys64/ucrt64/share/ECM/cmake\n"
            "Use the path where ECMConfig.cmake exists on your machine.")
    endif()
    find_package(ECM REQUIRED CONFIG)
endif()

set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE "${_fcitx5_ecm_saved_find_root_path_mode_package}")
