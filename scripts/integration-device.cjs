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
const {checkedAdb} = require('./adb-test-transport.cjs');
const fs = require('fs'), path = require('path');
const [root, sdk, serial, phase = 'startup'] = process.argv.slice(2);
if (!['flutter','module-lifecycle','lsp-api','dartplant','syscall','syscall-rejection','startup','observation','observation-rejection','recovery','recovery-death','multiprocess','isolated','process-rejection','zygote-child'].includes(phase)) throw new Error('Invalid phase');
const verdict = {
  'module-lifecycle':'LIFECYCLE',
  'flutter':'FLUTTER',
  'lsp-api':'LSP API', 'dartplant':'DARTPLANT', 'syscall':'SYSCALL', 'syscall-rejection':'SYSCALL REJECTION',
  'startup':'STARTUP', 'observation':'OBSERVATION', 'observation-rejection':'OBSERVATION REJECTION',
  'multiprocess':'MULTIPROCESS', 'isolated':'ISOLATED', 'process-rejection':'PROCESS REJECTION',
  'zygote-child':'ZYGOTE CHILD', 'recovery':'RECOVERY', 'recovery-death':'RECOVERY DEATH'
}[phase];
const flutterPhase = phase === 'flutter';
const nativePhase = phase === 'lsp-api' || phase === 'dartplant' || flutterPhase;
const modulePkg = 'io.github.xiaotong6666.meowscope', target = flutterPhase ? 'dev.dartplant.dartplant_fixture.meowscope' : modulePkg + (nativePhase ? '.testtarget' : '.secondary');
if (flutterPhase && !process.env.MEOWSCOPE_FLUTTER_APK) throw new Error('Set MEOWSCOPE_FLUTTER_APK to the external ARM64 Flutter fixture');
const report = process.env.MEOWSCOPE_INTEGRATION_REPORT || serial.replace(/[^A-Za-z0-9_.-]/g, '_');
if (!/^[A-Za-z0-9_.-]+$/.test(report)) throw new Error('Invalid report name');
const transcript = [];
let originalScope, added = false, recoveryPrepared = false;
function run(args, timeout = 60000) {
  const r = checkedAdb(path.join(sdk, 'platform-tools/adb'), serial, args, {encoding:'utf8', timeout});
  const out = (r.stdout || '') + (r.stderr || '');
  transcript.push(out); process.stdout.write(out);
  if (r.error || r.status !== 0) throw new Error(r.error?.message || 'adb failed ' + r.status);
  return out;
}
function instrument(phase, extra = [], timeout = 45000) {
  return run(['shell','am','instrument','-w','-e','phase',phase,...extra,
    `${modulePkg}.test/${modulePkg}.control.ControlInstrumentation`], timeout);
}
function scope() {
  const out = instrument('editor-scope-info');
  const match = out.match(/EDITOR SCOPE (\{[^\r\n]+\})/);
  if (!match || out.includes('FAIL')) throw new Error('Missing scope snapshot');
  const info = JSON.parse(match[1]);
  if (info.api < 102 || !Array.isArray(info.scope)) throw new Error('Unsupported framework');
  return info.scope;
}
try {
  for (const apk of ['app/build/outputs/apk/debug/app-debug.apk',
    'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'])
    run(['install','-r',path.isAbsolute(apk) ? apk : path.join(root,apk)],120000);
  if (flutterPhase) {
    const apks = [path.resolve(process.env.MEOWSCOPE_FLUTTER_APK)];
    if (process.env.MEOWSCOPE_FLUTTER_DEFERRED_APK) apks.push(path.resolve(process.env.MEOWSCOPE_FLUTTER_DEFERRED_APK));
    run([apks.length > 1 ? 'install-multiple' : 'install','-r',...apks],120000);
  } else {
    run(['install','-r',path.join(root, nativePhase ? 'test-target/build/outputs/apk/debug/test-target-debug.apk' : 'test-secondary/build/outputs/apk/debug/test-secondary-debug.apk')],120000);
  }
  if (phase === 'dartplant' || flutterPhase) {
    const bundle = process.env.MEOWSCOPE_DARTPLANT_BUNDLE;
    if (!bundle) throw new Error('Set MEOWSCOPE_DARTPLANT_BUNDLE to the prebuilt .dexs');
    run(['push', path.resolve(bundle), '/data/local/tmp/meowscope-dartplant.dexs']);
  }
  originalScope = scope();
  const prune = process.env.MEOWSCOPE_UPLOAD_PRUNE || 'unused';
  const cleanup = instrument('startup-cleanup', ['-e','artifacts',prune]);
  if (!cleanup.includes('INTEGRATION STARTUP UPLOAD CLEANUP PASS') || cleanup.includes('FAIL')) throw new Error('Fixture upload cleanup failed');
  if (!originalScope.includes(target)) {
    added = true;
    const out = instrument('scopeSetup', ['-e','scopePackage',target]);
    if (!out.includes('DEPLOYMENT PASS phase=scopeSetup') || !scope().includes(target)) throw new Error('Scope was not granted');
  }
  if (phase !== 'startup') {
    run(['shell','am','force-stop',target]);
    const activity = flutterPhase ? 'dev.dartplant.dartplant_fixture.MainActivity' : `${target}.${nativePhase ? 'MainActivity' : 'SecondaryActivity'}`;
    run(['shell','am','start','-W','-n',`${target}/${activity}`]);
  }
  if (phase === 'observation') {
    // Some OEMs prevent a freshly installed test package from being cold-started by another APK.
    // Shell may start our exported fixture, but must still fail its controller-only data check.
    const denied = run(['shell','content','call','--uri',`content://${modulePkg}.test.export/timeline`,'--method','reset']);
    if (!denied.includes('SecurityException: Controller only')) throw new Error('Export provider fixture authorization did not reject shell');
  }
  if (phase.startsWith('recovery')) {
    recoveryPrepared = true;
    const prepared = instrument('recovery-prepare', [], 180000);
    if (!/INTEGRATION RECOVERY PREPARED pid=\d+ checks=\d+/.test(prepared) || prepared.includes('FAIL')) throw new Error('Recovery fixture preparation failed');
    run(['shell','am','force-stop',modulePkg]);
    if (phase === 'recovery-death') run(['shell','am','force-stop',target]);
    const recovered = instrument(phase === 'recovery-death' ? 'recovery-dead' : 'recovery-verify', [], 90000);
    if (!/INTEGRATION RECOVERY (DEATH )?PASS checks=\d+/.test(recovered) || recovered.includes('FAIL')) throw new Error('Durable stop recovery failed');
  } else {
    const out = instrument(phase, ['-e','scopeWasAdded',String(added)], 240000);
    if (!new RegExp('INTEGRATION ' + verdict + ' PASS checks=\\d+').test(out) || out.includes('FAIL')) throw new Error(verdict + ' acceptance failed');
  }
} catch (error) { transcript.push(String(error)); console.error(error.message); process.exitCode = 1; }
finally {
  if (recoveryPrepared) {
    try {
      const cleanup = instrument('recovery-cleanup', [], 60000);
      if (!cleanup.includes('INTEGRATION RECOVERY CLEANUP PASS') || cleanup.includes('FAIL')) throw new Error('Recovery fixture cleanup failed');
    } catch (error) { transcript.push(String(error)); console.error(error.message); process.exitCode = 1; }
  }
  try {
    if (phase === 'dartplant' || flutterPhase) {
      if (!flutterPhase) run(['logcat','-d','-s','DartPlant:I','DartPlantModule:I']);
      run(['shell','rm','-f','/data/local/tmp/meowscope-dartplant.dexs']);
    }
    run(['shell','am','force-stop',target]);
    if (added) {
      const out = instrument('scopeCleanup', ['-e','scopePackage',target]);
      if (!out.includes('INTEGRATION SCOPE CLEANUP PASS') || out.includes('FAIL')) throw new Error('Scope cleanup failed');
    }
    if (originalScope && JSON.stringify([...scope()].sort()) !== JSON.stringify([...originalScope].sort()))
      throw new Error('Unrelated scopes changed');
  } catch (error) { transcript.push(String(error)); console.error(error.message); process.exitCode = 1; }
  const dir = path.join(root,'build/reports',phase); fs.mkdirSync(dir,{recursive:true});
  fs.writeFileSync(path.join(dir,report + '.txt'),transcript.join('\n'));
}
