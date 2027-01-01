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

package io.github.xiaotong6666.meowscope.mcp

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.xiaotong6666.meowscope.R
import io.github.xiaotong6666.meowscope.ui.Action
import io.github.xiaotong6666.meowscope.ui.Caption
import io.github.xiaotong6666.meowscope.ui.Group
import io.github.xiaotong6666.meowscope.ui.PrimaryButton
import io.github.xiaotong6666.meowscope.ui.ScopePage
import io.github.xiaotong6666.meowscope.ui.setScopeContent
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.TextField

internal class McpScreen {
    var port by mutableStateOf("")
    var snapshot by mutableStateOf(McpService.snapshot())

    fun attach(activity: McpActivity) {
        activity.setScopeContent {
            val current = snapshot
            val state: McpService.State = current.state()
            val idle = state == McpService.State.STOPPED || state == McpService.State.FAILED
            val running = state == McpService.State.RUNNING
            val label = when (state) {
                McpService.State.STOPPED -> stringResource(R.string.mcp_off)
                McpService.State.STARTING -> stringResource(R.string.mcp_starting)
                McpService.State.RUNNING -> stringResource(R.string.mcp_running)
                McpService.State.STOPPING -> stringResource(R.string.mcp_stopping)
                McpService.State.FAILED -> stringResource(R.string.mcp_failed, current.error())
            }
            ScopePage(stringResource(R.string.mcp_title), onBack = activity::finish) {
                Group(stringResource(R.string.service_status)) {
                    BasicComponent(title = label, summary = "Streamable HTTP", modifier = Modifier.testTag("mcp-status"))
                    if (running) BasicComponent(title = stringResource(R.string.mcp_local_address), summary = current.endpoint())
                }
                TextField(
                    value = port,
                    onValueChange = { if (it.length <= 5 && it.all(Char::isDigit)) port = it },
                    label = stringResource(R.string.port),
                    singleLine = true,
                    enabled = idle,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().testTag("mcp-port"),
                )
                if (idle) {
                    PrimaryButton(stringResource(R.string.mcp_start), Modifier.fillMaxWidth().testTag("mcp-start"), onClick = activity::start)
                } else {
                    PrimaryButton(stringResource(R.string.mcp_stop), Modifier.fillMaxWidth().testTag("mcp-stop"), state != McpService.State.STOPPING, activity::stop)
                }
                Group(stringResource(R.string.connection_settings)) {
                    Action(stringResource(R.string.copy_mcp_config), Modifier.testTag("mcp-copy"), enabled = running, onClick = activity::copy)
                    Action(stringResource(R.string.copy_token), Modifier.testTag("mcp-copy-token"), enabled = running, onClick = activity::copyToken)
                }
                Caption(stringResource(R.string.mcp_notice), Modifier.padding(horizontal = 16.dp))
                Group(stringResource(R.string.mcp_features)) {
                    BasicComponent(title = stringResource(R.string.mcp_workspace), summary = stringResource(R.string.mcp_workspace_summary))
                    BasicComponent(title = stringResource(R.string.mcp_targets), summary = stringResource(R.string.mcp_targets_summary))
                }
            }
        }
    }
}
