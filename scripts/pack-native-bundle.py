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

"""Attach prebuilt ELF libraries to a DEXLab v2 bundle. No native compiler or Hook engine is added."""
import argparse, hashlib, json, zipfile
from pathlib import Path

def pack(source, output, libraries, entries):
    with zipfile.ZipFile(source) as archive:
        content = {i.filename: archive.read(i) for i in archive.infolist()}
    config = json.loads(content['config.json'])
    if 'signer' in config or 'signature.bin' in content:
        raise ValueError('Repack the unsigned inputs, then sign the final manifest')
    if 'nativeFiles' in config:
        raise ValueError('Input already has native libraries')
    descriptors = []
    for abi, file in libraries:
        file = Path(file)
        if abi not in ('arm64-v8a', 'armeabi-v7a', 'x86_64', 'x86') or not file.name.startswith('lib') or not file.name.endswith('.so'):
            raise ValueError('Expected ABI and libNAME.so')
        name = f'lib/{abi}/{file.name}'
        if name in content:
            raise ValueError('Duplicate native library')
        data = file.read_bytes()
        content[name] = data
        descriptors.append({'file':name,'size':len(data),'sha256':hashlib.sha256(data).hexdigest()})
    manifest = ('\n'.join(entries)+'\n').encode('ascii')
    config['nativeFiles'] = descriptors
    config['nativeInitSha256'] = hashlib.sha256(manifest).hexdigest()
    content['META-INF/xposed/native_init.list'] = manifest
    content['config.json'] = json.dumps(config,ensure_ascii=False,separators=(',',':')).encode()
    Path(output).parent.mkdir(parents=True,exist_ok=True)
    with zipfile.ZipFile(output,'w',zipfile.ZIP_DEFLATED) as archive:
        for name,data in content.items(): archive.writestr(name,data)

if __name__ == '__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('input'); p.add_argument('output')
    p.add_argument('--library',action='append',required=True,metavar='ABI=PATH')
    p.add_argument('--entry',action='append',required=True,metavar='libNAME.so')
    a=p.parse_args()
    pack(a.input,a.output,[item.split('=',1) for item in a.library],a.entry)
