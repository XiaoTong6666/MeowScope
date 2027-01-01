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

import android.content.Context
import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.xiaotong6666.meowscope.R
import io.github.xiaotong6666.meowscope.ui.Action
import io.github.xiaotong6666.meowscope.ui.ConfirmDialog
import io.github.xiaotong6666.meowscope.ui.DialogAction
import io.github.xiaotong6666.meowscope.ui.Group
import io.github.xiaotong6666.meowscope.ui.LocalPageBackdrop
import io.github.xiaotong6666.meowscope.ui.Readout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import java.io.File

internal data class EditorOptions(
    val theme: Int = 0,
    val size: Int = 15,
    val indent: Int = 4,
    val wrap: Boolean = true,
    val numbers: Boolean = true,
    val completion: Boolean = true,
    val symbols: Boolean = true,
) {
    companion object {
        val sizes = listOf(12, 14, 15, 16, 18, 20, 24)
        val indents = listOf(2, 4, 8)
        fun load(context: Context) = with(context.getSharedPreferences("editor", 0)) {
            EditorOptions(getInt("theme", 0).coerceIn(0, 2), getInt("size", 15).takeIf { it in sizes } ?: 15, getInt("indent", 4).takeIf { it in indents } ?: 4, getBoolean("wrap", true), getBoolean("numbers", true), getBoolean("completion", true), getBoolean("symbols", true))
        }
    }

    fun save(context: Context) {
        context.getSharedPreferences("editor", 0).edit().putInt("theme", theme).putInt("size", size).putInt("indent", indent)
            .putBoolean("wrap", wrap).putBoolean("numbers", numbers).putBoolean("completion", completion).putBoolean("symbols", symbols).apply()
    }
}

@Composable
internal fun EditorPreferences() {
    val context = LocalContext.current
    var options by remember { mutableStateOf(EditorOptions.load(context)) }
    fun change(value: EditorOptions) {
        value.save(context)
        options = value
    }
    Group(stringResource(R.string.appearance)) {
        GlassDropdownPreference(title = stringResource(R.string.ui_theme), items = listOf(stringResource(R.string.ui_system), stringResource(R.string.ui_light), stringResource(R.string.ui_dark)), selectedIndex = options.theme, onSelectedIndexChange = { change(options.copy(theme = it)) }, backdrop = LocalPageBackdrop.current)
        GlassDropdownPreference(title = stringResource(R.string.ui_font), items = EditorOptions.sizes.map { "$it sp" }, selectedIndex = EditorOptions.sizes.indexOf(options.size), onSelectedIndexChange = { change(options.copy(size = EditorOptions.sizes[it])) }, backdrop = LocalPageBackdrop.current)
        SwitchPreference(title = stringResource(R.string.ui_numbers), checked = options.numbers, onCheckedChange = { change(options.copy(numbers = it)) })
        SwitchPreference(title = stringResource(R.string.ui_wrap), checked = options.wrap, onCheckedChange = { change(options.copy(wrap = it)) })
    }
    Group(stringResource(R.string.ui_tools)) {
        GlassDropdownPreference(title = stringResource(R.string.ui_indent), items = EditorOptions.indents.map { it.toString() }, selectedIndex = EditorOptions.indents.indexOf(options.indent), onSelectedIndexChange = { change(options.copy(indent = EditorOptions.indents[it])) }, backdrop = LocalPageBackdrop.current)
        SwitchPreference(title = stringResource(R.string.ui_completion), checked = options.completion, onCheckedChange = { change(options.copy(completion = it)) })
        SwitchPreference(title = stringResource(R.string.ui_symbols), checked = options.symbols, onCheckedChange = { change(options.copy(symbols = it)) })
    }
}

@Composable
internal fun StorageSettings() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var projects by remember { mutableStateOf("…") }
    var cache by remember { mutableStateOf("…") }
    LaunchedEffect(busy) {
        if (busy) return@LaunchedEffect
        val sizes = withContext(Dispatchers.IO) {
            fun size(dir: File) = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            size(File(context.filesDir, "scripts-v1")) to CompilationManager.get(context).cacheDirectories().sumOf { size(it) }
        }
        projects = Formatter.formatFileSize(context, sizes.first)
        cache = Formatter.formatFileSize(context, sizes.second)
    }
    Group(stringResource(R.string.components)) {
        BasicComponent(title = stringResource(R.string.compilers), summary = "Java 17 · Kotlin 2.5 · Clang 21")
        BasicComponent(title = stringResource(R.string.ui_docs), summary = projects)
        Action(stringResource(R.string.ui_cache_clear), summary = cache, enabled = !busy) { confirm = true }
    }
    error?.let { Readout(it) }
    ConfirmDialog(
        confirm,
        stringResource(R.string.ui_cache_clear),
        stringResource(R.string.ui_cache_note),
        confirm = DialogAction(stringResource(R.string.ui_clear)) {
            confirm = false
            busy = true
            scope.launch {
                error = withContext(Dispatchers.IO) { runCatching { CompilationManager.get(context).clearCache() }.exceptionOrNull()?.message }
                busy = false
            }
        },
        dismiss = { confirm = false },
    )
}

@Composable
internal fun LicenseNotices() {
    val context = LocalContext.current
    var notice by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        notice = withContext(Dispatchers.IO) { context.assets.open("notices/sora-editor.txt").bufferedReader().use { it.readText() } }
    }
    Group(stringResource(R.string.components)) {
        BasicComponent(title = "Miuix", summary = "Apache License 2.0 · compose-miuix-ui contributors")
        BasicComponent(title = "Sora Editor", summary = "LGPL 2.1+ · Rosemoe")
    }
    Readout(notice)
}
