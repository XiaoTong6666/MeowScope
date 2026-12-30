package io.github.xiaotong6666.meowscope.editor

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.analysis.SimpleAnalyzeManager
import io.github.rosemoe.sora.lang.styling.MappedSpans
import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import io.github.rosemoe.sora.widget.schemes.SchemeDarcula
import io.github.xiaotong6666.meowscope.R
import io.github.xiaotong6666.meowscope.control.ControlState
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
import io.github.xiaotong6666.meowscope.ui.PrimaryButton
import io.github.xiaotong6666.meowscope.ui.Readout
import io.github.xiaotong6666.meowscope.ui.ScopePage
import io.github.xiaotong6666.meowscope.ui.setScopeContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.json.JSONArray
import org.json.JSONException
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.FilePackage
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
}

private val codeToken = Regex(
    "//.*$|\\\"(?:\\\\.|[^\\\"\\\\])*\\\"|'(?:\\\\.|[^'\\\\])*'|\\b(package|import|public|private|protected|final|class|interface|void|return|new|override|fun|val|var|object|companion|this|if|else|for|while|when|try|catch|throw|throws|static|int|long|float|double|boolean|bool|char|const|struct|namespace|auto|true|false|null|implements|extends)\\b",
)

private fun highlightCode(source: String, keywordColor: Color, commentColor: Color, stringColor: Color): AnnotatedString = buildAnnotatedString {
    val lines = source.split('\n')
    lines.forEachIndexed { index, line ->
        var cursor = 0
        codeToken.findAll(line).forEach { match ->
            append(line.substring(cursor, match.range.first))
            val color = when {
                match.value.startsWith("//") -> commentColor
                match.value.startsWith('"') || match.value.startsWith('\'') -> stringColor
                else -> keywordColor
            }
            withStyle(SpanStyle(color = color)) { append(match.value) }
            cursor = match.range.last + 1
        }
        append(line.substring(cursor))
        if (index + 1 < lines.size) append('\n')
    }
}

private class ScriptLanguage : EmptyLanguage() {
    private val analyzer = object : SimpleAnalyzeManager<Unit>() {
        override fun analyze(text: StringBuilder, delegate: Delegate<Unit>): Styles {
            val spans = MappedSpans.Builder()
            var lineNumber = 0
            for (line in text.lineSequence()) {
                if (delegate.isCancelled) break
                for (match in codeToken.findAll(line)) {
                    val color = when (match.value.first()) {
                        '/' -> EditorColorScheme.COMMENT
                        '"', '\'' -> EditorColorScheme.LITERAL
                        else -> EditorColorScheme.KEYWORD
                    }
                    spans.addIfNeeded(lineNumber, match.range.first, color.toLong())
                    spans.addIfNeeded(lineNumber, match.range.last + 1, EditorColorScheme.TEXT_NORMAL.toLong())
                }
                lineNumber++
            }
            spans.determine((lineNumber - 1).coerceAtLeast(0))
            return Styles(spans.build())
        }
    }

    override fun getAnalyzeManager() = analyzer
}

internal class EditorScreen {
    var document by mutableStateOf<Document?>(null)
    var name by mutableStateOf("")
    var entry by mutableStateOf("")
    private val code = TextFieldState()
    var source: String
        get() = code.text.toString()
        set(value) {
            if (code.text.toString() != value) code.setTextAndPlaceCursorAtEnd(value)
        }

    var busy by mutableStateOf(false)
    var compiling by mutableStateOf(false)
    var importing by mutableStateOf(false)
    var targetInstance by mutableStateOf("")
    var consoleOpen by mutableStateOf(false)
    var output by mutableStateOf("")
    var progress by mutableStateOf("")
    var failure by mutableStateOf<String?>(null)
    var nativeStatus by mutableStateOf("")

    fun attach(activity: ScriptEditorActivity) {
        activity.setScopeContent {
            val saved = document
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
                            openHookTemplate = {
                                if (nav.backStack.last() == EditorPage.Code) nav.push(EditorPage.HookTemplate)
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
                    entry<EditorPage.CodeEditor> {
                        CodeEditor(activity, saved, nav.backStack.last() == EditorPage.CodeEditor) {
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
        openHookTemplate: () -> Unit,
        openCodeEditor: () -> Unit,
    ) {
        LaunchedEffect(code) {
            snapshotFlow { code.text.toString() }.drop(1).collect { failure = null }
        }
        val dirty = activity.dirty()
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
            activity.title.toString(),
            active = active,
            onBack = ::back,
            actions = { BarButton(MiuixIcons.Symbol.Save, stringResource(R.string.save_source), Modifier.testTag("save")) { activity.save() } },
        ) {
            Field(stringResource(R.string.script_name), "title", name, limit = 80) {
                name = it
                failure = null
            }
            val native = doc.language.nativeCode()
            Field(stringResource(if (native) R.string.generated_entry else R.string.entry_class), "entry", entry, !native, 200) {
                entry = it
                failure = null
            }
            if (native) Caption(stringResource(R.string.native_source_hint), Modifier.padding(horizontal = 16.dp))
            if (native) {
                Action(stringResource(R.string.compiler_plugin), enabled = !busy && !importing) {
                    activity.startActivity(Intent(activity, NativeCompilerPluginActivity::class.java))
                }
            }
            Caption(stringResource(R.string.source_language, doc.language.label), Modifier.padding(horizontal = 16.dp))
            CodePreview(
                source,
                Modifier.fillMaxWidth().heightIn(min = 240.dp, max = 360.dp)
                    .testTag("source").clickable(onClick = openCodeEditor).verticalScroll(rememberScrollState()),
            )
            val state = when {
                dirty -> stringResource(R.string.unsaved_changes)
                doc.compiled() -> stringResource(R.string.source_compiled)
                else -> stringResource(R.string.source_saved)
            }
            Caption(failure ?: listOf(state, progress).filter(String::isNotBlank).joinToString("\n"), Modifier.padding(horizontal = 16.dp).testTag("status"))
            if (compiling) {
                TextButton(stringResource(R.string.cancel_compile), modifier = Modifier.fillMaxWidth(), onClick = activity::cancelCompilation)
            } else {
                PrimaryButton(stringResource(R.string.save_compile), Modifier.fillMaxWidth(), !busy && !importing, activity::compile)
            }
            if (!dirty) {
                Diagnostics(doc.diagnostics) { line, column ->
                    var offset = 0
                    for (i in 1 until line) {
                        val next = source.indexOf('\n', offset)
                        if (next == -1) break
                        offset = next + 1
                    }
                    val end = source.indexOf('\n', offset).let { if (it == -1) source.length else it }
                    code.edit { selection = TextRange(offset + (column - 1).coerceIn(0, end - offset)) }
                    openCodeEditor()
                }
            }
            Group(stringResource(R.string.build_deploy)) {
                Destination(stringResource(R.string.attachments), summary = pluralStringResource(R.plurals.attachment_count, doc.nativeLibraries.size, doc.nativeLibraries.size), icon = MiuixIcons.Symbol.FilePackage, modifier = Modifier.testTag("attachments"), onClick = openAttachments)
                Destination(stringResource(R.string.select_deploy_stop), enabled = !dirty && !importing, onClick = activity::deploy)
            }
            Group(stringResource(R.string.document)) {
                if (!native) {
                    Action(
                        stringResource(R.string.hook_template),
                        summary = stringResource(R.string.hook_template_summary),
                        onClick = openHookTemplate,
                    )
                }
                Action(stringResource(R.string.save_source)) { activity.save() }
                Action(stringResource(R.string.reload_saved_source), Modifier.focusRequester(reload)) {
                    if (dirty) {
                        focus.rememberTrigger(reload)
                        reread = true
                    } else {
                        activity.reload()
                    }
                }
                Action(stringResource(R.string.delete_script), Modifier.focusRequester(delete), enabled = !importing, destructive = true) {
                    focus.rememberTrigger(delete)
                    deleting = true
                }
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
    private fun CodeEditor(activity: ScriptEditorActivity, doc: Document, active: Boolean, back: () -> Unit) {
        val dark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
        var editor by remember { mutableStateOf<CodeEditor?>(null) }
        BackHandler(enabled = active, onBack = back)
        var process by remember(targetInstance) { mutableStateOf("") }
        var logs by remember(targetInstance) { mutableStateOf("") }
        var showLogs by remember { mutableStateOf(false) }
        val context = activity.applicationContext
        LaunchedEffect(targetInstance, active, consoleOpen, showLogs) {
            val instance = targetInstance
            if (instance.isEmpty() || !active) return@LaunchedEffect
            try {
                val state = ControlState.get(context)
                process = withContext(Dispatchers.IO) {
                    state.inventory().getParcelableArrayList<Bundle>("targets").orEmpty()
                        .firstOrNull { it.getString("instance") == instance }?.getString("process").orEmpty()
                }
                if (!consoleOpen || !showLogs || process.isBlank()) return@LaunchedEffect
                var cursor = 0L
                logs = ""
                while (true) {
                    val response = withContext(Dispatchers.IO) {
                        state.route(
                            "logs",
                            Bundle().apply {
                                putString("instance", instance)
                                putLong("cursor", cursor)
                                putInt("limit", 32)
                            },
                        )
                    }
                    if (response.getString("code") != "OK") {
                        logs = response.getString("code").orEmpty()
                        break
                    }
                    response.getParcelableArrayList<Bundle>("lines").orEmpty().forEach {
                        cursor = it.getLong("sequence")
                        logs = (logs + it.getString("text") + "\n").takeLast(16000)
                    }
                    delay(1200)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                logs = e.message.orEmpty()
            }
        }
        fun run() {
            if (!active || busy || importing) return
            showLogs = false
            activity.runBuild()
        }
        DisposableEffect(active) {
            if (active) activity.runShortcut = Runnable { run() }
            onDispose { if (active) activity.runShortcut = null }
        }
        val colors = MiuixTheme.colorScheme
        Column(Modifier.fillMaxSize().background(colors.surface).safeDrawingPadding().imePadding()) {
            GlassTopAppBar(
                title = doc.language.label,
                expandable = false,
                defaultWindowInsetsPadding = false,
                navigationIcon = { BarButton(MiuixIcons.Symbol.ChevronBackward, stringResource(R.string.back), onClick = back) },
                actions = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BarButton(MiuixIcons.Symbol.Undo, stringResource(R.string.editor_undo)) { editor?.undo() }
                        BarButton(MiuixIcons.Symbol.Redo, stringResource(R.string.editor_redo)) { editor?.redo() }
                        BarButton(MiuixIcons.Symbol.Save, stringResource(R.string.save_source)) { activity.save() }
                        GlassIconButton(onClick = ::run, inheritTopBarMaterial = false, fill = if (busy || importing) colors.surfaceVariant else colors.primary) {
                            Symbol(symbol = MiuixIcons.Symbol.Play, contentDescription = stringResource(R.string.editor_run), tint = colors.onPrimary, modifier = Modifier.size(24.dp))
                        }
                    }
                },
            )
            Row(Modifier.fillMaxWidth().clickable(enabled = !busy && !importing) { activity.deploy() }.padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(process.ifBlank { stringResource(R.string.select_deploy_stop) }, maxLines = 1, style = MiuixTheme.textStyles.body2, modifier = Modifier.weight(1f))
                Symbol(symbol = MiuixIcons.Symbol.ChevronForward, contentDescription = null, tint = colors.onSurfaceVariantSummary, modifier = Modifier.size(18.dp))
            }
            failure?.let { Caption(it) }
            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth().testTag("codeEditor"),
                factory = { context ->
                    CodeEditor(context).apply {
                        if (dark) setColorScheme(SchemeDarcula())
                        setTypefaceText(android.graphics.Typeface.MONOSPACE)
                        setTextSize(15f)
                        setWordwrap(true)
                        setDisableSoftKbdIfHardKbdAvailable(false)
                        setEditorLanguage(ScriptLanguage())
                        setText(this@EditorScreen.source)
                        val position = text.indexer.getCharPosition(code.selection.start.coerceAtMost(text.length))
                        setSelection(position.line, position.column)
                        subscribeEvent(ContentChangeEvent::class.java) { _, _ ->
                            if (text.length > 128 * 1024) {
                                post { if (text.length > 128 * 1024) setText(this@EditorScreen.source) }
                                return@subscribeEvent
                            }
                            this@EditorScreen.source = text.toString()
                            failure = null
                        }
                        editor = this
                    }
                },
                onRelease = { it.release() },
            )
            TabRow(
                tabs = listOf(stringResource(R.string.editor_code), stringResource(R.string.editor_output), stringResource(R.string.editor_logs)),
                selectedTabIndex = if (!consoleOpen) {
                    0
                } else if (showLogs) {
                    2
                } else {
                    1
                },
                onTabSelected = {
                    consoleOpen = it != 0
                    showLogs = it == 2
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            )
            if (compiling) TextButton(stringResource(R.string.cancel_compile), onClick = activity::cancelCompilation)
            if (consoleOpen) {
                val scroll = rememberScrollState()
                LaunchedEffect(logs, output, showLogs) { scroll.scrollTo(if (showLogs) scroll.maxValue else 0) }
                Column(Modifier.fillMaxWidth().heightIn(max = 160.dp).verticalScroll(scroll).padding(horizontal = 12.dp)) {
                    if (showLogs) {
                        Text(logs.ifBlank { stringResource(if (process.isBlank()) R.string.run_select else R.string.no_logs) }, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    } else {
                        Text(listOf(progress, output).filter { it.isNotBlank() }.joinToString("\n"), fontSize = 13.sp)
                        if (!activity.dirty() && !compiling) {
                            Diagnostics(doc.diagnostics) { line, column ->
                                editor?.let {
                                    val row = (line - 1).coerceIn(0, it.text.lineCount - 1)
                                    it.setSelection(row, (column - 1).coerceIn(0, it.text.getColumnCount(row)))
                                    it.requestFocus()
                                }
                            }
                        }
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
                    highlightCode(source, colors.primary, colors.onSurfaceVariantSummary, if (colors.surface.luminance() < 0.5f) Color(0xFFA5D6A7) else Color(0xFF226636)),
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
            Group(stringResource(R.string.prebuilt_help)) {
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
