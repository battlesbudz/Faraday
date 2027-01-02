cmake_minimum_required(VERSION 3.16)

# Waveshare official common drivers, copied as-is from
# waveshareteam/ESP32-S3-Touch-AMOLED-1.75 examples/common and
# examples/esp-idf/05_Spec_Analyzer/components/bsp_extra.
list(APPEND EXTRA_COMPONENT_DIRS "${CMAKE_CURRENT_LIST_DIR}/components")
include($ENV{IDF_PATH}/tools/cmake/project.cmake)
project(orbital_pendant)
