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

package io.github.xiaotong6666.meowscope.editor

import android.os.Build
import android.os.Bundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.xiaotong6666.meowscope.BuildConfig
import io.github.xiaotong6666.meowscope.R
import io.github.xiaotong6666.meowscope.compiler.ScriptCompiler.Language
import io.github.xiaotong6666.meowscope.control.ControlSection
import io.github.xiaotong6666.meowscope.control.ControlState
import io.github.xiaotong6666.meowscope.ui.BarButton
import io.github.xiaotong6666.meowscope.ui.Caption
import io.github.xiaotong6666.meowscope.ui.Destination
import io.github.xiaotong6666.meowscope.ui.Field
import io.github.xiaotong6666.meowscope.ui.Group
import io.github.xiaotong6666.meowscope.ui.LocalAppearance
import io.github.xiaotong6666.meowscope.ui.LocalPageBackdrop
import io.github.xiaotong6666.meowscope.ui.MainPager
import io.github.xiaotong6666.meowscope.ui.Readout
import io.github.xiaotong6666.meowscope.ui.ScopePage
import io.github.xiaotong6666.meowscope.ui.Tab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.AddCircle
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.FilePackage
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Layers
import top.yukonga.miuix.kmp.icon.symbol.Link
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun MainPage(
    active: Boolean,
    library: LibrarySnapshot,
    framework: Bundle?,
    navigate: (Page) -> Unit,
    edit: (String) -> Unit,
    refresh: () -> Unit,
    control: (ControlSection) -> Unit,
    manage: (String) -> Unit,
    compilerPlugin: () -> Unit,
    mcp: () -> Unit,
) {
    var themeMenu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val targets = framework?.getParcelableArrayList<Bundle>("targets")
    var sessions by remember(library, framework) { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(library, framework) {
        if (targets.isNullOrEmpty()) return@LaunchedEffect
        sessions = withContext(Dispatchers.IO) {
            val files = ScriptLibrary.get(context)
            val state = ControlState.get(context)
            buildMap {
                for (id in library.deployments) {
                    val prefs = files.deploymentState(id)
                    val instance = prefs.getString("latest.instance", null) ?: continue
                    val target = targets.firstOrNull { it.getString("instance") == instance } ?: continue
                    val query = Bundle().apply {
                        putString("instance", instance)
                        putString("sessionId", prefs.getString("latest.sessionId", null))
                        putString("scriptId", files.scriptId(id))
                        putLong("generation", prefs.getLong("latest.generation", 0L))
                    }
                    val result = runCatching { state.route("status", query) }.getOrNull() ?: continue
                    if (result.getString("code") == "OK" && result.getString("state") == "ACTIVE") put(id, target.getString("process").orEmpty())
                }
            }
        }
    }
    MainPager(
        active = active,
        popupOpen = themeMenu,
        actions = { tab ->
            if (tab == Tab.Home || tab == Tab.Run) BarButton(MiuixIcons.Symbol.Refresh, stringResource(R.string.refresh), onClick = refresh)
            if (tab == Tab.Projects) BarButton(MiuixIcons.Symbol.Add, stringResource(R.string.new_script)) { navigate(Page.New) }
        },
    ) { tab, select ->
        when (tab) {
            Tab.Home -> {
                StatusCard(framework) { select(Tab.Run) }
                Group(stringResource(R.string.workspace)) {
                    Destination(stringResource(if (library.loaded && library.documents.isEmpty()) R.string.empty_projects else R.string.new_script), summary = stringResource(if (library.documents.isEmpty()) R.string.empty_hint else R.string.script_languages), icon = MiuixIcons.Symbol.AddCircle, modifier = Modifier.testTag("new-script")) { navigate(Page.New) }
                    Destination(stringResource(R.string.import_deploy), icon = MiuixIcons.Symbol.FilePackage) { control(ControlSection.Deployment) }
                }
                if (library.documents.isNotEmpty()) {
                    Group(stringResource(R.string.recent_documents)) {
                        library.documents.take(3).forEach { doc -> DocumentRow(doc, doc.id in library.builds) { edit(doc.id) } }
                        Destination(stringResource(R.string.ui_project_list), modifier = Modifier.testTag("library")) { select(Tab.Projects) }
                    }
                }
            }

            Tab.Projects -> {
                var query by rememberSaveable { mutableStateOf("") }
                var filter by rememberSaveable { mutableStateOf(0) }
                Field(stringResource(R.string.find_project), "project-search", query) { query = it }
                TabRowWithContour(tabs = listOf(stringResource(R.string.all_lang), "Java", "Kotlin", "C/C++"), selectedTabIndex = filter, onTabSelected = { filter = it }, modifier = Modifier.fillMaxWidth())
                val search = query.trim()
                val docs = library.documents.filter {
                    val matches = when (filter) {
                        1 -> it.language == Language.JAVA
                        2 -> it.language == Language.KOTLIN
                        3 -> it.language.nativeCode()
                        else -> true
                    }
                    matches && (it.title.contains(search, true) || it.entry.contains(search, true))
                }
                Group(stringResource(R.string.projects)) {
                    docs.forEach { doc -> DocumentRow(doc, doc.id in library.builds) { edit(doc.id) } }
                    if (docs.isEmpty() && library.loaded) BasicComponent(title = stringResource(R.string.empty_filter))
                }
                Group(stringResource(R.string.ui_resources)) {
                    Destination(stringResource(R.string.prebuilt_dartplant), summary = stringResource(R.string.prebuilt_summary), icon = MiuixIcons.Symbol.FilePackage) { navigate(Page.Prebuilt) }
                    Destination(stringResource(R.string.import_dexs), summary = stringResource(R.string.import_dexs_summary)) { control(ControlSection.Deployment) }
                }
            }

            Tab.Run -> {
                Group(stringResource(R.string.run_environment)) {
                    Destination(stringResource(R.string.app_scope), summary = framework?.getStringArrayList("scope")?.joinToString(), icon = ControlSection.Scope.icon) { control(ControlSection.Scope) }
                    Destination(stringResource(R.string.target_process), summary = targets?.let { stringResource(R.string.online_count, it.size) } ?: stringResource(R.string.ui_unknown), icon = ControlSection.Connection.icon) { control(ControlSection.Connection) }
                }
                Group(stringResource(R.string.runtime)) {
                    for (section in listOf(ControlSection.Deployment, ControlSection.Session, ControlSection.Startup, ControlSection.Inspection, ControlSection.Reload)) {
                        Destination(stringResource(section.title), icon = section.icon) { control(section) }
                    }
                    Destination(stringResource(R.string.deployment_history), icon = MiuixIcons.Symbol.Layers) { navigate(Page.History) }
                }
            }

            Tab.Settings -> {
                AppearanceGroup { themeMenu = it }
                Group(stringResource(R.string.ui_editing)) {
                    Destination(stringResource(R.string.ui_editor), summary = stringResource(R.string.ui_font) + " · " + stringResource(R.string.ui_wrap), icon = MiuixIcons.Symbol.Document) { navigate(Page.EditorPreferences) }
                }
                Group(stringResource(R.string.build_tools)) {
                    Destination(stringResource(R.string.ui_cache), summary = "Java 17 · Kotlin 2.5 · Clang 21", icon = MiuixIcons.Symbol.Folder) { navigate(Page.Storage) }
                    Destination(stringResource(R.string.compiler_plugin), summary = stringResource(R.string.compiler_plugin_entry), icon = MiuixIcons.Symbol.FilePackage, onClick = compilerPlugin)
                }
                Group(stringResource(R.string.services)) {
                    Destination(stringResource(R.string.mcp_title), summary = stringResource(R.string.mcp_summary), icon = MiuixIcons.Symbol.Link, modifier = Modifier.testTag("mcp"), onClick = mcp)
                }
                Group(stringResource(R.string.application)) {
                    Destination(stringResource(R.string.ui_licenses), icon = MiuixIcons.Symbol.Document) { navigate(Page.Licenses) }
                    Destination(stringResource(R.string.about_app), summary = BuildConfig.VERSION_NAME, icon = MiuixIcons.Symbol.Info) { navigate(Page.About) }
                }
            }
        }
        if ((tab == Tab.Run || tab == Tab.Home) && sessions.isNotEmpty()) {
            Group(stringResource(R.string.active_runs)) {
                library.documents.filter { it.id in sessions }.forEach { doc ->
                    Destination(doc.title, summary = sessions[doc.id]) { manage(doc.id) }
                }
            }
        }
        if (tab != Tab.Settings && library.error != null) Readout(library.error)
    }
}

@Composable
private fun StatusCard(info: Bundle?, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val connected = info?.getString("code") == "OK"
    val label = when {
        info == null -> stringResource(R.string.framework_checking)
        connected -> stringResource(R.string.framework_connected)
        else -> stringResource(R.string.framework_disconnected)
    }
    val detail = if (connected) {
        val count = info.getStringArrayList("scope")?.size ?: 0
        "${info.getString("message")}  ·  API ${info.getInt("api")}\n" + pluralStringResource(R.plurals.scoped_app_count, count, count) + (info.getParcelableArrayList<Bundle>("targets")?.let { " · " + stringResource(R.string.online_count, it.size) } ?: "")
    } else {
        stringResource(R.string.framework_hint)
    }
    Card(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        colors = CardDefaults.defaultColors(color = colors.primary, contentColor = colors.onPrimary),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().drawBehind {
                val center = Offset(size.width - 62.dp.toPx(), size.height / 2f)
                for (radius in listOf(47, 69, 92)) {
                    drawCircle(colors.onPrimary.copy(alpha = 0.12f), radius.dp.toPx(), center, style = Stroke(width = 1.dp.toPx()))
                }
            }.padding(start = 22.dp, end = 10.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(label, style = MiuixTheme.textStyles.title2, color = colors.onPrimary)
                Text(detail, style = MiuixTheme.textStyles.body2, color = colors.onPrimary)
            }
            Image(painterResource(R.drawable.meow_foreground), null, Modifier.size(104.dp), colorFilter = ColorFilter.tint(colors.onPrimary))
        }
    }
}

@Composable
private fun AppearanceGroup(onExpandedChange: (Boolean) -> Unit) {
    val prefs = LocalAppearance.current
    val shaders = isRuntimeShaderSupported()
    val modes = ColorSchemeMode.entries
    Group(stringResource(R.string.appearance)) {
        GlassDropdownPreference(
            title = stringResource(R.string.theme),
            items = stringArrayResource(R.array.theme_options).toList(),
            selectedIndex = modes.indexOf(prefs.mode),
            onSelectedIndexChange = { prefs.changeMode(modes[it]) },
            backdrop = LocalPageBackdrop.current,
            onExpandedChange = onExpandedChange,
        )
        SwitchPreference(
            title = stringResource(R.string.blur),
            summary = if (shaders) stringResource(R.string.blur_summary) else stringResource(R.string.blur_unsupported),
            checked = shaders && prefs.blur,
            enabled = shaders,
            onCheckedChange = prefs::changeBlur,
        )
        SwitchPreference(title = stringResource(R.string.smooth_corners), checked = prefs.smooth, onCheckedChange = prefs::changeSmooth)
    }
}

@Composable
internal fun AboutPage(active: Boolean, back: () -> Unit) {
    ScopePage(stringResource(R.string.about), onBack = back, active = active) {
        Column(Modifier.fillMaxWidth().padding(vertical = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(painterResource(R.drawable.meow_scope), null, Modifier.size(88.dp))
            Text(stringResource(R.string.app_name), style = MiuixTheme.textStyles.title2, modifier = Modifier.padding(vertical = 6.dp))
            Caption(BuildConfig.VERSION_NAME)
        }
        Group(stringResource(R.string.device_info)) {
            BasicComponent(title = Build.MODEL, summary = "Android ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}")
            BasicComponent(title = stringResource(R.string.architectures), summary = Build.SUPPORTED_ABIS.joinToString())
        }
        Group(stringResource(R.string.components)) {
            BasicComponent(title = stringResource(R.string.compilers), summary = "Java 17 · Kotlin 2.5 · Clang 21")
            BasicComponent(title = stringResource(R.string.user_interface), summary = "Jetpack Compose · Miuix")
        }
    }
}
