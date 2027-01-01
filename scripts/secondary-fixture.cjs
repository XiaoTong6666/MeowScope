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

// This runner owns only the secondary fixture's temporary scope and process.
function runSecondaryFixture({root, sdk, serial, cli, report, reportDirectory}, invokeAdb, exercise) {
  const modulePkg = 'io.github.xiaotong6666.meowscope', target = modulePkg + '.secondary';
  const transcript = [];
  const preconfigured = process.env.MEOWSCOPE_EXISTING_MODULE === '1';
  if (!/^[A-Za-z0-9_.-]+$/.test(report)) throw new Error('Invalid report name');
  let added = false;
  let originalSdkScope;
  function run(args, timeout = 60000) {
    const result = invokeAdb(path.join(sdk, 'platform-tools/adb'), serial, args, {encoding:'utf8', timeout});
    const text = (result.stdout || '') + (result.stderr || '');
    transcript.push(text); process.stdout.write(text);
    if (result.error || result.status !== 0) throw new Error(result.error?.message || 'adb failed: ' + result.status);
    return text;
  }
  function scope(action) {
    const text = run(['shell','su','-c',`${cli} scope ${action} ${modulePkg} ${target}/0`]);
    if (!text.includes('Successfully')) throw new Error('Scope change not acknowledged');
  }
  function instrument(phase, extras = [], timeout = 180000) {
    return run(['shell','am','instrument','-w','-e','phase',phase,...extras,
      `${modulePkg}.test/${modulePkg}.control.ControlInstrumentation`], timeout);
  }
  function sdkScope(phase = 'editor-scope-info') {
    const text = instrument(phase, [], 45000);
    const match = text.match(/EDITOR SCOPE (\{[^\r\n]+\})/);
    if (!match || text.includes('FAIL')) throw new Error('Missing standard SDK scope acknowledgement');
    const info = JSON.parse(match[1]);
    if (info.api < 102 || !Array.isArray(info.scope)) throw new Error('Invalid framework scope response');
    return info.scope;
  }
  try {
    if (!/^\/[A-Za-z0-9_./-]+$/.test(cli)) throw new Error('Invalid CLI path');
    for (const apk of ['app/build/outputs/apk/debug/app-debug.apk', 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk', 'test-secondary/build/outputs/apk/debug/test-secondary-debug.apk'])
      run(['install','-r',path.join(root, apk)]);
    if (preconfigured) {
      transcript.push('Using the existing Manager-authorized module and standard LSP SDK; no developer CLI.');
      originalSdkScope = sdkScope();
      if (!originalSdkScope.includes(target)) {
        added = true;
        const setup = instrument('scopeSetup', ['-e','scopePackage',target], 45000);
        if (!setup.includes('DEPLOYMENT PASS phase=scopeSetup') || setup.includes('FAIL') || !sdkScope().includes(target))
          throw new Error('Fixture scope approval was not confirmed');
      }
    } else {
      const state = JSON.parse(run(['shell','su','-c',`${cli} scope --json ls ${modulePkg}`]));
      if (!state.success || !Array.isArray(state.data)) throw new Error('Cannot snapshot existing scope');
      const enabled = run(['shell','su','-c',`${cli} modules enable ${modulePkg}`]);
      if (!enabled.includes('Failed: []')) throw new Error('Module enable failed');
      if (!state.data.some(row => row.APP_PACKAGE === target && row.USER_ID === 0)) { added = true; scope('add'); }
    }
    run(['shell','am','force-stop',target]);
    run(['shell','am','force-stop',modulePkg]);
    run(['shell','am','start','-W','-n',`${target}/${target}.SecondaryActivity`]);
    exercise({run, instrument, modulePkg, target});
  } catch (failure) { transcript.push(String(failure)); console.error(failure.message); process.exitCode = 1; }
  finally {
    // Ending this fixture process also removes its temporary sticky unfreeze override.
    try {
      run(['shell','am','force-stop',target]);
      if (added) { if (preconfigured) sdkScope('editor-scope-remove'); else scope('rm'); }
      if (preconfigured && originalSdkScope) {
        const actual = sdkScope();
        if (JSON.stringify([...actual].sort()) !== JSON.stringify([...originalSdkScope].sort()))
          throw new Error('Original framework scope was not restored');
        transcript.push('Original SDK scope verified after fixture cleanup.');
      }
    }
    catch (failure) { transcript.push(String(failure)); process.exitCode = 1; }
    const reports = path.join(root,'build/reports',reportDirectory); fs.mkdirSync(reports,{recursive:true});
    fs.writeFileSync(path.join(reports,report+'.txt'),transcript.join('\n'));
  }
}

module.exports = {runSecondaryFixture};
