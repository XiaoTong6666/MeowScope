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

// Executes upstream DEXLab functions without activating its VS Code UI or writing ~/.dexlab.
const fs = require('fs');
const path = require('path');
const cp = require('child_process');
const { stripTypeScriptTypes } = require('node:module');
(async () => {
  const [upstream, root, apiJar, sdk] = process.argv.slice(2);
  const sourceFile = path.join(upstream, 'src/extension.ts');
  const source = fs.readFileSync(sourceFile, 'utf8').replace("import * as vscode from 'vscode';", 'const vscode = {};')
    .replace("['--output', dexDir, '--classpath', androidJar, jarPath]",
      "['--min-api', '27', '--output', dexDir, '--classpath', androidJar, '--classpath', path.join(root, 'libs', 'script-api.jar'), jarPath]") + `
export async function fixture(root, cfg) {
  output = {appendLine: console.log, append: text => process.stdout.write(text)};
  await buildProject(root, cfg);
  return await packDexsBundle(root, cfg);
};`;
  const code = stripTypeScriptTypes(source, {mode:'transform'});
  const adapterFile = path.join(root, '.dexlab-adapter.mjs');
  fs.writeFileSync(adapterFile, code);
  const loaded = await import(require('url').pathToFileURL(adapterFile).href);
  fs.mkdirSync(path.join(root, 'libs'), {recursive:true});
  fs.copyFileSync(apiJar, path.join(root, 'libs/script-api.jar'));
  const cfg = JSON.parse(fs.readFileSync(path.join(root, 'dexlab.config.json')));
  cfg.androidSdkRoot = sdk;
  cfg.javaHome = process.env.JAVA_HOME || path.dirname(path.dirname(fs.realpathSync(cp.execFileSync('which', ['javac'], {encoding:'utf8'}).trim())));
  await loaded.fixture(root, cfg);
})().catch(error => { console.error(error.message || String(error)); process.exitCode = 1; });
