'use strict';
const {checkedAdb} = require('./adb-test-transport.cjs');
const {runSecondaryFixture} = require('./secondary-fixture.cjs');
const [root, sdk, serial, cli] = process.argv.slice(2);
const report = process.env.MEOWSCOPE_STABILITY_REPORT || serial.replace(/[^A-Za-z0-9_.-]/g,'_');

runSecondaryFixture(
  {root, sdk, serial, cli, report, reportDirectory: 'stability-device'},
  checkedAdb,
  ({run, instrument, modulePkg, target}) => {
    for (const phase of ['stability-seed','stability-reconnect','stability-restart']) {
      const text = instrument(phase);
      if (!text.includes('STABILITY PASS phase=' + phase) || text.includes('FAIL')) throw new Error(phase + ' failed');
      if (phase === 'stability-seed') run(['shell','am','force-stop',modulePkg]);
      if (phase === 'stability-reconnect') {
        run(['shell','am','force-stop',target]);
        run(['shell','am','start','-W','-n',`${target}/${target}.SecondaryActivity`]);
      }
    }
  }
);
