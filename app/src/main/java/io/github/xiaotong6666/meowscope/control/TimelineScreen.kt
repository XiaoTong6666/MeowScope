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

package io.github.xiaotong6666.meowscope.control

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.xiaotong6666.meowscope.R
import io.github.xiaotong6666.meowscope.ui.Action
import io.github.xiaotong6666.meowscope.ui.Caption
import io.github.xiaotong6666.meowscope.ui.Field
import io.github.xiaotong6666.meowscope.ui.Group
import io.github.xiaotong6666.meowscope.ui.Readout
import io.github.xiaotong6666.meowscope.ui.ScopePage
import io.github.xiaotong6666.meowscope.ui.setScopeContent

internal class TimelineScreen {
    var status by mutableStateOf("")
    var lines by mutableStateOf("")
    var busy by mutableStateOf(false)
    var exporting by mutableStateOf(false)
    var numbers by mutableStateOf("")
    var label by mutableStateOf("")

    fun error(activity: ComponentActivity, title: String, message: String) {
        activity.setScopeContent {
            ScopePage(title, onBack = activity::finish) { Readout(message) }
        }
    }

    fun attach(activity: ComponentActivity, title: String, read: Runnable, export: Runnable?) {
        activity.setScopeContent {
            ScopePage(title, onBack = activity::finish) {
                Readout(status, Modifier.testTag("timeline-status"))
                Group(stringResource(R.string.read_export)) {
                    Action(stringResource(R.string.read_next), Modifier.testTag("timeline-read"), enabled = !busy, onClick = read::run)
                    if (export != null) Action(stringResource(R.string.export_events), enabled = !exporting, onClick = export::run)
                }
                if (lines.isEmpty()) {
                    Caption(stringResource(R.string.no_events), Modifier.padding(horizontal = 16.dp))
                } else {
                    Readout(lines, Modifier.testTag("timeline-lines"), monospace = true)
                }
            }
        }
    }

    fun attachTrace(
        activity: ComponentActivity,
        pkg: String,
        prepare: Runnable,
        read: Runnable,
        mark: Runnable,
        stop: Runnable,
        export: Runnable,
    ) {
        activity.setScopeContent {
            ScopePage(stringResource(R.string.root_trace), onBack = activity::finish) {
                Caption(pkg, Modifier.padding(horizontal = 16.dp))
                Field(stringResource(R.string.syscall_numbers), "trace-numbers", numbers, !busy) { numbers = it }
                Group(stringResource(R.string.capture)) {
                    Action(stringResource(R.string.prepare_capture), enabled = !busy, onClick = prepare::run)
                    Action(stringResource(R.string.capture_refresh), enabled = !busy, onClick = read::run)
                    Action(stringResource(R.string.capture_stop), enabled = !busy, onClick = stop::run)
                }
                Caption(stringResource(R.string.capture_hint), Modifier.padding(horizontal = 16.dp))
                Readout(status, Modifier.testTag("timeline-status"))
                Field(stringResource(R.string.window_marker), "trace-label", label, !busy) { label = it }
                Group(stringResource(R.string.mark_export)) {
                    Action(stringResource(R.string.record_marker), enabled = !busy, onClick = mark::run)
                    Action(stringResource(R.string.export_events), enabled = !busy && !exporting, onClick = export::run)
                }
                Readout(lines, Modifier.testTag("timeline-lines"), monospace = true)
            }
        }
    }
}
