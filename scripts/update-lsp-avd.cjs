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
// Explicit opt-in framework update for the authorized AVD. Never selects a phone or changes scopes.
const fs = require('fs'), path = require('path'), crypto = require('crypto');
const {checkedAdb} = require('./adb-test-transport.cjs');
const [zip] = process.argv.slice(2);
if (!zip || !fs.statSync(zip).isFile()) throw new Error('Supply the built framework ZIP');
const root = path.resolve(__dirname,'..'), serial = 'emulator-5554';
const adb = path.join(process.env.ANDROID_HOME || '/opt/android-sdk','platform-tools/adb');
const tag = String(Date.now()), remoteZip = `/data/local/tmp/meowscope-integration-frame-${tag}.zip`;
const remoteBackup = `/data/local/tmp/meowscope-integration-frame-${tag}.tar`;
const report = path.join(root,'build/reports/observation/lsp-native-frame',tag);
fs.mkdirSync(report,{recursive:true});
const log = [];
function run(args, timeout = 30000) {
  const result = checkedAdb(adb, serial, args,{encoding:'utf8',timeout,maxBuffer:8*1024*1024});
  const text = (result.stdout || '') + (result.stderr || ''); log.push(text); process.stdout.write(text);
  if(result.error || result.status !== 0) throw new Error(result.error?.message || `adb status ${result.status}`);
  return text.trim();
}
try {
  if(run(['shell','getprop','ro.kernel.qemu']) !== '1') throw new Error('Expected the authorized AVD');
  run(['shell','su','-c','test ! -e /data/adb/modules_update/zygisk_vector']);
  const scope = run(['shell','am','instrument','-w','-e','phase','editor-scope-info',
    'io.github.xiaotong6666.meowscope.test/io.github.xiaotong6666.meowscope.control.ControlInstrumentation']);
  if(!scope.includes('EDITOR SCOPE') || scope.includes('FAIL')) throw new Error('Cannot preserve scope snapshot');
  fs.writeFileSync(path.join(report,'scope-before.txt'),scope);
  run(['shell','su','-c',`tar -C /data/adb/modules -cf ${remoteBackup} zygisk_vector && chmod 644 ${remoteBackup}`]);
  run(['pull',remoteBackup,path.join(report,'module-before.tar')]);
  const sha256 = crypto.createHash('sha256').update(fs.readFileSync(zip)).digest('hex');
  fs.writeFileSync(path.join(report,'manifest.json'),JSON.stringify({serial,zip:path.resolve(zip),sha256,patches:
    ['lsp-native-jni-backup.patch','lsp-native-extensions.patch','lsp-dobby-patch-failure.patch'].map(name=>({name,sha256:crypto.createHash('sha256').update(fs.readFileSync(path.join(root,'third_party/patches',name))).digest('hex')}))},null,2));
  run(['push',zip,remoteZip],120000);
  run(['shell','su','-c',`/data/adb/ksu/bin/ksud module install ${remoteZip}`],120000);
  run(['shell','su','-c',`rm -f ${remoteZip} ${remoteBackup}`]);
  run(['reboot']);
  console.log(`Framework staged and AVD reboot requested. Evidence: ${report}`);
} finally { fs.writeFileSync(path.join(report,'install.txt'),log.join('\n')); }
