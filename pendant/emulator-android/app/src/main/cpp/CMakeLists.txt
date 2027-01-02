cmake_minimum_required(VERSION 3.22)
project(orbital_firmware C)

set(FW ${CMAKE_CURRENT_SOURCE_DIR}/../../../../../firmware)
set(LVGL ${FW}/managed_components/lvgl__lvgl)

set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
add_subdirectory(${FW}/third_party/opus ${CMAKE_CURRENT_BINARY_DIR}/opus)

file(GLOB_RECURSE LVGL_SOURCES ${LVGL}/src/*.c)

add_library(orbital_firmware SHARED
    android_hal.c
    jni_bridge.c
    ${FW}/main/pendant_ui.c
    ${FW}/main/gestures.c
    ${FW}/main/orbital_control.c
    ${FW}/main/opus_pipe.c
    ${FW}/main/wisp_frames.c
    ${FW}/main/fonts/orbital_font_22.c
    ${FW}/main/fonts/orbital_font_28.c
    ${FW}/main/fonts/orbital_font_64.c
    ${FW}/main/fonts/orbital_font_72.c
    ${FW}/main/ui_assets/orbital_music_btn_play.c
    ${FW}/main/ui_assets/orbital_music_btn_pause.c
    ${FW}/main/ui_assets/orbital_music_btn_prev.c
    ${FW}/main/ui_assets/orbital_music_btn_next.c
    ${LVGL_SOURCES}
)

target_compile_definitions(orbital_firmware PRIVATE
    ORBITAL_ANDROID=1
    LV_CONF_INCLUDE_SIMPLE
    LV_LVGL_H_INCLUDE_SIMPLE
)

target_include_directories(orbital_firmware PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/include
    ${FW}/main
    ${FW}/main/fonts
    ${LVGL}
    ${LVGL}/src
    ${FW}/third_party/opus/include
)

target_link_libraries(orbital_firmware opus m log)
