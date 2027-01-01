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
const {spawn,spawnSync}=require('child_process');
const fs=require('fs'),path=require('path');
const [root,sdk,serial,cli,reportTag]=process.argv.slice(2);
const adb=path.join(sdk,'platform-tools/adb'),transcript=[];
const apkRoot=process.env.MEOWSCOPE_APK_ROOT || root;
const modulePkg='io.github.xiaotong6666.meowscope',target=modulePkg+'.testtarget',secondary=modulePkg+'.secondary';
const secondaryApk='test-secondary/build/outputs/apk/debug/test-secondary-debug.apk';
const withSecondary=fs.existsSync(path.join(apkRoot,secondaryApk));
const report=reportTag || (serial==='emulator-5554'?'lsp':serial.replace(/[^A-Za-z0-9_.-]/g,'_'));
if(!/^[A-Za-z0-9_.-]+$/.test(report)) throw new Error('Invalid report name');
const cliKind=path.posix.basename(cli)==='lspctl'?'lspctl':'legacy';
const preconfigured=process.env.MEOWSCOPE_EXISTING_MODULE==='1';
transcript.push(`serial=${serial} cliKind=${cliKind} cli=${cli}`);
let scopeConfigured=false, originalScope;
function run(args,timeout=60000,select=text=>text) {
  const result=spawnSync(adb,['-s',serial,...args],{encoding:'utf8',timeout});
  const output=select((result.stdout||'')+(result.stderr||'')); transcript.push(output); process.stdout.write(output);
  if(result.error||result.status!==0) throw new Error(result.error?.message||`ADB failed: ${result.status}`);
  return output;
}
function cliJson(output) {
  for(const line of output.split(/\r?\n/)) {
    const value=line.trim();
    if(!value.startsWith('{')) continue;
    try { const parsed=JSON.parse(value); if(parsed && typeof parsed.ok==='boolean') return parsed; } catch(ignored) {}
  }
  throw new Error('Missing lspctl JSON acknowledgement');
}
function enableModule() {
  if(cliKind==='lspctl') {
    const result=cliJson(run(['shell','su','-c',`${cli} --json module enable --user=0 ${modulePkg}`]));
    if(!result.ok) throw new Error('lspctl module enable failed');
  } else {
    const enabled=run(['shell','su','-c',`${cli} modules enable ${modulePkg}`]);
    if(!enabled.includes('Failed: []')) throw new Error('Module enable failed');
  }
}
function configureScope(includeSecondary=false) {
  const extra=includeSecondary?(cliKind==='lspctl'?' '+secondary:' '+secondary+'/0'):'';
  if(cliKind==='lspctl') {
    const result=cliJson(run(['shell','su','-c',`${cli} --json scope set --user=0 ${modulePkg} ${target}${extra}`]));
    if(!result.ok) throw new Error('lspctl scope setup failed');
  } else {
    const scoped=run(['shell','su','-c',`${cli} scope set ${modulePkg} ${target}/0${extra}`]);
    if(!scoped.includes('Successfully')) throw new Error('Scope setup failed');
  }
}
function scopeSnapshot() {
  const state=JSON.parse(run(['shell','su','-c',`${cli} scope --json ls ${modulePkg}`]));
  if(!state.success || !Array.isArray(state.data)) throw new Error('Cannot snapshot framework scope');
  return state.data.map(row=> {
    if(!/^[A-Za-z][A-Za-z0-9_.]*$/.test(row.APP_PACKAGE) || !Number.isInteger(row.USER_ID) || row.USER_ID<0)
      throw new Error('Invalid framework scope entry');
    return row.APP_PACKAGE+'/'+row.USER_ID;
  }).sort();
}
function restoreScope() {
  const current=scopeSnapshot();
  for(const [action,packages] of [
    ['add',originalScope.filter(pkg=>!current.includes(pkg))],
    ['rm',current.filter(pkg=>!originalScope.includes(pkg))]
  ]) {
    if(!packages.length) continue;
    const result=run(['shell','su','-c',`${cli} scope ${action} ${modulePkg} ${packages.join(' ')}`]);
    if(!result.includes('Successfully')) throw new Error('Scope restoration failed');
  }
  if(JSON.stringify(scopeSnapshot())!==JSON.stringify(originalScope)) throw new Error('Original scope was not restored');
}
function registrationRecovery() {
  const dir=path.join(root,'build/reports/deployment-device'); fs.mkdirSync(dir,{recursive:true});
  const outputFile=path.join(dir,report+'-registration.txt'),fd=fs.openSync(outputFile,'w');
  // Keep the same controller alive while the host grants scope and starts the fresh target.
  const child=spawn(adb,['-s',serial,'shell','am','instrument','-w','-e','phase','registration-recovery',
    modulePkg+'.test/'+modulePkg+'.control.ControlInstrumentation'],{stdio:['ignore',fd,fd]});
  fs.closeSync(fd);
  let complete=false;
  function waitFor(marker,timeout) {
    const until=Date.now()+timeout,delay=new Int32Array(new SharedArrayBuffer(4));
    while(Date.now()<until) {
      const output=fs.readFileSync(outputFile,'utf8');
      if(output.includes('DEPLOYMENT FAIL')) throw new Error(output);
      if(output.includes(marker)) return output;
      Atomics.wait(delay,0,0,100);
    }
    throw new Error('Registration recovery timed out: '+fs.readFileSync(outputFile,'utf8'));
  }
  try {
    waitFor('DEPLOYMENT REGISTRATION_WAITING',20000);
    configureScope();
    run(['shell','am','start','-W','-n',target+'/'+target+'.MainActivity']);
    const output=waitFor('DEPLOYMENT REGISTRATION_RECOVERY PASS',45000);
    transcript.push(output); process.stdout.write(output);
    complete=true;
  } finally { if(!complete) child.kill(); }
}
try {
  if(!/^\/[A-Za-z0-9_./-]+$/.test(cli)) throw new Error('Invalid LSP CLI path');
  if(!preconfigured && cliKind==='legacy') originalScope=scopeSnapshot();
  // This fixture owns no user data. A fresh package prevents old URI grants/queries from masking discovery bugs.
  const installed=run(['shell','pm','list','packages',target]);
  if(installed.split(/\r?\n/).includes('package:'+target)) run(['uninstall',target]);
  if(!preconfigured && cliKind==='legacy')
    run(['shell','su','-c',`${cli} scope rm ${modulePkg} ${target}/0`]);
  for(const apk of ['test-target/build/outputs/apk/debug/test-target-debug.apk','app/build/outputs/apk/debug/app-debug.apk','app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']) run(['install','-r',path.join(apkRoot,apk)]);
  if(withSecondary) run(['install','-r',path.join(apkRoot,secondaryApk)]);
  if(!preconfigured) {
    enableModule(); scopeConfigured=true;
    if(cliKind==='legacy') registrationRecovery();
    configureScope(withSecondary);
  }
  else transcript.push('Using Manager-authorized existing module/scope; developer CLI is not invoked.');
  if(withSecondary) run(['shell','am','force-stop',secondary]);
  run(['shell','am','force-stop',target]); run(['shell','am','force-stop',modulePkg]);
  run(['shell','am','start','-W','-n',target+'/'+target+'.MainActivity']);
  for(const phase of (withSecondary?['seed','reconnect','secondary',...(serial==='emulator-5554'?['ui-state']:[])]:['seed','reconnect'])) {
    if(phase==='ui-state') { configureScope(withSecondary); run(['shell','am','force-stop',target]); run(['shell','am','start','-W','-n',target+'/'+target+'.MainActivity']); }
    if(phase==='secondary') { run(['shell','am','force-stop',secondary]); run(['shell','am','start','-W','-n',secondary+'/'+secondary+'.SecondaryActivity']); }
    const output=run(['shell','am','instrument','-w','-e','phase',phase,...(withSecondary?['-e','scopePackage',secondary]:[]),modulePkg+'.test/'+modulePkg+'.control.ControlInstrumentation'],90000);
    const verdict=output.match(new RegExp(`DEPLOYMENT PASS phase=${phase} checks=(\\d+) run=([a-f0-9-]+)`));
    if(!verdict||output.includes('DEPLOYMENT FAIL')) throw new Error('DEPLOYMENT '+phase+' failed');
    run(['logcat','-d','-s','meowscope-DEPLOYMENT:I','*:S'],60000,text=>text.split('\n').filter(line=>line.includes(verdict[2])).join('\n')+'\n');
    const session=output.match(/session=([a-f0-9-]+)/)?.[1];
    if(!session) throw new Error('Missing DEPLOYMENT script session correlation');
    const injected=run(['logcat','-d','-s','meowscope-script:I','*:S'],60000,text=>text.split('\n').filter(line=>line.includes(`session=${session} `)&&line.includes('DEPLOYMENT_ENTRY_STARTED')).join('\n')+'\n');
    if(!injected.trim()) {
      if(!output.includes('trace=verified')) throw new Error('Missing authenticated target runtime trace');
      transcript.push('Framework logcat format/capability differs; session ACTIVE trace verified over authenticated target channel.');
    }
    if(phase==='seed') run(['shell','am','force-stop',modulePkg]);
  }
  // Fault-inject SDK listener ordering locally; this does not restart or replace the real LSP daemon.
  const handoff=run(['shell','am','instrument','-w','-e','phase','scope-handoff',modulePkg+'.test/'+modulePkg+'.control.ControlInstrumentation'],45000);
  if(!/DEPLOYMENT SCOPE_HANDOFF PASS checks=\d+/.test(handoff)||handoff.includes('DEPLOYMENT FAIL')) throw new Error('DEPLOYMENT scope handoff failed');

} catch(error) { transcript.push(String(error)); console.error(error.message); process.exitCode=1; }
finally {
  // Restore the snapshot even if uninstall, installation or module enable failed.
  try {
    if(originalScope) restoreScope();
    else if(scopeConfigured) configureScope();
    else if(preconfigured) {
      const restored=run(['shell','am','instrument','-w','-e','phase','scopeSetup',modulePkg+'.test/'+modulePkg+'.control.ControlInstrumentation'],45000);
      if(!restored.includes('DEPLOYMENT PASS phase=scopeSetup')) throw new Error('Standard SDK test scope restoration was not confirmed');
    }
  } catch(error) { transcript.push(String(error)); process.exitCode=1; }
  const dir=path.join(root,'build/reports/deployment-device'); fs.mkdirSync(dir,{recursive:true});
  fs.writeFileSync(path.join(dir,report+'.txt'),transcript.join('\n'));
}
