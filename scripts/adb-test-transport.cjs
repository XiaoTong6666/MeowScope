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
const {spawnSync} = require('child_process');
const {randomUUID} = require('crypto');

// Wireless adbd on some devices loses shell-v2 exit packets for short commands. The legacy
// stream plus an explicit trailer preserves the actual command status. A missing trailer is
// a transport failure, never success. Each remote argument is POSIX quoted as data.
function checkedAdb(adb, serial, args, options = {}) {
  if (args[0] !== 'shell') return spawnSync(adb, ['-s', serial, ...args], options);
  const command = args.slice(args[1] === '-x' ? 2 : 1);
  const quote = value => "'" + String(value).replaceAll("'", "'\\''") + "'";
  const marker = '__MEOWSCOPE_EXIT_' + randomUUID().replaceAll('-', '') + '__=';
  const script = command.map(quote).join(' ') + '; meowscope_status=$?; printf "\\n'
      + marker + '%s\\n" "$meowscope_status"';
  const result = spawnSync(adb, ['-s', serial, 'shell', '-x', script], options);
  if (result.error || result.status !== 0) return result;
  const stdout = result.stdout || '';
  const match = stdout.match(new RegExp('\\n' + marker + '(\\d{1,3})\\r?\\n?$'));
  if (!match || Number(match[1]) > 255) return {...result, status: 1,
    stderr: (result.stderr || '') + '\nMissing checked remote exit status\n'};
  return {...result, status: Number(match[1]), stdout: stdout.slice(0, match.index)};
}
module.exports = {checkedAdb};
