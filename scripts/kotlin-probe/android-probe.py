#!/usr/bin/env python3
"""Pinned source adapter: compile Kotlin, dex the result and execute it entirely on Android."""
import hashlib
import json
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import sys
import time
import uuid
from zipfile import ZipFile, ZIP_DEFLATED


root, sdk, serials_arg = sys.argv[1:]
root, sdk = Path(root), Path(sdk)
serials = serials_arg.split(',')
assert all(serials) and len(set(serials)) == len(serials), 'Expected distinct device serials'
source = root / 'scripts/kotlin-probe/android'
out = root / 'build/kotlin-android-probe'
out.mkdir(parents=True, exist_ok=True)
base = root / 'build/kotlin-probe'
manifest = json.loads((source / 'adapter.json').read_text())
deps = sorted((base / 'deps').glob('*.jar'))
version = manifest['kotlinVersion']
compiler = base / 'deps' / f'kotlin-compiler-embeddable-{version}.jar'
sources = out / 'inputs' / f'kotlin-compiler-embeddable-{version}-sources.jar'
trove = out / 'inputs/trove4j-1.0.20200330.jar'
r8 = out / 'inputs' / ('r8-' + manifest['r8Version'] + '.jar')
android = sdk / 'platforms/android-35/android.jar'
lambda_stubs = sdk / 'build-tools/35.0.0/core-lambda-stubs.jar'
api = root / 'script-api/build/libs/script-api-compiler.jar'
stdlib = base / 'deps' / f'kotlin-stdlib-{version}.jar'
env = {k: v for k, v in os.environ.items() if not k.startswith('KOTLIN_')}
report = {'adapter': manifest, 'serials': serials, 'deviceHeapMiB': 512,
          'commands': {}, 'devices': {}, 'success': False}


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def save():
    (out / 'report.json').write_text(json.dumps(report, indent=2) + '\n')


def run(label, args, timeout=90, cwd=root):
    started = time.monotonic()
    with (out / (label + '.txt')).open('w') as log:
        try:
            process = subprocess.run([str(a) for a in args], stdout=log, stderr=subprocess.STDOUT,
                                     env=env, cwd=cwd, timeout=timeout)
            code = process.returncode
        except subprocess.TimeoutExpired:
            code = 'timeout'
    report['commands'][label] = {'exit': code, 'seconds': round(time.monotonic() - started, 3)}
    save()
    print(label, report['commands'][label], flush=True)
    return code


def require(label, args, timeout=90, cwd=root):
    code = run(label, args, timeout, cwd)
    if code != 0:
        raise RuntimeError(f'{label} failed ({code}); see {out / (label + ".txt")}')


def fresh(path):
    if path.exists():
        shutil.rmtree(path)
    path.mkdir(parents=True)
    return path


def make_jar(directory, path):
    with ZipFile(path, 'w', ZIP_DEFLATED) as jar:
        for entry in sorted(directory.rglob('*')):
            if entry.is_file():
                jar.write(entry, entry.relative_to(directory).as_posix())


def pack_resources(dex, jars, destination):
    entries = {}
    for path in [dex, *jars]:
        with ZipFile(path) as jar:
            for name in jar.namelist():
                if (name.endswith(('/', '.class', '.SF', '.RSA', '.DSA'))
                        or name.upper() == 'META-INF/MANIFEST.MF'):
                    continue
                data = jar.read(name)
                if name.startswith('META-INF/services/') and name in entries:
                    data = b'\n'.join(dict.fromkeys((entries[name] + b'\n' + data).splitlines())) + b'\n'
                elif name in entries:
                    continue
                entries[name] = data
    with ZipFile(destination, 'w', ZIP_DEFLATED) as jar:
        for name, data in sorted(entries.items()):
            jar.writestr(name, data)


def tokens(label):
    result = dict(line[6:].split(':') for line in (out / (label + '.txt')).read_text().splitlines()
                  if line.startswith('TOKEN='))
    assert len(result) == manifest['tokenCount'], f'Incomplete token map: {label}'
    return result


for path, key in [(compiler, 'compilerSha256'), (sources, 'sourcesSha256'), (trove, 'troveSha256')]:
    assert digest(path) == manifest[key], f'Unreviewed upstream artifact: {path}'
report['inputs'] = {p.name: digest(p) for p in [*deps, sources, trove, r8, android, api, lambda_stubs]}
report['adapterInputs'] = {p.name: digest(p) for p in sorted(source.iterdir()) if p.is_file()}
report['adapterInputs']['android-probe.py'] = digest(Path(__file__))
report['adapterInputs']['PerfSwitchProbe.java'] = digest(root / 'scripts/kotlin-probe/PerfSwitchProbe.java')
save()

generated = fresh(out / 'generated-sources')
source_paths = ['org/jetbrains/kotlin/util/PerformanceManager.kt',
                'org/jetbrains/kotlin/kmp/utils/PsiTokenUtils.kt']
with ZipFile(sources) as jar:
    for name in source_paths:
        path = generated / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(jar.read(name))
for patch in manifest['patches']:
    require('patch-' + patch, ['patch', '--batch', '--fuzz=0', '-p1', '-i', source / patch], cwd=generated)
# The published sources use IntelliJ's original package; the embeddable binary relocates it.
psi = generated / source_paths[1]
psi.write_text(psi.read_text().replace('import com.intellij.', 'import org.jetbrains.kotlin.com.intellij.'))
cp = os.pathsep.join(map(str, deps))
patch_classes = fresh(out / 'patch-classes')
require('compile-adapter', ['java', '-Xmx1024m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                           '-no-stdlib', '-no-reflect', '-jvm-target', '17',
                           '-module-name', 'org.jetbrains.kotlin_util', '-classpath', cp,
                           '-Xfriend-paths=' + str(compiler), '-d', patch_classes,
                           *(generated / name for name in source_paths)])
replacements = {p.relative_to(patch_classes).as_posix(): p.read_bytes()
                for p in patch_classes.rglob('*.class')}
patched = out / 'kotlin-compiler-android.jar'
with ZipFile(compiler) as original, ZipFile(patched, 'w', ZIP_DEFLATED) as target:
    for name in original.namelist():
        if name not in replacements:
            target.writestr(name, original.read(name))
    for name, data in replacements.items():
        target.writestr(name, data)
report['replacedClasses'] = sorted(replacements)
adapted_deps = [patched if dep == compiler else dep for dep in deps] + [trove]
adapted_cp = os.pathsep.join(map(str, adapted_deps))

probe_classes = fresh(out / 'probe-classes')
require('compile-probes', ['javac', '--release', '17', '-proc:none', '-cp', cp, '-d', probe_classes,
                           root / 'scripts/kotlin-probe/PerfSwitchProbe.java', source / 'TokenMapProbe.java'])
probe = out / 'probe.jar'
make_jar(probe_classes, probe)
execution_classes = fresh(out / 'execution-classes')
require('compile-execution-probe', ['javac', '--release', '17', '-proc:none',
                                   '-cp', f'{api}{os.pathsep}{android}', '-d', execution_classes,
                                   source / 'ScriptExecutionProbe.java'])
execution_probe = out / 'execution-probe.jar'
make_jar(execution_classes, execution_probe)
require('host-original-tokens', ['java', '-Xmx512m', '-cp', f'{probe}{os.pathsep}{cp}', 'probe.TokenMapProbe'])
baseline_tokens = tokens('host-original-tokens')
require('host-adapted-tokens', ['java', '-Xmx512m', '-cp', f'{probe}{os.pathsep}{adapted_cp}', 'probe.TokenMapProbe'])
assert tokens('host-adapted-tokens') == baseline_tokens


def compiler_args(home, libraries, output, files):
    return ['-kotlin-home', str(home), '-Xallow-pre-17-runtime-jdk', '-no-jdk', '-no-stdlib',
            '-no-reflect', '-jvm-target', '17', '-classpath', ':'.join(map(str, libraries)),
            '-d', str(output), *map(str, files)]


host_classes = fresh(out / 'host-classes')
require('host-adapted-compile', ['java', '-Xmx1024m', '-cp', f'{probe}{os.pathsep}{adapted_cp}',
                                'probe.PerfSwitchProbe', 'off',
                                *compiler_args(out, [android, api, stdlib], host_classes,
                                               [source / 'Main.kt', source / 'Features.kt'])])
assert (host_classes / 'scripts/Main.class').is_file()
assert 'PROBE_EXIT=OK' in (out / 'host-adapted-compile.txt').read_text()

# A content-addressed build cache avoids repeatedly dexing ~60 MB of compiler classes.
build_key = hashlib.sha256(json.dumps([report['inputs'], report['adapterInputs']], sort_keys=True).encode()).hexdigest()
cache = out / 'dex-cache.json'
prior = json.loads(cache.read_text()) if cache.exists() else {}
compiler_art, runtime_art = out / 'compiler-art.zip', out / 'runtime-art.zip'
artifacts = [compiler_art, runtime_art]
reuse = (prior.get('key') == build_key and all(p.exists() and prior.get(p.name) == digest(p) for p in artifacts))
if not reuse:
    for name, programs, target in [('compiler', [probe, *adapted_deps], compiler_art),
                                    ('runtime', [r8, execution_probe, api, stdlib], runtime_art)]:
        dex = out / (name + '-dex.zip')
        require('dex-' + name, ['java', '-Xmx1536m', '-cp', r8, 'com.android.tools.r8.D8',
                                '--release', '--min-api', '27', '--lib', android, '--classpath', lambda_stubs,
                                '--output', dex, *programs], 180)
        pack_resources(dex, programs, target)
    cache.write_text(json.dumps({'key': build_key, **{p.name: digest(p) for p in artifacts}}, indent=2) + '\n')
report['dexCacheReused'] = reuse
report['artifacts'] = {p.name: {'sha256': digest(p), 'bytes': p.stat().st_size} for p in artifacts}
negative = out / 'Invalid.kt'
negative.write_text('package scripts\nfun invalid(): Int = "type mismatch"\n')

for serial in serials:
    tag = ''.join(c if c.isalnum() or c in '._-' else '_' for c in serial)
    adb = [sdk / 'platform-tools/adb', '-s', serial]
    remote = '/data/local/tmp/meowscope-kotlin-adapter-' + uuid.uuid4().hex[:12]
    device = report['devices'][serial] = {'success': False}

    def shell(label, args, timeout=90):
        return run(tag + '-' + label, [*adb, 'shell', shlex.join(map(str, args))], timeout)

    def vm(label, classpath, main, args=()):
        return shell(label, ['timeout', '-s', 'KILL', '120', 'env', '-u', 'KOTLIN_REPORT_PERF',
                             'dalvikvm', '-Xmx512m', '-cp', classpath, main, *args], 135)

    assert shell('mkdir', ['mkdir', '-p', remote + '/out', remote + '/invalid']) == 0
    try:
        for name, prop in [('sdk', 'ro.build.version.sdk'), ('abi', 'ro.product.cpu.abi')]:
            assert shell(name, ['getprop', prop]) == 0
            device[name] = (out / (tag + '-' + name + '.txt')).read_text().strip()
        files = [('compiler.zip', compiler_art), ('runtime.zip', runtime_art), ('android.jar', android),
                 ('script-api.jar', api), ('kotlin-stdlib.jar', stdlib), ('core-lambda-stubs.jar', lambda_stubs),
                 ('Main.kt', source / 'Main.kt'), ('Features.kt', source / 'Features.kt'), ('Invalid.kt', negative)]
        for name, file in files:
            require(tag + '-push-' + name, [*adb, 'push', file, remote + '/' + name])
        compiler_cp = remote + '/compiler.zip'
        assert vm('tokens', compiler_cp, 'probe.TokenMapProbe') == 0
        assert tokens(tag + '-tokens') == baseline_tokens, 'Android token map differs from the unmodified host'
        device['tokensMatchUnmodifiedJvm'] = True
        libraries = [remote + '/' + name for name in ['android.jar', 'script-api.jar', 'kotlin-stdlib.jar']]
        options = compiler_args(remote, libraries, remote + '/out', [remote + '/Main.kt', remote + '/Features.kt'])
        assert vm('compile', compiler_cp, 'probe.PerfSwitchProbe', ['off', *options]) == 0
        assert 'PROBE_EXIT=OK' in (out / (tag + '-compile.txt')).read_text()
        assert shell('class-exists', ['test', '-f', remote + '/out/scripts/Main.class']) == 0
        device['compiledOnDevice'] = True
        options = compiler_args(remote, libraries, remote + '/invalid', [remote + '/Invalid.kt'])
        assert vm('invalid', compiler_cp, 'probe.PerfSwitchProbe', ['off', *options]) == 1
        diagnostic = (out / (tag + '-invalid.txt')).read_text()
        assert 'PROBE_EXIT=COMPILATION_ERROR' in diagnostic and 'Invalid.kt:2:' in diagnostic
        assert shell('invalid-files', ['find', remote + '/invalid', '-name', '*.class']) == 0
        assert not (out / (tag + '-invalid-files.txt')).read_text().strip()
        device['typeErrorRejected'] = True
        # Pull the actual device output to enumerate the class files and retain evidence.
        pulled = fresh(out / (tag + '-classes'))
        require(tag + '-pull-classes', [*adb, 'pull', remote + '/out/.', pulled])
        produced = sorted(pulled.rglob('*.class'))
        assert produced and (pulled / 'scripts/Main.class').is_file()
        device['classHashes'] = {p.relative_to(pulled).as_posix(): digest(p) for p in produced}
        args = ['--release', '--min-api', '27', '--lib', remote + '/android.jar',
                '--classpath', remote + '/script-api.jar', '--classpath', remote + '/kotlin-stdlib.jar',
                '--classpath', remote + '/core-lambda-stubs.jar', '--output', remote + '/script.zip',
                *(remote + '/out/' + p.relative_to(pulled).as_posix() for p in produced)]
        assert vm('d8', remote + '/runtime.zip', 'com.android.tools.r8.D8', args) == 0
        require(tag + '-pull-dex', [*adb, 'pull', remote + '/script.zip', out / (tag + '-script.zip')])
        with ZipFile(out / (tag + '-script.zip')) as dex:
            assert 'classes.dex' in dex.namelist()
            assert dex.read('classes.dex').startswith(b'dex\n')
        device['dexedOnDevice'] = True
        # app_process registers framework JNI, needed by the fixture's android.os.Build access.
        # Plain dalvikvm is sufficient for compilation and D8, but is not a framework application runtime.
        assert shell('execute', ['timeout', '-s', 'KILL', '120', 'env',
                                  'CLASSPATH=' + remote + '/runtime.zip:' + remote + '/script.zip',
                                  'app_process', '-Xmx512m', '/system/bin', 'probe.ScriptExecutionProbe'], 135) == 0
        assert 'SCRIPT_EXECUTION=OK' in (out / (tag + '-execute.txt')).read_text()
        device['executedOnDevice'] = True
        device['success'] = True
    finally:
        device['temporaryDirectoryRemoved'] = shell('cleanup', ['rm', '-rf', remote]) == 0
        save()
        assert device['temporaryDirectoryRemoved']

report['success'] = all(device['success'] for device in report['devices'].values())
save()
print(json.dumps({'success': report['success'], 'devices': report['devices']}, indent=2), flush=True)
