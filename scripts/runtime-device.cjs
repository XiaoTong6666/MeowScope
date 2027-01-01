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

// Thin ADB test orchestration; Gradle remains the build entry point.
const {spawnSync} = require('child_process');
const fs = require('fs');
const path = require('path');
const [root, sdk, serial, mode, cli] = process.argv.slice(2);
if (!['runtime', 'lsp', 'hook-lifecycle', 'lookup'].includes(mode)) throw new Error('Invalid RUNTIME mode');
const adb = path.join(sdk, 'platform-tools/adb');
const transcript = [];
function run(args, timeout = 60000, select = text => text) {
  const result = spawnSync(adb, ['-s', serial, ...args], {encoding:'utf8', timeout});
  const output = select((result.stdout || '') + (result.stderr || ''));
  transcript.push(output); process.stdout.write(output);
  if (result.error || result.status !== 0) throw new Error(result.error?.message || `ADB failed: ${result.status}`);
  return output;
}
try {
  run(['install','-r',path.join(root,'test-target/build/outputs/apk/debug/test-target-debug.apk')]);
  run(['install','-r',path.join(root,'test-target/build/outputs/apk/androidTest/debug/test-target-debug-androidTest.apk')]);
  if (mode !== 'runtime') {
    run(['install','-r',path.join(root,'app/build/outputs/apk/debug/app-debug.apk')]);
    // No shell interpolation: validate the one configurable remote executable path.
    if (!/^\/[A-Za-z0-9_./-]+$/.test(cli)) throw new Error('Invalid LSP CLI path');
    const enabled = run(['shell','su','-c',`${cli} modules enable io.github.xiaotong6666.meowscope`]);
    if (!enabled.includes('Failed: []')) throw new Error('LSP did not enable module');
    const scope = run(['shell','su','-c',`${cli} scope set io.github.xiaotong6666.meowscope io.github.xiaotong6666.meowscope.testtarget/0`]);
    if (!scope.includes('Successfully')) throw new Error('LSP did not configure target scope');
  }
  run(['shell','am','force-stop','io.github.xiaotong6666.meowscope.testtarget']);
  const output = run(['shell','am','instrument','-w', ...(mode === 'runtime' ? ['-e','mode','runtime'] : ['hook-lifecycle','lookup'].includes(mode) ? ['-e','mode',mode] : []),
    'io.github.xiaotong6666.meowscope.testtarget.test/io.github.xiaotong6666.meowscope.testtarget.RuntimeInstrumentation']);
  if (mode === 'lookup') {
    const verdict = output.match(/LOOKUP PASS checks=(\d+) run=([a-f0-9-]+)/);
    if (!verdict || Number(verdict[1]) < 30 || output.includes('LOOKUP FAIL')) throw new Error('LOOKUP acceptance failed');
    const logs = run(['logcat','-d','-s','meowscope-LOOKUP:I','*:S'], 60000,
      text => text.split('\n').filter(line => line.includes(`LOOKUP_SUITE run=${verdict[2]}`)).join('\n') + '\n');
    if (!logs.includes('io.github.xiaotong6666.meowscope: LOOKUP_SUITE') || !logs.includes(' PASS')) throw new Error('Missing correlated LOOKUP framework log');
    return;
  }
  if (mode === 'hook-lifecycle') {
    const verdict = output.match(/HOOK_LIFECYCLE PASS checks=(\d+) run=([a-f0-9-]+)/);
    if (!verdict || Number(verdict[1]) < 60 || output.includes('HOOK_LIFECYCLE FAIL')) throw new Error('HOOK_LIFECYCLE acceptance failed');
    const logs = run(['logcat','-d','-s','meowscope-HOOK_LIFECYCLE:I','*:S'], 60000,
      text => text.split('\n').filter(line => line.includes(`HOOK_LIFECYCLE_SUITE run=${verdict[2]}`)).join('\n') + '\n');
    if (!logs.includes('io.github.xiaotong6666.meowscope: HOOK_LIFECYCLE_SUITE') || !logs.includes(' PASS')) throw new Error('Missing correlated HOOK_LIFECYCLE framework log');
    const systemLogs = run(['logcat','-d','-s','meowscope-SYSTEM_HOOK-user:I','*:S'], 60000,
      text => text.split('\n').filter(line => line.includes(verdict[2])).join('\n') + '\n');
    if (systemLogs.includes('system-invalid:' + verdict[2])) throw new Error('Invalid Hook return reached original logging side effect');
    for (const [marker, prefix] of [['system-user:','g1:'],['system-internal:',''],['system-stopped:',''],['system-throw:','g1:'],['system-recovered:','']]) {
      const matching = systemLogs.split('\n').filter(line => line.includes(marker + verdict[2]));
      if (matching.length !== 1 || !matching[0].endsWith(prefix + marker + verdict[2])) throw new Error('System original log was missing/duplicated/rewritten: ' + marker);
    }

    return;
  }
  if (!output.includes(`RUNTIME PASS mode=${mode} session=`) || output.includes('RUNTIME FAIL')) throw new Error('RUNTIME acceptance failed');
  const session = output.match(/RUNTIME PASS mode=\w+ session=([a-f0-9-]+)/)?.[1];
  if (!session) throw new Error('Missing acceptance session ID');
  const logs = run(['logcat','-d','-s','meowscope-RUNTIME:I','*:S'], 60000,
    text => text.split('\n').filter(line => line.includes(`session=${session}`)).join('\n') + '\n');
  if (!logs.includes('HELLO_RUNTIME') || !logs.includes(' ACTIVE') || !logs.includes('loader=') ||
      !logs.includes('target=io.github.xiaotong6666.meowscope.testtarget') ||
      (mode !== 'runtime' && !logs.includes('io.github.xiaotong6666.meowscope: session=')))
    throw new Error('Missing session-correlated runtime/framework log');

} catch (error) {
  transcript.push(String(error)); console.error(error.message); process.exitCode = 1;
} finally {
  const reportDir = path.join(root,'build/reports/runtime-device');
  fs.mkdirSync(reportDir, {recursive:true});
  fs.writeFileSync(path.join(reportDir,`${['hook-lifecycle','lookup'].includes(mode) ? mode + '-lsp' : mode}.txt`), transcript.join('\n'));
}
