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

"""Build the pinned Android compiler distribution without loading user code."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
from zipfile import ZipFile, ZIP_DEFLATED


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def fresh(path):
    if path.exists():
        shutil.rmtree(path)
    path.mkdir(parents=True)
    return path


def pack_resources(dex, jars, destination, notices=None):
    entries = {}
    for path in [dex, *jars]:
        with ZipFile(path) as jar:
            for name in jar.namelist():
                if name.endswith(('/', '.class', '.SF', '.RSA', '.DSA')) or name.upper() == 'META-INF/MANIFEST.MF':
                    continue
                data = jar.read(name)
                if any(part in name.upper() for part in ('LICENSE', 'NOTICE', 'COPYRIGHT')):
                    entries['META-INF/dependency-notices/' + path.name + '/' + name] = data
                if name.startswith('META-INF/services/') and name in entries:
                    data = b'\n'.join(dict.fromkeys((entries[name] + b'\n' + data).splitlines())) + b'\n'
                elif name in entries:
                    continue
                entries[name] = data
    if notices is not None:
        for path in sorted(notices.rglob('*')):
            if path.is_file():
                entries['META-INF/dependency-notices/' + path.relative_to(notices).as_posix()] = path.read_bytes()
    with ZipFile(destination, 'w', ZIP_DEFLATED) as jar:
        for name, data in sorted(entries.items()):
            jar.writestr(name, data)


def build(root, sdk):
    source = root / 'scripts/kotlin-compiler'
    out = root / 'build/kotlin-compiler'
    out.mkdir(parents=True, exist_ok=True)
    manifest = json.loads((source / 'adapter.json').read_text())
    deps = sorted((out / 'deps').glob('*.jar'))
    version = manifest['kotlinVersion']
    compiler = out / 'deps' / f'kotlin-compiler-embeddable-{version}.jar'
    sources = out / 'inputs' / f'kotlin-compiler-embeddable-{version}-sources.jar'
    trove = out / 'inputs/trove4j-1.0.20200330.jar'
    r8 = out / 'inputs' / ('r8-' + manifest['r8Version'] + '.jar')
    android = sdk / 'platforms/android-35/android.jar'
    lambdas = sdk / 'build-tools/35.0.0/core-lambda-stubs.jar'
    bridge = root / 'script-compiler/src/kotlin/java/io/github/xiaotong6666/meowscope/compiler/KotlinCompilerBridge.java'
    atomic_adapter = root / 'script-compiler/src/kotlinAdapter/java/io/github/xiaotong6666/meowscope/compiler/adapter/AndroidAtomicAdapter.java'
    notices = root / 'third_party/notices/kotlin-compiler'
    for path, key in [(compiler, 'compilerSha256'), (sources, 'sourcesSha256'), (trove, 'troveSha256')]:
        if digest(path) != manifest[key]:
            raise RuntimeError(f'Unreviewed upstream artifact: {path}')
    inputs = {str(p.relative_to(root)) if p.is_relative_to(root) else str(p): digest(p)
              for p in [*deps, sources, trove, r8, android, lambdas, bridge, atomic_adapter, Path(__file__),
                        *sorted(source.iterdir()), *sorted(notices.rglob('*'))]
              if p.is_file()}
    key = hashlib.sha256(json.dumps(inputs, sort_keys=True).encode()).hexdigest()
    cache = out / 'distribution.json'
    prior = json.loads(cache.read_text()) if cache.exists() else {}
    if prior.get('key') == key and all((out / name).is_file() and digest(out / name) == sha
                                      for name, sha in prior.get('outputs', {}).items()) and prior.get('outputs'):
        print('Kotlin compiler distribution is current', flush=True)
        return
    env = {k: v for k, v in os.environ.items() if not k.startswith('KOTLIN_')}

    def run(label, args, cwd=root, timeout=240):
        log = out / (label + '.log')
        with log.open('w') as stream:
            result = subprocess.run([str(a) for a in args], cwd=cwd, env=env, stdout=stream,
                                    stderr=subprocess.STDOUT, timeout=timeout)
        if result.returncode:
            raise RuntimeError(f'{label} failed: {log.read_text()[-12000:]}')
        print(label + ' PASS', flush=True)

    generated = fresh(out / 'generated-sources')
    names = ['org/jetbrains/kotlin/util/PerformanceManager.kt',
             'org/jetbrains/kotlin/kmp/utils/PsiTokenUtils.kt']
    with ZipFile(sources) as jar:
        for name in names:
            path = generated / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(jar.read(name))
    for patch in manifest['patches']:
        run('patch-' + patch, ['patch', '--batch', '--fuzz=0', '-p1', '-i', source / patch], cwd=generated)
    psi = generated / names[1]
    psi.write_text(psi.read_text().replace('import com.intellij.', 'import org.jetbrains.kotlin.com.intellij.'))
    cp = os.pathsep.join(map(str, deps))
    classes = fresh(out / 'adapter-classes')
    run('compile-adapter', ['java', '-Xmx1024m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                            '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-module-name', 'org.jetbrains.kotlin_util',
                            '-classpath', cp, '-Xfriend-paths=' + str(compiler), '-d', classes,
                            *(generated / name for name in names)])
    run('compile-bridge', ['javac', '--release', '17', '-proc:none', '-cp', cp, '-d', classes, bridge])
    tools = fresh(out / 'adapter-tools')
    run('compile-atomic-adapter', ['javac', '--release', '17', '-proc:none', '-cp', cp, '-d', tools, atomic_adapter])
    run('adapt-atomics', ['java', '-cp', str(tools) + os.pathsep + cp,
                          'io.github.xiaotong6666.meowscope.compiler.adapter.AndroidAtomicAdapter',
                          compiler, classes])
    replacements = {p.relative_to(classes).as_posix(): p.read_bytes() for p in classes.rglob('*.class')}
    patched = out / 'kotlin-compiler-android.jar'
    with ZipFile(compiler) as original, ZipFile(patched, 'w', ZIP_DEFLATED) as target:
        for name in original.namelist():
            if name not in replacements:
                target.writestr(name, original.read(name))
        for name, data in replacements.items():
            target.writestr(name, data)
    programs = [patched if dep == compiler else dep for dep in deps] + [trove]
    assets = fresh(out / 'assets/compiler')
    dex = out / 'compiler-dex.zip'
    run('dex-compiler', ['java', '-Xmx1536m', '-cp', r8, 'com.android.tools.r8.D8', '--release', '--min-api', '27',
                         '--lib', android, '--classpath', lambdas, '--output', dex, *programs])
    pack_resources(dex, programs, assets / 'kotlin-compiler.zip', notices)
    shutil.copyfile(out / 'deps' / f'kotlin-stdlib-{version}.jar', assets / 'kotlin-stdlib.jar')
    for path in list(assets.iterdir()):
        path.with_name(path.name + '.sha256').write_text(digest(path) + '\n')
    outputs = [patched, *assets.iterdir()]
    cache.write_text(json.dumps({'key': key, 'inputs': inputs, 'classpath': list(map(str, programs)),
                                'outputs': {str(p.relative_to(out)): digest(p) for p in outputs}}, indent=2) + '\n')


if __name__ == '__main__':
    build(Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve())
