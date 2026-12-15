cmake_minimum_required(VERSION 3.22)
project(yue2probe C)

add_library(yue2probe SHARED npu_probe.c)
target_compile_options(yue2probe PRIVATE -Wall -Wextra -Werror -O2)
target_link_libraries(yue2probe PRIVATE dl log)
