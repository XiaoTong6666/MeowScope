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

"""Package pinned Android Clang/LLD and NDK headers; never execute package installers."""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import hashlib
import json
import shutil
import subprocess
import sys
import urllib.request
import zipfile

architectures = {'arm64-v8a': ('aarch64', 'aarch64-linux-android'),
                 'armeabi-v7a': ('arm', 'arm-linux-androideabi'),
                 'x86_64': ('x86_64', 'x86_64-linux-android'),
                 'x86': ('i686', 'i686-linux-android')}
if len(sys.argv) != 4 or sys.argv[3] not in architectures:
    raise SystemExit('Usage: build-native-compiler.py ROOT SDK ' + '|'.join(architectures))
root, sdk = map(Path, sys.argv[1:3])
abi = sys.argv[3]
arch, triple = architectures[abi]
# NDK ARM compiler drivers and x86 unwind libraries use different architecture names.
target = 'armv7a-linux-androideabi' if arch == 'arm' else triple
unwind = 'i386' if arch == 'i686' else arch
work = root / 'build/native-compiler'
pins = json.loads((root / 'scripts/native-compiler/packages.json').read_text())
ndk = sdk / 'ndk/29.0.14206865'
host = ndk / 'toolchains/llvm/prebuilt/linux-x86_64'
work.mkdir(parents=True, exist_ok=True)


def sha256(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest()


def package(record):
    archive = work / 'downloads' / Path(record['file']).name
    archive.parent.mkdir(parents=True, exist_ok=True)
    if not archive.is_file() or sha256(archive) != record['sha256']:
        temporary = archive.with_suffix('.tmp')
        try:
            with urllib.request.urlopen(pins['repository'] + record['file'], timeout=120) as response:
                with temporary.open('wb') as output:
                    shutil.copyfileobj(response, output)
            if sha256(temporary) != record['sha256']:
                raise RuntimeError('Compiler package checksum mismatch: ' + record['package'])
            temporary.replace(archive)
        finally:
            temporary.unlink(missing_ok=True)
    destination = work / 'packages' / record['architecture'] / record['package']
    marker = destination / '.extracted'
    if not marker.is_file() or marker.read_text() != record['sha256']:
        shutil.rmtree(destination, ignore_errors=True)
        destination.mkdir(parents=True)
        subprocess.run(['dpkg-deb', '-x', str(archive), str(destination)], check=True)
        marker.write_text(record['sha256'])
    return destination / 'data/data/com.termux/files/usr'


records = [p for p in pins['packages'] if p['architecture'] == arch]
with ThreadPoolExecutor(max_workers=4) as pool:
    sources = dict(zip((p['architecture'] + '/' + p['package'] for p in records),
                       pool.map(package, records)))

distribution_dir = work / abi
output = distribution_dir / 'jniLibs'
shutil.rmtree(output, ignore_errors=True)
runtime = {}
index = {}
for key, directory in sources.items():
    if not key.startswith(arch + '/'):
        continue
    for folder in ['bin', 'lib']:
        for path in (directory / folder).glob('*'):
            if path.is_file():
                index.setdefault(path.name, path)
chosen = {'clang': index['clang-21'], 'lld': index['lld']}
pending = list(chosen.values())
system = {'libc.so', 'libm.so', 'libdl.so', 'liblog.so', 'libandroid.so'}
while pending:
    path = pending.pop()
    dependencies = subprocess.check_output(['patchelf', '--print-needed', str(path)], text=True).split()
    for name in dependencies:
        if name in chosen or name in system:
            continue
        if name not in index:
            raise RuntimeError('Missing native compiler dependency: ' + name)
        chosen[name] = index[name]
        pending.append(index[name])
names = {name: 'libmeowscope_cc_' + name.removeprefix('lib').replace('.so', '')
         .replace('+', 'x').replace('-', '_').replace('.', '_') + '.so' for name in chosen}
names.update(clang='libmeowscope_clang.so', lld='libmeowscope_lld.so')
directory = output / abi
directory.mkdir(parents=True)
for name, source in chosen.items():
    path = directory / names[name]
    shutil.copyfile(source, path)
    path.chmod(0o755)
    # Private SONAMEs keep compiler libc++/LLVM out of the controller/module's dependencies.
    arguments = ['patchelf', '--page-size', '16384', '--set-rpath', '$ORIGIN',
                 '--set-soname', names[name]]
    for dependency in subprocess.check_output(['patchelf', '--print-needed', str(source)], text=True).split():
        if dependency in names:
            arguments += ['--replace-needed', dependency, names[dependency]]
    subprocess.run(arguments + [str(path)], check=True)
subprocess.run([str(host / 'bin' / (target + '29-clang')), '-std=c17', '-O2', '-Wall', '-Wextra', '-Werror',
                '-fPIE', '-pie', '-Wl,-z,max-page-size=16384',
                str(root / 'script-compiler/src/main/cpp/compiler_process.c'),
                '-o', str(directory / 'libmeowscope_compiler_process.so')], check=True)
runtime[abi] = {p.name: sha256(p) for p in sorted(directory.iterdir())}

assets = distribution_dir / 'assets/compiler'
shutil.rmtree(distribution_dir / 'assets', ignore_errors=True)
assets.mkdir(parents=True)
files = {}


def add_tree(path, prefix):
    for file in sorted(path.rglob('*')):
        if file.is_file():
            files[prefix + '/' + file.relative_to(path).as_posix()] = file


add_tree(host / 'sysroot/usr/include', 'sysroot/usr/include')
add_tree(host / 'lib/clang/21/include', 'clang/include')
files['include/lsp_native_api.h'] = root / 'script-native/src/main/cpp/lsp_native_api.h'
libraries = host / 'sysroot/usr/lib' / triple
for name in ['libc++_static.a', 'libc++abi.a']:
    files['sysroot/usr/lib/' + triple + '/' + name] = libraries / name
files['sysroot/usr/lib/' + triple + '/libunwind.a'] = host / ('lib/clang/21/lib/linux/' + unwind + '/libunwind.a')
for file in sorted((libraries / '29').iterdir()):
    if file.suffix in ['.so', '.o']:
        files['sysroot/usr/lib/' + triple + '/29/' + file.name] = file
files['builtins/' + abi + '.a'] = host / ('lib/clang/21/lib/linux/libclang_rt.builtins-' + arch + '-android.a')
archive = assets / 'native-toolchain.zip'
with zipfile.ZipFile(archive, 'w', zipfile.ZIP_DEFLATED, compresslevel=6) as output_zip:
    for name, path in sorted(files.items()):
        info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_DEFLATED
        output_zip.writestr(info, path.read_bytes())
(assets / 'native-toolchain.zip.sha256').write_text(sha256(archive) + '\n')
notices = assets / 'native-notices'
notices.mkdir()
for name in ['NOTICE', 'NOTICE.toolchain']:
    shutil.copyfile(ndk / name, notices / ('ndk-' + name))
for key, source in sources.items():
    for file in (source / 'share/doc').rglob('*'):
        if file.is_file() and any(part in file.name.lower() for part in ['copyright', 'license', 'copying', 'notice']):
            shutil.copyfile(file, notices / (key.split('/')[1] + '-' + file.name))
for file in (root / 'third_party/notices/native-compiler').iterdir():
    if file.is_file():
        shutil.copyfile(file, notices / file.name)
distribution = {'clang': '21.1.8', 'ndk': '29.0.14206865', 'runtime': runtime,
                'toolchainSha256': sha256(archive),
                'packages': {'repository': pins['repository'], 'packages': records}}
(distribution_dir / 'distribution.json').write_text(json.dumps(distribution, indent=2) + '\n')
print('Android native compiler ready:', ', '.join(runtime), 'headers/libraries:', len(files))
