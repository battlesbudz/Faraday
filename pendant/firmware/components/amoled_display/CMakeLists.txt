idf_component_register(SRCS "amoled_display.c"
    INCLUDE_DIRS "include"
    REQUIRES esp_lvgl_adapter esp_lcd lvgl
    PRIV_REQUIRES esp_board_manager)
if(ORBITAL_QEMU)
    target_compile_definitions(${COMPONENT_LIB} PRIVATE ORBITAL_QEMU=1)
endif()
