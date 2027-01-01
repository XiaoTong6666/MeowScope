#!/usr/bin/env python3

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

"""Build the pinned LSP Dobby backend and inject real mprotect failures at its write boundary."""
from pathlib import Path
import subprocess
root=Path(__file__).resolve().parents[1]
source=root/'build/lsp-dobby-host-source'
build=root/'build/lsp-dobby-host'
source.mkdir(parents=True,exist_ok=True)
(source/'CMakeLists.txt').write_text('''cmake_minimum_required(VERSION 3.10)
project(meowscope_dobby_failure C CXX ASM)
set(Plugin.SymbolResolver OFF CACHE BOOL "" FORCE)
add_subdirectory(../../third_party/lsp-runtime/external/dobby upstream)
add_executable(patch_failure ../../script-native/src/test/cpp/dobby_patch_failure_test.cpp)
target_link_libraries(patch_failure PRIVATE dobby_static dl)
target_link_options(patch_failure PRIVATE -Wl,--wrap=mprotect)
''')
subprocess.run(['cmake','-S',str(source),'-B',str(build),'-DCMAKE_BUILD_TYPE=Debug'],check=True)
subprocess.run(['cmake','--build',str(build),'--target','patch_failure','-j2'],check=True)
subprocess.run([str(build/'patch_failure')],check=True,timeout=30)
print('LSP Dobby: denied write, successful patch and denied restoration PASS')
