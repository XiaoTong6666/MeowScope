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
