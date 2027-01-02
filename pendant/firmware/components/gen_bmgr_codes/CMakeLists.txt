# Board information output
message(STATUS "Selected Board: esp32_s3_touch_amoled_1_75")
message(STATUS "Board Path: /agent/repos/Faraday/pendant/firmware/managed_components/waveshare__waveshare_boards/boards/esp32_s3_touch_amoled_1_75")

idf_component_register(
    SRC_DIRS "." "../../managed_components/waveshare__waveshare_boards/boards/esp32_s3_touch_amoled_1_75"
    INCLUDE_DIRS "." "../../managed_components/waveshare__waveshare_boards/boards/esp32_s3_touch_amoled_1_75"
    REQUIRES esp_board_manager
)

# This is equivalent to adding WHOLE_ARCHIVE option to the idf_component_register call above:
idf_component_set_property(${COMPONENT_NAME} WHOLE_ARCHIVE TRUE)
