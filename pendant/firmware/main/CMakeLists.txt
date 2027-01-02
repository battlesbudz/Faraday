idf_component_register(
    SRCS
        "main.c"
        "gatt_server.c"
        "opus_pipe.c"
        "gestures.c"
        "pendant_ui.c"
        "wisp_frames.c"
        "battery.c"
        "camera_placeholder.c"
    INCLUDE_DIRS "."
    REQUIRES
        nvs_flash
        bt
        driver
        amoled_display
        amoled_audio
        bsp_extra
        esp_board_manager
        gen_bmgr_codes
        waveshare__qmi8658
)
if(ORBITAL_QEMU)
    target_compile_definitions(${COMPONENT_LIB} PRIVATE ORBITAL_QEMU=1)
endif()
