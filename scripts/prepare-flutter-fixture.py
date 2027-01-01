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

"""Give the user-owned external DartPlant fixture its own meowscope test package, preserving DEX/ELF bytes."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import xml.etree.ElementTree as ET
from zipfile import ZipFile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('apk', type=Path)
parser.add_argument('--deferred-apk', type=Path, help='Matching deferred feature APK; re-sign both splits together')
parser.add_argument('--output-dir', type=Path, help='Keep each exact fixture build in its own directory')
parser.add_argument('--sdk', type=Path, default=Path(os.environ.get('ANDROID_HOME', '/opt/android-sdk')))
parser.add_argument('--keystore', type=Path, default=Path.home() / '.android/debug.keystore')
args = parser.parse_args()
source = args.apk.resolve(strict=True)
root = Path(__file__).resolve().parent.parent
output = (args.output_dir or root / 'build/flutter-interop').resolve()
output.mkdir(parents=True, exist_ok=True)
destination = output / 'external-flutter-isolated.apk'
if source == destination:
    parser.error('Input must be the original external fixture APK')
build_tools = args.sdk / 'build-tools/35.0.0'
android = 'http://schemas.android.com/apk/res/android'
original_package = 'dev.dartplant.dartplant_fixture'
isolated_package = original_package + '.meowscope'

def run(command):
    subprocess.run([str(part) for part in command], check=True)


def rename_split_manifest(data):
    """Change one binary XML string without re-encoding feature resource references."""
    if len(data) < 8 or struct.unpack_from('<HHI', data) != (3, 8, len(data)):
        raise ValueError('Expected Android binary XML manifest')
    offset = 8
    while offset + 8 <= len(data):
        kind, header, size = struct.unpack_from('<HHI', data, offset)
        if size < header or header < 8 or offset + size > len(data):
            raise ValueError('Invalid manifest chunk')
        if kind != 1:
            offset += size
            continue
        if header != 28:
            raise ValueError('Unsupported manifest string pool header')
        count, styles, flags, strings_start, styles_start = struct.unpack_from('<IIIII', data, offset + 8)
        if styles or styles_start or flags & ~0x100 or strings_start < header + 4 * count or strings_start > size:
            raise ValueError('Expected an unsorted, unstyled manifest string pool')

        def encode(value):
            # Both fixture package names are short ASCII strings.
            if not value.isascii() or len(value) >= 128:
                raise ValueError('Unsupported fixture package name')
            if flags & 0x100:
                return bytes([len(value), len(value)]) + value.encode('ascii') + b'\0'
            return struct.pack('<H', len(value)) + value.encode('utf-16le') + b'\0\0'

        chunk = bytearray(data[offset:offset + size])
        positions = [struct.unpack_from('<I', chunk, header + 4 * i)[0] for i in range(count)]
        before, after = encode(original_package), encode(isolated_package)
        matches = {pos for pos in positions if chunk[strings_start + pos:strings_start + pos + len(before)] == before}
        if len(matches) != 1:
            raise ValueError('Expected exactly one fixture package string in split manifest')
        position = matches.pop()
        start = strings_start + position
        chunk[start:start + len(before)] = after
        delta = len(after) - len(before)
        for i, pos in enumerate(positions):
            if position < pos < position + len(before):
                raise ValueError('Overlapping manifest strings')
            struct.pack_into('<I', chunk, header + 4 * i, pos + (delta if pos > position else 0))
        chunk.extend(b'\0' * (-len(chunk) % 4))
        struct.pack_into('<I', chunk, 4, len(chunk))
        result = bytearray(data[:offset] + chunk + data[offset + size:])
        struct.pack_into('<I', result, 4, len(result))
        return result
    raise ValueError('Manifest string pool missing')


def signature_entry(name):
    upper = name.upper()
    return upper == 'META-INF/MANIFEST.MF' or (upper.startswith('META-INF/') and upper.endswith(('.SF', '.RSA', '.DSA', '.EC')))


def isolate(source, destination, feature=False):
    if source == destination:
        parser.error('Input must be the original external fixture APK')
    with tempfile.TemporaryDirectory(prefix='flutter-isolate-', dir=output) as scratch:
        scratch = Path(scratch)
        unsigned, aligned = scratch / 'unsigned.apk', scratch / 'aligned.apk'
        if feature:
            # apktool 2.7 rejects zero-package resource tables and converts unresolved
            # dist:title references to strings. Keep the split's resources verbatim.
            with ZipFile(source) as archive, ZipFile(unsigned, 'w') as output_zip:
                for item in archive.infolist():
                    if signature_entry(item.filename):
                        continue
                    value = archive.read(item)
                    if item.filename == 'AndroidManifest.xml':
                        value = rename_split_manifest(value)
                    output_zip.writestr(item, value)
        else:
            decoded = scratch / 'decoded'
            run(['apktool', 'd', '-s', '-o', decoded, source])
            manifest = decoded / 'AndroidManifest.xml'
            ET.register_namespace('android', android)
            tree = ET.parse(manifest)
            node = tree.getroot()
            if node.get('package') != original_package:
                parser.error('Expected the DartPlant external fixture package')
            node.set('package', isolated_package)
            for item in node.iter():
                for attr in (['name'] if item.tag in ('permission', 'uses-permission') else []) + ['authorities']:
                    key = '{' + android + '}' + attr
                    value = item.get(key, '')
                    if value.startswith(original_package + '.'):
                        item.set(key, isolated_package + value[len(original_package):])
                if item.tag in ('application', 'activity', 'service', 'receiver', 'provider'):
                    key = '{' + android + '}name'
                    value = item.get(key, '')
                    if value.startswith('.'):
                        item.set(key, original_package + value)
            tree.write(manifest, encoding='utf-8', xml_declaration=True)
            run(['apktool', 'b', '--use-aapt2', '-a', build_tools / 'aapt2', '-o', unsigned, decoded])
        run([build_tools / 'zipalign', '-P', '16', '-f', '4', unsigned, aligned])
        # Only the standard local Android debug keystore is supported by this fixture helper.
        run([build_tools / 'apksigner', 'sign', '--ks', args.keystore, '--ks-key-alias', 'androiddebugkey',
             '--ks-pass', 'pass:android', '--key-pass', 'pass:android', '--out', destination, aligned])
        run([build_tools / 'apksigner', 'verify', destination])

    preserved = {}
    with ZipFile(source) as before, ZipFile(destination) as after:
        if feature:
            entries = {name for name in before.namelist() if not signature_entry(name)}
            if entries != {name for name in after.namelist() if not signature_entry(name)}:
                raise RuntimeError('Feature entries changed')
            for name in entries - {'AndroidManifest.xml'}:
                if before.read(name) != after.read(name):
                    raise RuntimeError('Feature entry changed: ' + name)
        code_names = {name for name in before.namelist() if name.endswith(('.dex', '.so'))}
        if code_names != {name for name in after.namelist() if name.endswith(('.dex', '.so'))}:
            raise RuntimeError('Code entries changed while isolating fixture')
        for name in sorted(code_names):
            data = before.read(name)
            if data != after.read(name):
                raise RuntimeError('Code changed while isolating fixture: ' + name)
            if name.endswith('.so') and after.getinfo(name).compress_type != before.getinfo(name).compress_type:
                raise RuntimeError('Native library compression changed: ' + name)
            preserved[name] = hashlib.sha256(data).hexdigest()
    if feature:
        def manifest_dump(apk):
            return subprocess.check_output([str(build_tools / 'aapt2'), 'dump', 'xmltree', str(apk), '--file', 'AndroidManifest.xml'], text=True)
        if manifest_dump(destination) != manifest_dump(source).replace(original_package, isolated_package):
            raise RuntimeError('Feature manifest changed beyond its package name')
    return {'input': str(source), 'inputSha256': hashlib.sha256(source.read_bytes()).hexdigest(),
            'output': str(destination), 'sha256': hashlib.sha256(destination.read_bytes()).hexdigest(),
            'package': isolated_package, 'preservedCode': preserved,
            'changes': 'manifest package string and debug signature; other feature entries unchanged' if feature else
                       'manifest package/permission/provider authority and build metadata, resource re-encoding, debug signature; DEX and ELF unchanged'}

receipt = isolate(source, destination)
if args.deferred_apk:
    receipt['deferred'] = isolate(args.deferred_apk.resolve(strict=True), output / 'deferred-flutter-isolated.apk', feature=True)
(output / 'isolation-receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(destination)
