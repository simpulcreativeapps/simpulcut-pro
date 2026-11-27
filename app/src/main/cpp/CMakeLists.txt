cmake_minimum_required(VERSION 3.22.1)
project("simpulcut_core" LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(
    simpulcut_core
    SHARED
    simpulcut_jni.cpp
)

find_library(log-lib log)

if(log-lib)
    target_link_libraries(simpulcut_core ${log-lib})
endif()
