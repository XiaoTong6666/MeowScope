/*
 * Copyright 2026-2027 XiaoTong6666
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

'use strict';
const fs = require('fs'), path = require('path');
const {runSecondaryFixture} = require('./secondary-fixture.cjs');
const {checkedAdb} = require('./adb-test-transport.cjs');
const [root, sdk, serial, cli, mode = 'java'] = process.argv.slice(2);
if (!['java', 'kotlin', 'compiler', 'native', 'native-compiler', 'native-source', 'library'].includes(mode)) throw new Error('Invalid editor test mode');
const report = process.env.MEOWSCOPE_EDITOR_REPORT || serial.replace(/[^A-Za-z0-9_.-]/g,'_');
const reportDirectory = {
  java: 'editor-device', kotlin: 'kotlin-editor-device', compiler: 'compiler-device',
  native: 'native-editor-device', 'native-compiler': 'native-compiler-device', 'native-source': 'native-source-editor-device',
  library: 'script-library-device',
}[mode];
if (!/^[A-Za-z0-9_.-]+$/.test(report)) throw new Error('Invalid report name');

function recovery({instrument}, prefix = 'compiler-') {
  const directory = path.join(root, 'build/reports', reportDirectory);
  fs.mkdirSync(directory, {recursive: true});
  const seed = instrument(prefix + 'recovery-seed');
  fs.writeFileSync(path.join(directory, report + '-controller-death.txt'), seed);
  if (!seed.includes('COMPILER RECOVERY ARMED') || seed.includes('DEPLOYMENT FAIL'))
    throw new Error('Controller recovery did not reach its termination signal');
  const text = instrument(prefix + 'recovery-check');
  if (!text.includes('COMPILER PASS phase=' + prefix + 'recovery-check') || text.includes('FAIL'))
    throw new Error('Controller/compiler recovery failed');
}

function compilerProcesses(environment, nativeCode = false) {
  const phase = nativeCode ? 'compiler-native' : 'compiler-processes';
  const text = environment.instrument(phase, [], 600000);
  if (!text.includes('COMPILER PASS phase=' + phase) || text.includes('FAIL'))
    throw new Error('Compiler process acceptance failed');
  recovery(environment, nativeCode ? 'compiler-native-' : 'compiler-');
}

function installCompiler(run) {
  const abi = run(['shell', 'getprop', 'ro.product.cpu.abi']).trim();
  const flavor = {'arm64-v8a': 'arm64', 'armeabi-v7a': 'arm32', x86_64: 'x64', x86: 'x86'}[abi];
  if (!flavor) throw new Error('Unsupported compiler plugin ABI: ' + abi);
  run(['install', '-r', path.join(root, `native-compiler-plugin/build/outputs/apk/${flavor}/debug/native-compiler-plugin-${flavor}-debug.apk`)]);
}

if (mode === 'compiler' || mode === 'native-compiler' || mode === 'library') {
  // Compiler acceptance needs neither an enabled LSP module nor an injected target.
  const modulePkg = 'io.github.xiaotong6666.meowscope', transcript = [];
  const run = (args, timeout = 180000) => {
    const result = checkedAdb(path.join(sdk, 'platform-tools/adb'), serial, args, {encoding: 'utf8', timeout});
    const text = (result.stdout || '') + (result.stderr || '');
    transcript.push(text); process.stdout.write(text);
    if (result.error || result.status !== 0) throw new Error(result.error?.message || 'adb failed: ' + result.status);
    return text;
  };
  try {
    for (const apk of ['app/build/outputs/apk/debug/app-debug.apk', 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'])
      run(['install', '-r', path.join(root, apk)]);
    const instrument = (phase, extras = [], timeout = 240000) => run(['shell', 'am', 'instrument', '-w', '-e', 'phase', phase,
      ...extras, `${modulePkg}.test/${modulePkg}.control.ControlInstrumentation`], timeout);
    if (mode === 'native-compiler' || mode === 'library') {
      if (mode === 'native-compiler' && !run(['shell', 'pm', 'list', 'packages', `${modulePkg}.compiler`]).includes(`package:${modulePkg}.compiler`)) {
        const text = instrument('compiler-plugin-missing');
        if (!text.includes('COMPILER PASS phase=compiler-plugin-missing') || text.includes('FAIL')) throw new Error('Missing compiler plugin acceptance failed');
      }
      installCompiler(run);
    }
    if (mode === 'library') {
      for (const phase of ['editor-library', 'editor-library-reconnect']) {
        const text = instrument(phase);
        if (!text.includes('EDITOR PASS phase=' + phase) || text.includes('FAIL'))
          throw new Error('Script library management acceptance failed: ' + phase);
        if (phase === 'editor-library') run(['shell', 'am', 'force-stop', modulePkg]);
      }
    } else compilerProcesses({run, instrument, modulePkg}, mode === 'native-compiler');
  } catch (failure) { transcript.push(String(failure)); console.error(failure.message); process.exitCode = 1; }
  finally {
    const directory = path.join(root, 'build/reports', reportDirectory);
    fs.mkdirSync(directory, {recursive: true});
    fs.writeFileSync(path.join(directory, report + '.txt'), transcript.join('\n'));
  }
} else runSecondaryFixture(
  {root, sdk, serial, cli, report, reportDirectory},
  checkedAdb,
  ({run, instrument, modulePkg, target}) => {
    if (mode === 'native-source') installCompiler(run);
    if (mode === 'native' || mode === 'native-source') {
      const phases = mode === 'native' ? ['editor-native', 'editor-kotlin-native'] : ['editor-c-source', 'editor-cpp-source'];
      for (const phase of phases) {
        // Some OEMs block a cold test APK from being started by another app. Shell starts only
        // our document fixtures; both providers must still reject access from the shell UID.
        for (const document of mode === 'native' ? ['native-document/invalid/libbroken.so', 'idle-document/native'] : []) {
          const denied = run(['shell', 'content', 'query', '--uri', `content://${modulePkg}.test.${document}`]);
          if (!denied.includes('SecurityException: Controller only'))
            throw new Error('Document provider fixture authorization did not reject shell');
        }
        run(['shell', 'am', 'force-stop', target]);
        run(['shell', 'am', 'start', '-W', '-n', `${target}/.SecondaryActivity`]);
        const text = instrument(phase, [], 300000);
        if (!text.includes('EDITOR PASS phase=' + phase) || text.includes('FAIL')) throw new Error(phase + ' failed');
      }
      return;
    }
    const prefix = mode === 'kotlin' ? 'editor-kotlin-' : 'editor-';
    for (const phase of [prefix + 'seed', prefix + 'reconnect']) {
      const text = instrument(phase);
      if (!text.includes('EDITOR PASS phase=' + phase) || text.includes('FAIL')) throw new Error(phase + ' failed');
      if (phase === prefix + 'seed') run(['shell','am','force-stop',modulePkg]);
    }
    if (mode === 'kotlin') compilerProcesses({run, instrument, modulePkg});
  }
);
