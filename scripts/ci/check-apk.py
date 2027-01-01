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

"""Check the release distribution boundary before publishing an APK."""
from pathlib import Path
import os
import re
import subprocess
import sys
import zipfile

apk, component, version = sys.argv[1:]
sdk = Path(os.environ.get('ANDROID_HOME', '/opt/android-sdk'))
badging = subprocess.check_output([str(sdk / 'build-tools/37.0.0/aapt2'), 'dump', 'badging', apk], text=True)
package = 'io.github.xiaotong6666.meowscope' + ('' if component == 'app' else '.compiler')
assert f"name='{package}'" in badging, 'Unexpected package'
assert f"versionCode='{version}'" in badging and f"versionName='1.{version}'" in badging, 'Incorrect Git version'
assert 'application-debuggable' not in badging, 'Release must not be debuggable'
with zipfile.ZipFile(apk) as archive:
    names = archive.namelist()
    native = [name for name in names if name.startswith('lib/')]
    toolchain = 'assets/compiler/native-toolchain.zip'
    if component == 'app':
        assert toolchain not in names, 'Main APK contains native compiler headers'
        assert not any('libmeowscope_clang' in n or 'libmeowscope_lld' in n or
                       'libmeowscope_cc_' in n or 'libmeowscope_compiler_process' in n for n in native), 'Main APK contains native compiler binaries'
        assert not any(name.endswith('.dexs') for name in names), 'Release contains fixture payloads'
    else:
        assert not any(re.fullmatch(r'classes\d*\.dex', n) for n in names), 'Compiler plugin must be code-free'
        assert toolchain in names, 'Missing compiler headers'
        assert {name.split('/')[1] for name in native} == {component}, 'Unexpected plugin ABI'
        for name in ('clang', 'lld', 'compiler_process'):
            assert f'lib/{component}/libmeowscope_{name}.so' in names, 'Missing compiler executable'
print(f'{component}: version 1.{version}, {Path(apk).stat().st_size / 1024 / 1024:.1f} MiB')
