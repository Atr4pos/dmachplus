cmake_minimum_required(VERSION 3.22.1)
project(dmach_sequencer LANGUAGES CXX)

add_library(dmach_sequencer SHARED sequencer_bridge.cpp effects_bridge.cpp performance_bridge.cpp benchmark.cpp
    vendor/airwindows/TapeDelay2Proc.cpp
    vendor/plateau/Plateau/Dattorro.cpp vendor/plateau/dsp/filters/OnePoleFilters.cpp)
target_compile_features(dmach_sequencer PRIVATE cxx_std_17)
target_compile_options(dmach_sequencer PRIVATE -Wall -Wextra -Werror)
# Keep the checkout path out of file names embedded by assertions and diagnostics.
get_filename_component(dmach_root "${CMAKE_CURRENT_SOURCE_DIR}/../../../.." ABSOLUTE)
target_compile_options(dmach_sequencer PRIVATE "-ffile-prefix-map=${dmach_root}=.")
# Keep Debug symbols/assertions while optimizing the app-owned realtime DSP.
# No fast-math: preserve the existing floating-point rules and safety checks.
target_compile_options(dmach_sequencer PRIVATE "$<$<CONFIG:Debug>:-O2>")
target_link_libraries(dmach_sequencer PRIVATE dl)
target_link_options(dmach_sequencer PRIVATE "-Wl,-z,max-page-size=16384")

# Upstream DSP uses intentional switch fallthrough and unused template arguments.
set_source_files_properties(vendor/airwindows/TapeDelay2Proc.cpp effects_bridge.cpp PROPERTIES COMPILE_OPTIONS "-Wno-unused-parameter;-Wno-implicit-fallthrough")
set_property(SOURCE effects_bridge.cpp APPEND PROPERTY COMPILE_OPTIONS "-Wno-unused-private-field")
set_source_files_properties(vendor/plateau/Plateau/Dattorro.cpp vendor/plateau/dsp/filters/OnePoleFilters.cpp
    PROPERTIES COMPILE_OPTIONS "-Wno-unused-private-field")
