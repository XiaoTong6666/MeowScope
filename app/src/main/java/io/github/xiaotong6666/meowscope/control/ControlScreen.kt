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

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.xiaotong6666.meowscope.R
import io.github.xiaotong6666.meowscope.ui.Action
import io.github.xiaotong6666.meowscope.ui.Caption
import io.github.xiaotong6666.meowscope.ui.Destination
import io.github.xiaotong6666.meowscope.ui.Field
import io.github.xiaotong6666.meowscope.ui.Group
import io.github.xiaotong6666.meowscope.ui.LocalPageBackdrop
import io.github.xiaotong6666.meowscope.ui.Readout
import io.github.xiaotong6666.meowscope.ui.ScopePage
import io.github.xiaotong6666.meowscope.ui.setScopeContent
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.FilePackage
import top.yukonga.miuix.kmp.icon.symbol.Layers
import top.yukonga.miuix.kmp.icon.symbol.Link
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.MoreConnections
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Start
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.rememberNavController
import top.yukonga.miuix.kmp.nav.core.rememberNavSystemCornerRadius
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.symbol.VariableSymbol

@Serializable
internal enum class ControlSection(@StringRes val title: Int, val icon: VariableSymbol) {
    Connection(R.string.connections, MiuixIcons.Symbol.Link),
    Scope(R.string.app_scope, MiuixIcons.Symbol.MoreConnections),
    Deployment(R.string.deployment, MiuixIcons.Symbol.FilePackage),
    Session(R.string.sessions, MiuixIcons.Symbol.Layers),
    Startup(R.string.startup, MiuixIcons.Symbol.Start),
    Inspection(R.string.inspection, MiuixIcons.Symbol.ListView),
    Reload(R.string.java_reload, MiuixIcons.Symbol.Refresh),
}

@Serializable
private sealed interface ControlPage : NavKey {
    @Serializable data object Overview : ControlPage

    @Serializable data class Detail(val section: ControlSection) : ControlPage
}

internal class ControlScreen {
    var busy by mutableStateOf(false)
    var importing by mutableStateOf(false)
    var packageInput by mutableStateOf("")
    var scriptId by mutableStateOf("")
    var process by mutableStateOf("")
    var output by mutableStateOf("")
    var artifact by mutableStateOf("")
    var targets by mutableStateOf(emptyList<String>())
    var restoredInstance: String? = null
    var selected by mutableIntStateOf(-1)
    var offline by mutableStateOf(false)
    var mode by mutableIntStateOf(0)
    var stage by mutableIntStateOf(0)
    private val enabled get() = !busy && !importing
    private val actions = mutableMapOf<ControlSection, MutableList<Pair<Int, Runnable>>>()

    fun add(section: ControlSection, @StringRes label: Int, run: Runnable) {
        actions.getOrPut(section) { mutableListOf() }.add(label to run)
    }

    fun attach(activity: ControlActivity, local: Boolean, deleted: Boolean) {
        val intent = activity.intent
        val requested = intent.getStringExtra("section")
        val section = ControlSection.entries.firstOrNull { it.name == requested }
        val start = when {
            deleted -> ControlPage.Overview
            section != null && section != ControlSection.Connection && actions.containsKey(section) -> ControlPage.Detail(section)
            intent.getBooleanExtra("openDeployment", false) -> ControlPage.Detail(ControlSection.Deployment)
            else -> ControlPage.Overview
        }
        activity.setScopeContent {
            val nav = rememberNavController<ControlPage>(start)
            var initial by rememberSaveable { mutableStateOf(true) }
            LaunchedEffect(nav) {
                if (initial && !deleted) {
                    actions[ControlSection.Connection]?.firstOrNull()?.second?.run()
                }
                initial = false
            }
            val radius = if (remember(LocalConfiguration.current) { activity.isInMultiWindowMode }) 0.dp else rememberNavSystemCornerRadius()
            val swipe = if (LocalLayoutDirection.current == LayoutDirection.Rtl) NavSwipeDirection.RightToLeft else NavSwipeDirection.LeftToRight
            NavDisplay(navController = nav, effects = remember(radius) { NavDisplayEffects(cornerClipRadius = radius, blockInputDuringTransition = true) }) {
                entry<ControlPage.Overview> {
                    ScopePage(stringResource(if (local) R.string.deployment_management else R.string.connections), onBack = activity::finish, active = nav.backStack.last() == ControlPage.Overview) {
                        Target()
                        if (local) {
                            Readout(artifact)
                            ScriptId(true)
                        }
                        Group(stringResource(R.string.manage)) {
                            ControlSection.entries.filter { it != ControlSection.Connection && actions.containsKey(it) }.forEach { section ->
                                Destination(stringResource(section.title), icon = section.icon, modifier = Modifier.testTag("section-${section.name}"), enabled = enabled) {
                                    if (nav.backStack.last() == ControlPage.Overview) nav.push(ControlPage.Detail(section))
                                }
                            }
                        }
                        Readout(output, Modifier.testTag("output"))
                    }
                }
                entry<ControlPage.Detail>(swipeDismiss = swipe) { page ->
                    ScopePage(stringResource(page.section.title), onBack = { if (nav.backStack.last() == page && !nav.pop()) activity.finish() }, active = nav.backStack.last() == page) {
                        if (page.section == ControlSection.Scope || page.section == ControlSection.Startup || page.section == ControlSection.Inspection || (page.section == ControlSection.Deployment && mode != 0)) PackageField()
                        if (page.section != ControlSection.Scope) Target()
                        when (page.section) {
                            ControlSection.Deployment -> {
                                Group(stringResource(R.string.script_file)) {
                                    BasicComponent(title = artifact)
                                    if (!local) {
                                        Action(stringResource(R.string.choose_bundle), enabled = enabled, onClick = activity::chooseBundle)
                                        if (importing) Action(stringResource(R.string.cancel_import), onClick = activity::cancelImport)
                                    }
                                }
                                ScriptId(local)
                                Group(stringResource(R.string.load_mode)) {
                                    Selector(stringResource(R.string.deployment_time), "deployment-mode", stringArrayResource(R.array.deployment_modes).toList(), mode) { mode = it }
                                    if (mode != 0) {
                                        Selector(stringResource(R.string.startup_stage), "startup-stage", stringArrayResource(R.array.startup_stages).toList(), stage) { stage = it }
                                    }
                                }
                                if (mode != 0) ProcessName()
                                if (mode != 0) Caption(stringResource(R.string.native_restart_hint), Modifier.padding(horizontal = 16.dp))
                            }

                            ControlSection.Startup -> {
                                ScriptId(local)
                                ProcessName()
                            }

                            ControlSection.Session -> ScriptId(local)

                            ControlSection.Inspection -> Group(stringResource(R.string.view)) {
                                Destination(stringResource(R.string.open_logs), enabled = enabled, onClick = activity::openLogs)
                                Destination(stringResource(R.string.open_timeline), enabled = enabled, onClick = activity::openObservation)
                            }

                            else -> Unit
                        }
                        Group(stringResource(R.string.actions)) { Actions(page.section) }
                        Readout(output, Modifier.testTag("output"))
                    }
                }
            }
        }
    }

    @Composable
    private fun ScriptId(local: Boolean) {
        if (local) {
            Group(stringResource(R.string.script_id)) {
                Text(scriptId, modifier = Modifier.padding(16.dp).testTag("script-id"))
            }
            return
        }
        Field(stringResource(R.string.script_id), "script-id", scriptId, enabled) { scriptId = it }
    }

    @Composable
    private fun ProcessName() {
        Field(stringResource(R.string.startup_process), "startup-process", process, enabled) { process = it }
        Caption(stringResource(R.string.startup_process_hint), Modifier.padding(horizontal = 16.dp))
    }

    @Composable
    private fun PackageField() {
        Field(stringResource(R.string.target_package), "target-package", packageInput, enabled) { packageInput = it }
    }

    @Composable
    private fun Target() {
        Group(stringResource(R.string.connection)) {
            if (offline) BasicComponent(title = stringResource(R.string.offline_target))
            if (targets.isEmpty()) {
                BasicComponent(title = stringResource(R.string.no_ready_targets), summary = stringResource(R.string.refresh_targets_hint))
            } else {
                Selector(stringResource(R.string.target_process), "target-picker", listOf(stringResource(R.string.select_target_first)) + targets, selected + 1) {
                    selected = it - 1
                    offline = false
                    restoredInstance = null
                }
            }
            Actions(ControlSection.Connection)
        }
    }

    @Composable
    private fun Actions(section: ControlSection) {
        actions[section]?.forEach { (title, run) ->
            Action(stringResource(title), enabled = enabled, destructive = title == R.string.end_process || title == R.string.remove_scope, onClick = run::run)
        }
    }

    @Composable
    private fun Selector(title: String, tag: String, choices: List<String>, index: Int, select: (Int) -> Unit) {
        GlassDropdownPreference(
            title = title,
            items = choices,
            selectedIndex = index,
            onSelectedIndexChange = select,
            backdrop = LocalPageBackdrop.current,
            enabled = enabled,
            modifier = Modifier.testTag(tag),
        )
    }
}
