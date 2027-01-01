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

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.xiaotong6666.meowscope.R
import io.github.xiaotong6666.meowscope.control.ControlState
import io.github.xiaotong6666.meowscope.control.TargetLogPage
import io.github.xiaotong6666.meowscope.editor.ScriptLibrary.Document
import io.github.xiaotong6666.meowscope.ui.Action
import io.github.xiaotong6666.meowscope.ui.BarButton
import io.github.xiaotong6666.meowscope.ui.Caption
import io.github.xiaotong6666.meowscope.ui.ConfirmDialog
import io.github.xiaotong6666.meowscope.ui.Destination
import io.github.xiaotong6666.meowscope.ui.DialogAction
import io.github.xiaotong6666.meowscope.ui.Field
import io.github.xiaotong6666.meowscope.ui.Group
import io.github.xiaotong6666.meowscope.ui.LocalDialogFocus
import io.github.xiaotong6666.meowscope.ui.LocalPageBackdrop
import io.github.xiaotong6666.meowscope.ui.PrimaryButton
import io.github.xiaotong6666.meowscope.ui.Readout
import io.github.xiaotong6666.meowscope.ui.ScopePage
import io.github.xiaotong6666.meowscope.ui.setScopeContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.json.JSONArray
import org.json.JSONException
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.FilePackage
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.Pause
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.icon.symbol.Redo
import top.yukonga.miuix.kmp.icon.symbol.Save
import top.yukonga.miuix.kmp.icon.symbol.Undo
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.rememberNavController
import top.yukonga.miuix.kmp.nav.core.rememberNavSystemCornerRadius
import top.yukonga.miuix.kmp.preference.CheckboxPreference
import top.yukonga.miuix.kmp.symbol.Symbol
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Serializable
private sealed interface EditorPage : NavKey {
    @Serializable data object Code : EditorPage

    @Serializable data object Attachments : EditorPage

    @Serializable data object HookTemplate : EditorPage

    @Serializable data object CodeEditor : EditorPage

    @Serializable data object Properties : EditorPage

    @Serializable data object Settings : EditorPage
}

internal class EditorScreen {
    var document by mutableStateOf<Document?>(null)
    var name by mutableStateOf("")
    var entry by mutableStateOf("")
    private var code = Content()
    private var snapshot = ""
    private var version = code.documentVersion
    private var preview by mutableStateOf("")
    private var currentView: CodeEditor? = null
    private var left = 0
    private var right = 0
    private var scrollX = 0
    private var scrollY = 0
    private var modified by mutableStateOf(false)
    var panel by mutableStateOf(-1)
    var lastFailure = ""
    var deploying by mutableStateOf(false)
    var foreground by mutableStateOf(false)
    var buildTime by mutableStateOf(0L)
    var source: String
        get() {
            if (version != code.documentVersion) {
                snapshot = code.toString()
                version = code.documentVersion
            }
            return snapshot
        }
        set(value) {
            if (source != value) {
                code = Content(value)
                snapshot = value
                version = code.documentVersion
                currentView?.setText(code, true, null)
                left = 0
                right = 0
                scrollX = 0
                scrollY = 0
            }
            preview = value
            modified = document?.let { it.source != value } ?: false
        }

    private fun capture(view: CodeEditor) {
        left = view.cursor.left
        right = view.cursor.right
        scrollX = view.offsetX
        scrollY = view.offsetY
        preview = source
        modified = preview != document?.source
    }

    fun saveState(state: Bundle) {
        currentView?.let(::capture)
        state.putIntArray("position", intArrayOf(left, right, scrollX, scrollY))
        state.putInt("panel", panel)
        state.putString("lastFailure", lastFailure)
        state.putString("output", output.takeLast(8192))
        state.putLong("elapsed", buildTime)
    }

    fun restore(state: Bundle?) {
        state ?: return
        state.getIntArray("position")?.let {
            left = it[0]
            right = it[1]
            scrollX = it[2]
            scrollY = it[3]
        }
        panel = state.getInt("panel", -1)
        lastFailure = state.getString("lastFailure", "")
        output = state.getString("output", "")
        buildTime = state.getLong("elapsed")
    }

    fun saved() {
        modified = false
        preview = source
    }

    var busy by mutableStateOf(false)
    var canCancel by mutableStateOf(false)
    var compiling by mutableStateOf(false)
    var importing by mutableStateOf(false)
    private var targetName by mutableStateOf("")
    var targetInstance by mutableStateOf("")
    var output by mutableStateOf("")
    var progress by mutableStateOf("")
    var failure by mutableStateOf<String?>(null)
    var nativeStatus by mutableStateOf("")

    fun attach(activity: ScriptEditorActivity) {
        activity.setScopeContent {
            val saved = document
            LaunchedEffect(targetInstance, foreground) {
                if (!foreground) return@LaunchedEffect
                val instance = targetInstance
                targetName = if (instance.isBlank()) {
                    ""
                } else {
                    withContext(Dispatchers.IO) {
                        runCatching { ControlState.get(activity.applicationContext).inventory().getParcelableArrayList<Bundle>("targets").orEmpty().firstOrNull { it.getString("instance") == instance }?.getString("process") }.getOrNull() ?: activity.getString(R.string.offline_target)
                    }
                }
            }
            val nav = rememberNavController<EditorPage>(EditorPage.Code)
            var firstLaunch by rememberSaveable { mutableStateOf(true) }
            LaunchedEffect(nav) {
                if (firstLaunch && activity.intent.getBooleanExtra("nativeLibraries", false)) nav.push(EditorPage.Attachments)
                firstLaunch = false
            }
            val radius = if (remember(LocalConfiguration.current) { activity.isInMultiWindowMode }) 0.dp else rememberNavSystemCornerRadius()
            if (saved == null) {
                ScopePage(stringResource(R.string.script_editor), onBack = activity::finish) { Readout(failure.orEmpty()) }
            } else {
                NavDisplay(navController = nav, effects = remember(radius) { NavDisplayEffects(cornerClipRadius = radius, blockInputDuringTransition = true) }) {
                    entry<EditorPage.Code> {
                        Editor(
                            activity = activity,
                            doc = saved,
                            active = nav.backStack.last() == EditorPage.Code,
                            openAttachments = {
                                if (nav.backStack.last() == EditorPage.Code) nav.push(EditorPage.Attachments)
                            },
                            openProperties = {
                                if (nav.backStack.last() == EditorPage.Code) nav.push(EditorPage.Properties)
                            },
                            openCodeEditor = {
                                if (nav.backStack.last() == EditorPage.Code) nav.push(EditorPage.CodeEditor)
                            },
                        )
                    }
                    entry<EditorPage.Attachments> {
                        Attachments(activity, saved, nav.backStack.last() == EditorPage.Attachments) {
                            if (nav.backStack.last() == EditorPage.Attachments) nav.pop()
                        }
                    }
                    entry<EditorPage.HookTemplate> {
                        HookTemplatePreview(activity, saved, nav.backStack.last() == EditorPage.HookTemplate) {
                            if (nav.backStack.last() == EditorPage.HookTemplate) nav.pop()
                        }
                    }
                    entry<EditorPage.Properties> {
                        ScopePage(stringResource(R.string.ui_properties), active = nav.backStack.last() == EditorPage.Properties, onBack = { nav.pop() }) {
                            Field(stringResource(R.string.script_name), "title", name, limit = 80) {
                                name = it
                                failure = null
                            }
                            if (!saved.language.nativeCode()) {
                                Field(stringResource(R.string.entry_class), "entry", entry, limit = 200) {
                                    entry = it
                                    failure = null
                                }
                            }
                            failure?.let { Readout(it) }
                            PrimaryButton(stringResource(R.string.save_source), Modifier.fillMaxWidth()) { if (activity.save()) nav.pop() }
                            Group(stringResource(R.string.ui_build)) {
                                BasicComponent(title = stringResource(if (saved.language.nativeCode()) R.string.generated_entry else R.string.entry_class), summary = saved.entry)
                                BasicComponent(title = stringResource(R.string.ui_id), summary = saved.scriptId())
                                if (saved.artifactHash.isNotBlank()) BasicComponent(title = "SHA-256", summary = saved.artifactHash)
                                if (saved.language.nativeCode()) BasicComponent(title = saved.language.label, summary = stringResource(R.string.native_source_hint))
                            }
                        }
                    }
                    entry<EditorPage.Settings> {
                        ScopePage(stringResource(R.string.ui_editor), active = nav.backStack.last() == EditorPage.Settings, onBack = { nav.pop() }) { EditorPreferences() }
                    }
                    entry<EditorPage.CodeEditor> {
                        Workspace(activity, saved, nav.backStack.last() == EditorPage.CodeEditor, open = {
                            if (nav.backStack.last() == EditorPage.CodeEditor) {
                                currentView?.let(::capture)
                                nav.push(it)
                            }
                        }) {
                            if (nav.backStack.last() == EditorPage.CodeEditor) nav.pop()
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Editor(
        activity: ScriptEditorActivity,
        doc: Document,
        active: Boolean,
        openAttachments: () -> Unit,
        openProperties: () -> Unit,
        openCodeEditor: () -> Unit,
    ) {
        val dirty = name != doc.title || entry != doc.entry || preview != doc.source
        var menu by remember { mutableStateOf(false) }
        val focus = LocalDialogFocus.current
        val delete = remember { FocusRequester() }
        val reload = remember { FocusRequester() }
        var leave by remember { mutableStateOf(false) }
        var reread by remember { mutableStateOf(false) }
        var deleting by remember { mutableStateOf(false) }
        fun back() {
            if (active) {
                if (dirty) leave = true else activity.finish()
            }
        }
        BackHandler(enabled = active, onBack = ::back)
        ScopePage(
            name.ifBlank { activity.title.toString() },
            active = active,
            onBack = ::back,
            actions = {
                if (dirty) BarButton(MiuixIcons.Symbol.Save, stringResource(R.string.save_source), Modifier.testTag("save")) { activity.save() }
                BarButton(MiuixIcons.Symbol.More, stringResource(R.string.ui_more)) { menu = true }
            },
        ) {
            Group(stringResource(R.string.source_language, doc.language.label)) {
                Destination(stringResource(R.string.ui_properties), summary = if (doc.language.nativeCode()) doc.language.label else doc.entry, onClick = openProperties)
            }
            CodePreview(
                preview,
                Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 300.dp)
                    .testTag("source").clickable(onClick = openCodeEditor).verticalScroll(rememberScrollState()),
            )
            val state = when {
                dirty -> stringResource(R.string.unsaved_changes)
                remember(doc) { doc.compiled() } -> stringResource(R.string.source_compiled)
                else -> stringResource(R.string.source_saved)
            }
            Caption(failure ?: listOf(state, progress).filter(String::isNotBlank).joinToString("\n"), Modifier.padding(horizontal = 16.dp).testTag("status"))
            if (compiling) {
                Button(onClick = activity::cancelCompilation, modifier = Modifier.fillMaxWidth(), enabled = canCancel, colors = ButtonDefaults.buttonColorsPrimary()) {
                    Symbol(MiuixIcons.Symbol.Pause, stringResource(R.string.cancel_compile), Modifier.size(24.dp), tint = MiuixTheme.colorScheme.onPrimary)
                }
            } else {
                PrimaryButton(stringResource(R.string.save_compile), Modifier.fillMaxWidth(), enabled = !busy && !importing && !deploying, onClick = activity::compile)
            }
            if (!dirty && doc.diagnostics != "[]") {
                Group(stringResource(R.string.ui_problems)) {
                    Destination(stringResource(R.string.diagnostics)) {
                        panel = 0
                        openCodeEditor()
                    }
                }
            }
            Group(stringResource(R.string.runtime)) {
                Destination(stringResource(R.string.select_deploy_stop), summary = targetName.ifBlank { null }, enabled = !dirty && !importing && !deploying, onClick = activity::deploy)
            }
            Group(stringResource(R.string.ui_resources)) {
                Destination(stringResource(R.string.attachments), summary = pluralStringResource(R.plurals.attachment_count, doc.nativeLibraries.size, doc.nativeLibraries.size), icon = MiuixIcons.Symbol.FilePackage, modifier = Modifier.testTag("attachments"), onClick = openAttachments)
            }
        }
        ToolSheet(menu, { menu = false }, stringResource(R.string.document)) {
            Destination(stringResource(R.string.ui_properties)) {
                menu = false
                openProperties()
            }
            Action(stringResource(R.string.ui_duplicate), enabled = !importing && !deploying) {
                menu = false
                activity.duplicate()
            }
            Action(stringResource(R.string.reload_saved_source), Modifier.focusRequester(reload)) {
                menu = false
                if (dirty) {
                    focus.rememberTrigger(null)
                    reread = true
                } else {
                    activity.reload()
                }
            }
            Action(stringResource(R.string.delete_script), Modifier.focusRequester(delete).testTag("delete-document:" + doc.id), enabled = !importing && !deploying, destructive = true) {
                menu = false
                focus.rememberTrigger(null)
                deleting = true
            }
        }
        ConfirmDialog(
            leave,
            stringResource(R.string.unsaved_source),
            stringResource(R.string.save_before_leaving),
            confirm = DialogAction(stringResource(R.string.save_and_return)) {
                leave = false
                if (activity.save()) activity.finish()
            },
            dismiss = { leave = false },
            cancel = stringResource(R.string.keep_editing),
            extra = DialogAction(stringResource(R.string.discard_changes), true, activity::finish),
        )
        ConfirmDialog(
            reread,
            stringResource(R.string.reload_source_title),
            stringResource(R.string.reload_source_prompt),
            confirm = DialogAction(stringResource(R.string.reload_source), true) {
                reread = false
                activity.reload()
            },
            dismiss = { reread = false },
        )
        DeleteDialog(doc, deleting, { deleting = false }, activity::finish)
    }

    @Composable
    private fun HookTemplatePreview(
        activity: ScriptEditorActivity,
        doc: Document,
        active: Boolean,
        back: () -> Unit,
    ) {
        val scroll = rememberScrollState()
        ScopePage(stringResource(R.string.hook_template_title), onBack = back, active = active) {
            Caption(
                stringResource(R.string.hook_template_preview_hint),
                Modifier.padding(horizontal = 16.dp),
            )
            CodePreview(
                ScriptLibrary.hookTemplate(doc.language),
                Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(scroll),
            )
            PrimaryButton(
                stringResource(R.string.insert_hook_template),
                Modifier.fillMaxWidth(),
                onClick = {
                    activity.insertHookTemplate()
                    back()
                },
            )
        }
    }

    @Composable
    private fun ToolSheet(show: Boolean, close: () -> Unit, title: String, content: @Composable () -> Unit) {
        GlassBottomSheet(show = show, onDismissRequest = close, title = title, backdrop = LocalPageBackdrop.current) { padding ->
            Column(Modifier.fillMaxWidth().padding(padding).verticalScroll(rememberScrollState())) { content() }
        }
    }

    private fun selectRange(view: CodeEditor, start: Int, end: Int, reveal: Boolean = true) {
        val first = view.text.indexer.getCharPosition(start.coerceIn(0, view.text.length))
        val last = view.text.indexer.getCharPosition(end.coerceIn(0, view.text.length))
        view.setSelectionRegion(first.line, first.column, last.line, last.column, reveal)
    }

    @Composable
    private fun Workspace(activity: ScriptEditorActivity, doc: Document, active: Boolean, open: (EditorPage) -> Unit, back: () -> Unit) {
        val options = remember(active) { EditorOptions.load(activity) }
        val colors = MiuixTheme.colorScheme
        val dark = options.theme == 2 || (options.theme == 0 && colors.surface.luminance() < 0.5f)
        var tools by remember { mutableStateOf(false) }
        var dialog by rememberSaveable { mutableStateOf(0) }
        var editor by remember { mutableStateOf<CodeEditor?>(null) }
        var undo by remember { mutableStateOf(false) }
        var redo by remember { mutableStateOf(false) }
        var position by remember { mutableStateOf(1 to 1) }
        val density = LocalDensity.current
        val compact = LocalWindowInfo.current.containerSize.width < with(density) { 430.dp.roundToPx() }
        val keyboard = WindowInsets.ime.getBottom(density) > 0
        val canRun = canCancel || (!busy && !importing && !deploying)
        fun run() {
            if (!active || tools || dialog != 0 || !canRun) return
            if (compiling) activity.cancelCompilation() else activity.runBuild()
        }
        fun leave() {
            editor?.let(::capture)
            back()
        }
        BackHandler(enabled = active && !tools && dialog == 0, onBack = ::leave)
        val shortcut = androidx.compose.runtime.rememberUpdatedState { run() }
        DisposableEffect(active) {
            if (active) activity.runShortcut = Runnable { shortcut.value() }
            onDispose { if (active) activity.runShortcut = null }
        }
        Column(Modifier.fillMaxSize().background(colors.surface).safeDrawingPadding().imePadding()) {
            GlassTopAppBar(
                title = (if (modified) "• " else "") + name,
                expandable = false,
                defaultWindowInsetsPadding = false,
                navigationIcon = { BarButton(MiuixIcons.Symbol.ChevronBackward, stringResource(R.string.back), onClick = ::leave) },
                actions = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!compact) {
                            BarButton(MiuixIcons.Symbol.Undo, stringResource(R.string.editor_undo), Modifier.alpha(if (undo) 1f else 0.35f)) { if (undo) editor?.undo() }
                            BarButton(MiuixIcons.Symbol.Redo, stringResource(R.string.editor_redo), Modifier.alpha(if (redo) 1f else 0.35f)) { if (redo) editor?.redo() }
                        }
                        BarButton(MiuixIcons.Symbol.Save, stringResource(R.string.save_source), Modifier.testTag("save")) {
                            if (activity.save()) Toast.makeText(activity, R.string.ui_saved, Toast.LENGTH_SHORT).show()
                        }
                        GlassIconButton(onClick = ::run, inheritTopBarMaterial = false, fill = if (canRun) colors.primary else colors.surfaceVariant) {
                            Symbol(symbol = if (compiling) MiuixIcons.Symbol.Pause else MiuixIcons.Symbol.Play, contentDescription = stringResource(if (compiling) R.string.cancel_compile else R.string.editor_run), tint = if (canRun) colors.onPrimary else colors.disabledOnSurface, modifier = Modifier.size(24.dp))
                        }
                        BarButton(MiuixIcons.Symbol.More, stringResource(R.string.ui_tools)) { tools = true }
                    }
                },
            )
            if (!keyboard) {
                Row(Modifier.fillMaxWidth().clickable(enabled = !busy && !importing && !deploying) { activity.deploy() }.padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(targetName.ifBlank { stringResource(R.string.select_deploy_stop) }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MiuixTheme.textStyles.body2, modifier = Modifier.weight(1f))
                    Symbol(symbol = MiuixIcons.Symbol.ChevronForward, contentDescription = null, tint = colors.onSurfaceVariantSummary, modifier = Modifier.size(18.dp))
                }
            }
            failure?.let { Caption(it, Modifier.padding(horizontal = 12.dp)) }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val available = maxHeight
                Column(Modifier.fillMaxSize()) {
                    key(options, dark) {
                        AndroidView(
                            modifier = Modifier.fillMaxWidth().weight(1f).testTag("codeEditor"),
                            factory = { context ->
                                CodeEditor(context).apply {
                                    val syntax = ScriptLanguage(doc.language, options)
                                    setColorScheme(syntax.scheme(dark))
                                    setTypefaceText(android.graphics.Typeface.MONOSPACE)
                                    setTextSize(options.size.toFloat())
                                    setTabWidth(options.indent)
                                    setLineNumberEnabled(options.numbers)
                                    setWordwrap(options.wrap)
                                    setDisableSoftKbdIfHardKbdAvailable(false)
                                    setEditorLanguage(syntax)
                                    setText(code, true, null)
                                    selectRange(this, this@EditorScreen.left, this@EditorScreen.right, false)
                                    val x = this@EditorScreen.scrollX
                                    val y = this@EditorScreen.scrollY
                                    post {
                                        if (!isReleased && (x != 0 || y != 0)) {
                                            scroller.startScroll(0, 0, x.coerceIn(0, scrollMaxX), y.coerceIn(0, scrollMaxY), 0)
                                            invalidate()
                                        }
                                    }
                                    position = (cursor.rightLine + 1) to (cursor.rightColumn + 1)
                                    undo = canUndo()
                                    redo = canRedo()
                                    subscribeEvent(SelectionChangeEvent::class.java) { event, _ ->
                                        position = (event.right.line + 1) to (event.right.column + 1)
                                    }
                                    subscribeEvent(ContentChangeEvent::class.java) { _, _ ->
                                        if (text.length > 128 * 1024) {
                                            post {
                                                if (!isReleased && text.length > 128 * 1024) {
                                                    if (canUndo()) undo()
                                                    failure = context.getString(R.string.file_too_large)
                                                }
                                            }
                                        }
                                        modified = true
                                        failure = null
                                        post {
                                            if (!isReleased) {
                                                undo = canUndo()
                                                redo = canRedo()
                                                if (!undo || redo) modified = source != document?.source
                                            }
                                        }
                                    }
                                    currentView = this
                                    editor = this
                                }
                            },
                            onRelease = {
                                if (currentView === it) {
                                    capture(it)
                                    currentView = null
                                }
                                it.release()
                            },
                        )
                    }
                    if (keyboard && options.symbols && available > 128.dp) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                            val keys = if (doc.language.nativeCode()) listOf("⇥", "{", "}", "(", ")", ";", "#", "<", ">", "*", "&", "[", "]", "=") else listOf("⇥", "{", "}", "(", ")", ";", ".", "=", "[", "]", ":", "<", ">")
                            keys.forEach { symbol ->
                                Text(
                                    symbol,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.clickable {
                                        editor?.commitText(if (symbol == "⇥") " ".repeat(options.indent) else symbol, false, false)
                                    }.padding(horizontal = 16.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                    if (!keyboard && available > 200.dp) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.ui_position, position.first, position.second), fontSize = 12.sp, color = colors.onSurfaceVariantSummary, modifier = Modifier.weight(1f).clickable { dialog = 2 }.padding(vertical = 6.dp))
                            Text(doc.language.label + " · UTF-8", fontSize = 12.sp, color = colors.onSurfaceVariantSummary)
                            if (compact) {
                                IconButton(enabled = undo, onClick = { editor?.undo() }) { Symbol(MiuixIcons.Symbol.Undo, stringResource(R.string.editor_undo), Modifier.size(22.dp), tint = if (undo) colors.onSurface else colors.disabledOnSurface) }
                                IconButton(enabled = redo, onClick = { editor?.redo() }) { Symbol(MiuixIcons.Symbol.Redo, stringResource(R.string.editor_redo), Modifier.size(22.dp), tint = if (redo) colors.onSurface else colors.disabledOnSurface) }
                            }
                        }
                    }
                    if (available > 108.dp) {
                        Console(activity, doc, active, available * if (keyboard) 0.33f else 0.55f) { row, col ->
                            editor?.let {
                                val line = (row - 1).coerceIn(0, it.text.lineCount - 1)
                                it.setSelection(line, (col - 1).coerceIn(0, it.text.getColumnCount(line)))
                                it.requestFocus()
                            }
                        }
                    }
                }
            }
        }
        ToolSheet(tools, { tools = false }, stringResource(R.string.ui_tools)) {
            if (compact) {
                Action(stringResource(R.string.editor_undo), enabled = undo) {
                    tools = false
                    editor?.undo()
                }
                Action(stringResource(R.string.editor_redo), enabled = redo) {
                    tools = false
                    editor?.redo()
                }
            }
            Action(stringResource(R.string.ui_find_replace)) {
                tools = false
                dialog = 1
            }
            Action(stringResource(R.string.ui_goto)) {
                tools = false
                dialog = 2
            }
            if (!doc.language.nativeCode()) {
                Destination(stringResource(R.string.hook_template)) {
                    tools = false
                    open(EditorPage.HookTemplate)
                }
            }
            Action(stringResource(R.string.ui_format)) {
                tools = false
                val formatted = ScriptLanguage(doc.language, options).reindent(source)
                if (formatted.length > 128 * 1024) {
                    failure = activity.getString(R.string.file_too_large)
                } else if (formatted != source) {
                    code.replace(0, code.length, formatted)
                }
            }
            Action(stringResource(R.string.ui_compile), enabled = !busy && !importing && !deploying) {
                tools = false
                panel = 1
                activity.compile()
            }
            Destination(stringResource(R.string.ui_properties)) {
                tools = false
                open(EditorPage.Properties)
            }
            Destination(stringResource(R.string.ui_editor)) {
                tools = false
                open(EditorPage.Settings)
            }
        }
        var find by rememberSaveable { mutableStateOf("") }
        var replacement by rememberSaveable { mutableStateOf("") }
        var number by rememberSaveable { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        fun close() {
            dialog = 0
            error = null
        }
        fun match(replace: Boolean) {
            val view = editor ?: return
            if (find.isEmpty()) return
            val from = if (replace) view.cursor.left else view.cursor.right
            val index = source.indexOf(find, from).let { if (it < 0) source.indexOf(find) else it }
            if (index < 0) {
                error = activity.getString(R.string.ui_not_found)
                return
            }
            if (replace) {
                if (code.length - find.length + replacement.length > 128 * 1024) {
                    error = activity.getString(R.string.file_too_large)
                    return
                }
                code.replace(index, index + find.length, replacement)
            }
            selectRange(view, index, index + if (replace) replacement.length else find.length)
            close()
        }

        GlassDialog(show = dialog == 1, backdrop = null, onDismissRequest = ::close) {
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.ui_find_replace), style = MiuixTheme.textStyles.title3, modifier = Modifier.padding(horizontal = 40.dp))
                    IconButton(onClick = ::close, modifier = Modifier.align(Alignment.CenterEnd)) {
                        Symbol(MiuixIcons.Symbol.Add, stringResource(R.string.cancel), Modifier.size(20.dp).rotate(45f), tint = colors.onSurfaceVariantSummary)
                    }
                }
                Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Field(stringResource(R.string.ui_find), "find", find) {
                        find = it
                        error = null
                    }
                    Field(stringResource(R.string.ui_replace_with), "replace", replacement) {
                        replacement = it
                        error = null
                    }
                    error?.let { Text(it, color = colors.error, style = MiuixTheme.textStyles.body2) }
                }
                Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val enabled = dialog == 1 && find.isNotEmpty()
                    GlassDialogButton(onClick = { match(true) }, enabled = enabled, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.ui_replace), style = MiuixTheme.textStyles.button)
                    }
                    GlassDialogButton(onClick = { match(false) }, enabled = enabled, role = GlassDialogButtonRole.Primary, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.ui_next), style = MiuixTheme.textStyles.button)
                    }
                }
            }
        }
        GlassDialog(show = dialog == 2, title = stringResource(R.string.ui_goto), backdrop = null, onDismissRequest = ::close) {
            Field(stringResource(R.string.ui_line), "line", number, limit = 8) { number = it }
            Action(stringResource(R.string.ui_goto)) {
                val line = number.toIntOrNull() ?: 0
                if (line in 1..code.lineCount) {
                    close()
                    editor?.setSelection(line - 1, 0)
                } else {
                    error = activity.getString(R.string.ui_invalid_line)
                }
            }
            error?.let { Caption(it) }
            Action(stringResource(R.string.cancel), onClick = ::close)
        }
    }

    @Composable
    private fun Console(activity: ScriptEditorActivity, doc: Document, active: Boolean, maxHeight: androidx.compose.ui.unit.Dp, locate: (Int, Int) -> Unit) {
        val context = activity.applicationContext
        var logs by remember(targetInstance) { mutableStateOf("") }
        var cursor by remember(targetInstance) { mutableStateOf(0L) }
        var logError by remember(targetInstance) { mutableStateOf("") }
        var paused by rememberSaveable(targetInstance) { mutableStateOf(false) }
        var follow by rememberSaveable(targetInstance) { mutableStateOf(true) }
        val scroll = rememberScrollState()
        LaunchedEffect(targetInstance, active, foreground, panel, paused) {
            val instance = targetInstance
            if (panel != 2 || paused || !active || !foreground || instance.isEmpty()) return@LaunchedEffect
            while (true) {
                val page = withContext(Dispatchers.IO) { TargetLogPage.read(context, instance, cursor) }
                logError = if (page.failed()) page.status() else ""
                cursor = page.cursor()
                logs = page.append(context, logs)
                delay(if (page.failed()) 4000 else 1200)
            }
        }
        LaunchedEffect(scroll) {
            snapshotFlow { scroll.isScrollInProgress }.collect { moving ->
                if (!moving && panel == 2) follow = !scroll.canScrollForward
            }
        }
        LaunchedEffect(logs, panel, follow) {
            if (panel == 2 && follow && !scroll.isScrollInProgress) {
                withFrameNanos { }
                scroll.scrollTo(scroll.maxValue)
            }
        }
        val count = remember(doc.diagnostics) { runCatching { JSONArray(doc.diagnostics).length() }.getOrDefault(0) }
        val titles = listOf(stringResource(R.string.ui_problems) + (if (count > 0 && !modified) " $count" else ""), stringResource(R.string.editor_output), stringResource(R.string.editor_logs))
        var height by rememberSaveable { mutableStateOf(148f) }
        val density = LocalDensity.current
        Row(
            Modifier.fillMaxWidth().pointerInput(maxHeight, density) {
                detectVerticalDragGestures { change, amount ->
                    change.consume()
                    if (panel < 0 && amount < 0) panel = 1
                    height = (height.coerceAtMost(maxHeight.value) - amount / density.density).coerceIn(0f, maxHeight.value)
                    if (height < 28f && amount > 0) {
                        panel = -1
                        height = 148f
                    }
                }
            }.padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                titles.forEachIndexed { index, title ->
                    Text(title, color = if (panel == index) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary, style = MiuixTheme.textStyles.body2, modifier = Modifier.clickable { panel = if (panel == index) -1 else index }.padding(horizontal = 10.dp, vertical = 10.dp))
                }
            }
            IconButton(onClick = { panel = if (panel == -1) 1 else -1 }) {
                Symbol(MiuixIcons.Symbol.ChevronForward, stringResource(if (panel == -1) R.string.ui_show_console else R.string.ui_hide_console), Modifier.size(18.dp).rotate(if (panel == -1) -90f else 90f), tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        }
        if (panel < 0) return
        Column(Modifier.fillMaxWidth().height(height.dp.coerceAtMost(maxHeight)).padding(horizontal = 12.dp)) {
            when (panel) {
                0 -> Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (modified) {
                        Caption(stringResource(R.string.ui_issues_changed))
                    } else if (count == 0) {
                        Caption(stringResource(R.string.ui_no_problems))
                    } else {
                        Diagnostics(doc.diagnostics, locate)
                    }
                }

                1 -> Column(Modifier.verticalScroll(rememberScrollState())) {
                    val status = when {
                        deploying -> stringResource(R.string.ui_deploying)
                        compiling -> progress
                        else -> listOf(progress, output).filter { it.isNotBlank() }.joinToString("\n").ifBlank { stringResource(R.string.ui_no_output) }
                    }
                    SelectionContainer { Text(status, fontSize = 13.sp, modifier = Modifier.testTag("build-output")) }
                    if (!compiling && buildTime > 0) Caption(stringResource(R.string.ui_elapsed, buildTime))
                }

                2 -> {
                    if (targetInstance.isNotBlank()) {
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            for ((index, label) in listOf(if (paused) R.string.ui_follow else R.string.ui_pause, R.string.ui_copy, R.string.ui_clear).withIndex()) {
                                Text(
                                    stringResource(label),
                                    color = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier.clickable {
                                        when (index) {
                                            0 -> {
                                                paused = !paused
                                                follow = !paused
                                            }

                                            1 -> context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("logs", logs))

                                            2 -> {
                                                logs = ""
                                                follow = true
                                            }
                                        }
                                    }.padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
                        if (logError.isNotBlank()) Caption(logError)
                        SelectionContainer { Text(logs.ifBlank { stringResource(if (targetInstance.isBlank()) R.string.run_select else R.string.no_logs) }, fontFamily = FontFamily.Monospace, fontSize = 12.sp) }
                    }
                }
            }
        }
    }

    @Composable
    private fun CodePreview(source: String, modifier: Modifier = Modifier) {
        val colors = MiuixTheme.colorScheme
        Card(modifier = modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
            Box {
                Text(
                    remember(source, colors.surface, document?.language) { ScriptLanguage(requireNotNull(document).language, EditorOptions()).preview(source, colors.surface.luminance() < 0.5f) },
                    style = MiuixTheme.textStyles.body2.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                    ),
                    color = colors.onSurface,
                )
            }
        }
    }

    @Composable
    private fun Attachments(activity: ScriptEditorActivity, doc: Document, active: Boolean, back: () -> Unit) {
        ScopePage(stringResource(R.string.attachments), onBack = back, active = active) {
            Group(stringResource(R.string.prebuilt_files)) {
                BasicComponent(title = stringResource(R.string.add_so), summary = stringResource(R.string.add_so_summary))
                if (importing) {
                    Action(stringResource(R.string.cancel_native_import), onClick = activity::cancelImport)
                } else {
                    Action(stringResource(R.string.add_library), onClick = activity::addNative)
                }
            }
            if (nativeStatus.isNotBlank() || failure != null) Readout(failure ?: nativeStatus)
            doc.nativeLibraries.forEach { library ->
                key(library.abi, library.name) {
                    Group(pluralStringResource(R.plurals.library_details, library.size, library.name, library.abi, library.size)) {
                        CheckboxPreference(
                            title = stringResource(R.string.native_entry, library.name),
                            checked = library.entry,
                            enabled = !importing,
                            modifier = Modifier.testTag("native-entry:${library.abi}/${library.name}"),
                            onCheckedChange = { activity.setNativeEntry(library, it) },
                        )
                        Action(stringResource(R.string.copy_loader, library.name), enabled = !importing) { activity.copyLoadCode(library) }
                        Action(stringResource(R.string.remove_library, library.name, library.abi), enabled = !importing, destructive = true) { activity.removeNative(library) }
                    }
                }
            }
            var help by rememberSaveable { mutableStateOf(false) }
            Group(stringResource(R.string.prebuilt_help)) {
                Action(stringResource(R.string.ui_more)) { help = !help }
                if (!help) return@Group
                if (doc.language.nativeCode()) BasicComponent(title = stringResource(R.string.entry_from_source), summary = stringResource(R.string.entry_from_source_detail))
                BasicComponent(title = stringResource(R.string.choose_entry), summary = stringResource(R.string.choose_entry_detail))
                BasicComponent(title = stringResource(R.string.use_loader), summary = stringResource(R.string.use_loader_detail))
            }
        }
    }
}

private data class Diagnostic(val title: String, val message: String, val line: Int, val column: Int)

@Composable
private fun Diagnostics(json: String, locate: (Int, Int) -> Unit) {
    val notes = remember(json) {
        try {
            val array = JSONArray(json)
            List(array.length()) { i ->
                val item = array.getJSONObject(i)
                val line = item.optInt("line", -1)
                val column = item.optInt("column", -1)
                val position = if (line > 0) " · $line:$column" else ""
                Diagnostic("${item.getString("stage")} ${item.getString("severity")}$position", item.getString("message"), line, column)
            }
        } catch (_: JSONException) {
            null
        }
    }
    if (notes == null) {
        Group(stringResource(R.string.diagnostics)) {
            BasicComponent(title = stringResource(R.string.diagnostics_unreadable), summary = stringResource(R.string.recompile))
        }
    } else if (notes.isNotEmpty()) {
        Group(stringResource(R.string.diagnostics)) {
            notes.forEach { note ->
                BasicComponent(
                    title = note.title,
                    summary = note.message,
                    onClick = if (note.line > 0) {
                        { locate(note.line, note.column) }
                    } else {
                        null
                    },
                )
            }
        }
    }
}
