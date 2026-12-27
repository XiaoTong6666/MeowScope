'use strict';
const {spawnSync} = require('child_process');
const {runSecondaryFixture} = require('./secondary-fixture.cjs');
const [root, sdk, serial, cli] = process.argv.slice(2);
const report = process.env.MEOWSCOPE_EDITOR_REPORT || serial.replace(/[^A-Za-z0-9_.-]/g,'_');

runSecondaryFixture(
  {root, sdk, serial, cli, report, reportDirectory: 'editor-device'},
  (adb, serial, args, options) => spawnSync(adb, ['-s', serial, ...args], options),
  ({run, instrument, modulePkg, target}) => {
    for (const phase of ['editor-seed','editor-reconnect']) {
      const text = instrument(phase);
      if (!text.includes('EDITOR PASS phase=' + phase) || text.includes('FAIL')) throw new Error(phase + ' failed');
      if (phase === 'editor-seed') run(['shell','am','force-stop',modulePkg]);
    }
  }
);
