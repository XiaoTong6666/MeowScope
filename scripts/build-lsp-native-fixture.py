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

from pathlib import Path
import importlib.util, shutil, subprocess, sys
root=Path(sys.argv[1]); sdk=Path(sys.argv[2]); work=root/'build/lsp-native-fixture'
work.mkdir(parents=True,exist_ok=True)
shutil.copytree(root/'samples/lsp-native/src',work/'src',dirs_exist_ok=True)
shutil.copy2(root/'samples/lsp-native/dexlab.config.json',work)
subprocess.run(['node',str(root/'scripts/dexlab-fixture.cjs'),str(root/'third_party/dexlab'),str(work),str(root/'script-api/build/libs/script-api-compiler.jar'),str(sdk)],check=True)
cmake=sdk/'cmake/3.22.1/bin/cmake'; ndk=sdk/'ndk/29.0.14206865'
libraries=[]
for abi in ['x86_64','arm64-v8a']:
    build=work/abi
    subprocess.run([str(cmake),'-S',str(root/'samples/lsp-native/cpp'),'-B',str(build),'-G','Ninja',f'-DCMAKE_MAKE_PROGRAM={sdk}/cmake/3.22.1/bin/ninja',f'-DCMAKE_TOOLCHAIN_FILE={ndk}/build/cmake/android.toolchain.cmake',f'-DANDROID_ABI={abi}','-DANDROID_PLATFORM=android-29','-DANDROID_STL=c++_static',f'-DMEOWSCOPE_ROOT={root}','-DCMAKE_BUILD_TYPE=Release'],check=True)
    subprocess.run([str(cmake),'--build',str(build)],check=True)
    libraries.append((abi,build/'libmeowscope_lsp_fixture.so'))
spec=importlib.util.spec_from_file_location('pack',root/'scripts/pack-native-bundle.py'); module=importlib.util.module_from_spec(spec); spec.loader.exec_module(module)
module.pack(work/'build/lsp-native.dexs',work/'lsp-native.dexs',libraries,['libmeowscope_lsp_fixture.so'])
print('LSP Native bundle:',work/'lsp-native.dexs')
