# Copyright 2026-2027 XiaoTong6666
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     https://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#
# SPDX-License-Identifier: Apache-2.0

cmake_minimum_required(VERSION 3.22)
project(meowscope_startup_fixture LANGUAGES CXX ASM)
add_library(meowscope_startup_fixture SHARED startup.cpp)
target_compile_options(meowscope_startup_fixture PRIVATE -Wall -Wextra -Werror -fvisibility=hidden)
target_link_options(meowscope_startup_fixture PRIVATE -Wl,-z,max-page-size=16384 -Wl,--build-id=sha1)
add_library(meowscope_syscall_fixture SHARED syscall_fixture.cpp gateway_fixture.S)
target_compile_options(meowscope_syscall_fixture PRIVATE -Wall -Wextra -Werror -fvisibility=hidden)
target_link_options(meowscope_syscall_fixture PRIVATE -Wl,-z,max-page-size=16384 -Wl,--build-id=sha1)
