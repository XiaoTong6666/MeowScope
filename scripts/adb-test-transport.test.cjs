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
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {checkedAdb} = require('./adb-test-transport.cjs');

function fixture(body, action) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meowscope-adb-transport-'));
  const adb = path.join(dir, 'adb');
  fs.writeFileSync(adb, '#!/bin/sh\n' + body + '\n', {mode: 0o700});
  try { action(adb, dir); } finally { fs.rmSync(dir, {recursive: true, force: true}); }
}
const shellServer = '[ "$1" = "-s" ] && [ "$3" = "shell" ] && [ "$4" = "-x" ] || exit 93\nexec /bin/sh -c "$5"';
test('remote argv preserves quotes, spaces and command substitution as literal data', () => {
  fixture(shellServer, (adb, dir) => {
    const marker = path.join(dir, 'must-not-exist');
    const value = "a'b c\n$(touch " + marker + ') `false` ; %s';
    const result = checkedAdb(adb, 'device', ['shell', 'printf', '%s', value], {encoding:'utf8'});
    assert.equal(result.status, 0);
    assert.equal(result.stdout, value);
    assert.equal(fs.existsSync(marker), false);
  });
});
test('actual remote failure remains a failure even when legacy adb itself exits zero', () => {
  fixture(shellServer, adb => {
    const result = checkedAdb(adb, 'device', ['shell', 'sh', '-c', 'printf failed; exit 7'], {encoding:'utf8'});
    assert.equal(result.status, 7);
    assert.equal(result.stdout, 'failed');
  });
});
test('truncated stream without a complete trailer is rejected', () => {
  fixture('printf "partial output"\nexit 0', adb => {
    const result = checkedAdb(adb, 'device', ['shell', 'true'], {encoding:'utf8'});
    assert.notEqual(result.status, 0);
    assert.match(result.stderr, /Missing checked remote exit/);
  });
});
test('transport failure is retained', () => {
  fixture('exit 255', adb => {
    assert.equal(checkedAdb(adb, 'device', ['shell', 'true'], {encoding:'utf8'}).status, 255);
  });
});
