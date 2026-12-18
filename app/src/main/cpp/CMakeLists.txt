cmake_minimum_required(VERSION 3.22.1)
project(simoria_sim LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_library(simoria_sim SHARED
    jni_bridge.cpp
    voxel_world.cpp
    water.cpp
    simulation_core.cpp
    simulation_ai.cpp
    simulation_frame.cpp
)

target_compile_options(simoria_sim PRIVATE
    -O3
    -ffast-math
    -fno-exceptions
    -fno-rtti
    -Wall
    -Wextra
    -Wno-unused-parameter
    -fvisibility=hidden
)

if(ANDROID)
    target_link_libraries(simoria_sim PRIVATE log)
endif()
