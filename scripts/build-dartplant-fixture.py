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

"""Package a supplied DartPlant libxposed fixture .so; never builds or vendors DartPlant."""
from pathlib import Path
import argparse, hashlib, importlib.util, json, os, shutil, subprocess

p = argparse.ArgumentParser(description=__doc__)
p.add_argument('library', type=Path)
p.add_argument('--sdk', type=Path, default=Path(os.environ.get('ANDROID_HOME', '/opt/android-sdk')))
a = p.parse_args()
root = Path(__file__).resolve().parent.parent
library = a.library.resolve(strict=True)
if library.name != 'libdartplant.so':
    p.error('Expected DartPlant libxposed fixture libdartplant.so with nativeStatus JNI probe')
work = root / 'build/dartplant-fixture'
work.mkdir(parents=True, exist_ok=True)
shutil.copytree(root / 'samples/dartplant/src', work / 'src', dirs_exist_ok=True)
shutil.copy2(root / 'samples/dartplant/dexlab.config.json', work)
subprocess.run(['node', str(root / 'scripts/dexlab-fixture.cjs'), str(root / 'third_party/dexlab'),
                str(work), str(root / 'script-api/build/libs/script-api-compiler.jar'), str(a.sdk)], check=True)
spec = importlib.util.spec_from_file_location('pack', root / 'scripts/pack-native-bundle.py')
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
module.pack(work / 'build/dartplant-interop.dexs', work / 'dartplant-interop.dexs',
            [('arm64-v8a', library)], ['libdartplant.so'])
(work / 'library-receipt.json').write_text(json.dumps({
    'file': str(library), 'sha256': hashlib.sha256(library.read_bytes()).hexdigest(),
    'size': library.stat().st_size, 'test': 'native_init/JNI probe and optional external Flutter fixture; device reports determine acceptance'
}, indent=2) + '\n')
print(work / 'dartplant-interop.dexs')
