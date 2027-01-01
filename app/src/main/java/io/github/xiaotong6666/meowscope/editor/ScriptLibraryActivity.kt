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
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.xiaotong6666.meowscope.R
import io.github.xiaotong6666.meowscope.compiler.ScriptCompiler.Language
import io.github.xiaotong6666.meowscope.control.ControlActivity
import io.github.xiaotong6666.meowscope.control.ControlSection
import io.github.xiaotong6666.meowscope.control.ControlState
import io.github.xiaotong6666.meowscope.editor.ScriptLibrary.Document
import io.github.xiaotong6666.meowscope.mcp.McpActivity
import io.github.xiaotong6666.meowscope.ui.Action
import io.github.xiaotong6666.meowscope.ui.Caption
import io.github.xiaotong6666.meowscope.ui.ConfirmDialog
import io.github.xiaotong6666.meowscope.ui.Destination
import io.github.xiaotong6666.meowscope.ui.DialogAction
import io.github.xiaotong6666.meowscope.ui.Group
import io.github.xiaotong6666.meowscope.ui.ScopePage
import io.github.xiaotong6666.meowscope.ui.setScopeContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.FilePackage
import top.yukonga.miuix.kmp.icon.symbol.Layers
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.rememberNavController
import top.yukonga.miuix.kmp.nav.core.rememberNavSystemCornerRadius
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.symbol.Symbol

@Serializable
internal sealed interface Page : NavKey {
    @Serializable data object Main : Page

    @Serializable data class Library(val native: Boolean) : Page

    @Serializable data object New : Page

    @Serializable data object Prebuilt : Page

    @Serializable data object History : Page

    @Serializable data object EditorPreferences : Page

    @Serializable data object Storage : Page

    @Serializable data object Licenses : Page

    @Serializable data object About : Page
}

internal data class LibrarySnapshot(
    val documents: List<Document> = emptyList(),
    val records: Map<String, String> = emptyMap(),
    val error: String? = null,
    val builds: Set<String> = emptySet(),
    val deployments: Set<String> = emptySet(),
    val loaded: Boolean = false,
)

class ScriptLibraryActivity : ComponentActivity() {
    private var revision by mutableIntStateOf(0)
    private var opening = false

    override fun onResume() {
        super.onResume()
        opening = false
        revision++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setScopeContent { LibraryHost() }
    }

    private fun edit(id: String, attachments: Boolean = false) {
        if (opening) return
        opening = true
        try {
            startActivity(Intent(this, ScriptEditorActivity::class.java).putExtra("documentId", id).putExtra("nativeLibraries", attachments))
        } catch (failure: RuntimeException) {
            opening = false
            throw failure
        }
    }

    private fun create(language: Language, attachments: Boolean = false) {
        if (opening) return
        try {
            edit(ScriptLibrary.get(this).create(language).id, attachments)
        } catch (failure: Exception) {
            Toast.makeText(this, failure.message, Toast.LENGTH_LONG).show()
        }
    }

    @Composable
    private fun LibraryHost() {
        val initial = if (intent.getBooleanExtra("nativeModules", false)) Page.Library(true) else Page.Main
        val nav = rememberNavController<Page>(initial)
        val radius = if (remember(LocalConfiguration.current) { isInMultiWindowMode }) 0.dp else rememberNavSystemCornerRadius()
        val swipe = if (LocalLayoutDirection.current == LayoutDirection.Rtl) NavSwipeDirection.RightToLeft else NavSwipeDirection.LeftToRight
        var library by remember { mutableStateOf(LibrarySnapshot()) }
        var framework by remember { mutableStateOf<Bundle?>(null) }
        LaunchedEffect(revision) {
            library = withContext(Dispatchers.IO) {
                try {
                    val files = ScriptLibrary.get(applicationContext)
                    val docs = files.list()
                    LibrarySnapshot(docs, files.deletedDeployments(), builds = docs.filter { it.compiled() }.map { it.id }.toSet(), deployments = docs.filter { files.hasDeploymentRecord(it.id) }.map { it.id }.toSet(), loaded = true)
                } catch (e: Exception) {
                    LibrarySnapshot(error = getString(R.string.library_read_failed, e.message))
                }
            }
        }
        LaunchedEffect(revision) {
            framework = withContext(Dispatchers.IO) {
                try {
                    val state = ControlState.get(applicationContext)
                    val info = state.info()
                    if (info.getString("code") == "OK") {
                        runCatching { state.inventory().getParcelableArrayList<Bundle>("targets") }.getOrNull()?.let { info.putParcelableArrayList("targets", it) }
                    }
                    info
                } catch (_: Exception) {
                    Bundle.EMPTY
                }
            }
        }
        fun pop(page: Page) {
            if (nav.backStack.last() == page && !nav.pop()) finish()
        }
        fun push(page: Page, next: Page) {
            if (nav.backStack.last() == page) nav.push(next)
        }
        NavDisplay(
            navController = nav,
            effects = remember(radius) { NavDisplayEffects(cornerClipRadius = radius, blockInputDuringTransition = true) },
        ) {
            entry<Page.Main> {
                MainPage(
                    active = nav.backStack.last() == Page.Main,
                    library = library,
                    framework = framework,
                    navigate = { push(Page.Main, it) },
                    edit = { edit(it) },
                    refresh = { revision++ },
                    control = { section -> openControl(section = section) },
                    manage = { id -> openControl(id, section = ControlSection.Session) },
                    compilerPlugin = { startActivity(Intent(this@ScriptLibraryActivity, NativeCompilerPluginActivity::class.java)) },
                    mcp = { startActivity(Intent(this@ScriptLibraryActivity, McpActivity::class.java)) },
                )
            }
            entry<Page.Library>(swipeDismiss = swipe) { page ->
                ScopePage(stringResource(if (page.native) R.string.native_modules else R.string.library), onBack = { pop(page) }, active = nav.backStack.last() == page) {
                    val docs = library.documents.filter { it.language.nativeCode() == page.native }
                    LanguageGroup(page.native) { if (nav.backStack.last() == page) create(it) }
                    if (page.native) {
                        Group(stringResource(R.string.existing_libraries)) {
                            Destination(stringResource(R.string.prebuilt_dartplant), summary = stringResource(R.string.prebuilt_summary), icon = MiuixIcons.Symbol.FilePackage) {
                                push(page, Page.Prebuilt)
                            }
                        }
                    }
                    Group(stringResource(if (page.native) R.string.my_modules else R.string.my_scripts, docs.size)) {
                        if (docs.isEmpty()) BasicComponent(title = library.error ?: stringResource(if (page.native) R.string.no_modules else R.string.no_scripts))
                        docs.forEach { doc ->
                            key(doc.id) {
                                DocumentRow(doc, doc.id in library.builds) { if (nav.backStack.last() == page) edit(doc.id) }
                            }
                        }
                    }
                }
            }
            entry<Page.New>(swipeDismiss = swipe) { page ->
                ScopePage(stringResource(R.string.new_script), onBack = { pop(page) }, active = nav.backStack.last() == page) {
                    LanguageGroup(false) { if (nav.backStack.last() == page) create(it) }
                    LanguageGroup(true) { if (nav.backStack.last() == page) create(it) }
                }
            }
            entry<Page.Prebuilt>(swipeDismiss = swipe) { page ->
                ScopePage(stringResource(R.string.prebuilt_libraries), onBack = { pop(page) }, active = nav.backStack.last() == page) {
                    Group(stringResource(R.string.deploy_with_script)) {
                        BasicComponent(title = stringResource(R.string.add_attachment), summary = stringResource(R.string.add_attachment_summary))
                        Action(stringResource(R.string.new_kotlin_loader)) { if (nav.backStack.last() == page) create(Language.KOTLIN, true) }
                        Destination(stringResource(R.string.import_dexs), summary = stringResource(R.string.import_dexs_summary)) { openControl(deployment = true) }
                    }
                    Caption(stringResource(R.string.native_update_hint), Modifier.padding(horizontal = 16.dp))
                }
            }
            entry<Page.History>(swipeDismiss = swipe) { page ->
                ScopePage(stringResource(R.string.deployment_history), onBack = { pop(page) }, active = nav.backStack.last() == page) {
                    if (library.deployments.isNotEmpty()) {
                        Group(stringResource(R.string.local_records)) {
                            library.documents.filter { it.id in library.deployments }.forEach { doc ->
                                Destination(doc.title, summary = doc.language.label) { openControl(doc.id, section = ControlSection.Session) }
                            }
                        }
                    }
                    Group(stringResource(R.string.deleted_deployments)) {
                        if (library.records.isEmpty()) BasicComponent(title = stringResource(R.string.no_deployments))
                        library.records.forEach { (id, name) ->
                            Destination(name, summary = stringResource(R.string.deleted_deployment_summary), modifier = Modifier.testTag("deployment-record:$id")) { openControl(id) }
                        }
                    }
                    Caption(stringResource(R.string.deployment_history_hint), Modifier.padding(horizontal = 16.dp))
                }
            }
            entry<Page.EditorPreferences>(swipeDismiss = swipe) { page ->
                ScopePage(stringResource(R.string.ui_editor), active = nav.backStack.last() == page, onBack = { pop(page) }) { EditorPreferences() }
            }
            entry<Page.Storage>(swipeDismiss = swipe) { page ->
                ScopePage(stringResource(R.string.ui_cache), active = nav.backStack.last() == page, onBack = { pop(page) }) { StorageSettings() }
            }
            entry<Page.Licenses>(swipeDismiss = swipe) { page ->
                ScopePage(stringResource(R.string.ui_licenses), active = nav.backStack.last() == page, onBack = { pop(page) }) { LicenseNotices() }
            }
            entry<Page.About>(swipeDismiss = swipe) { page -> AboutPage(active = nav.backStack.last() == page) { pop(page) } }
        }
    }
}

internal fun Context.openControl(id: String? = null, deployment: Boolean = false, section: ControlSection? = null) {
    startActivity(Intent(this, ControlActivity::class.java).putExtra("section", section?.name).putExtra("openDeployment", deployment).apply { if (id != null) putExtra("documentId", id) })
}

@Composable
private fun LanguageGroup(native: Boolean, create: (Language) -> Unit) {
    Group(stringResource(if (native) R.string.native_toolchain else R.string.script_platform)) {
        Language.values().filter { it.nativeCode() == native }.forEach { language ->
            val title = stringResource(if (native) R.string.create_module else R.string.create_script, language.label)
            Destination(title, icon = MiuixIcons.Symbol.Add, modifier = Modifier.testTag("create-${language.name}")) { create(language) }
        }
    }
}

@Composable
internal fun DestinationHistory(onClick: () -> Unit) {
    Group(stringResource(R.string.history)) {
        Destination(stringResource(R.string.deleted_deployments), icon = MiuixIcons.Symbol.Layers, onClick = onClick)
    }
}

@Composable
internal fun DocumentRow(doc: Document, compiled: Boolean, onClick: () -> Unit) {
    val label = when {
        compiled -> R.string.compiled
        doc.diagnostics.contains("\"ERROR\"") -> R.string.ui_problems
        else -> R.string.not_compiled
    }
    val time = DateUtils.getRelativeTimeSpanString(doc.modified, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
    Destination(doc.title, summary = "${doc.language.label} · ${stringResource(label)} · $time", icon = if (doc.language.nativeCode()) MiuixIcons.Symbol.Layers else MiuixIcons.Symbol.Document, modifier = Modifier.testTag("open-document:${doc.id}"), onClick = onClick)
}

@Composable
internal fun DeleteDialog(doc: Document, show: Boolean, close: () -> Unit, deleted: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var pending by remember { mutableStateOf<Document?>(null) }
    var completed by remember { mutableStateOf(false) }
    if (show && pending == null) pending = doc
    val target = pending ?: return
    val deployed = remember(target) { ScriptLibrary.get(context).hasDeploymentRecord(target.id) }
    val compiling = remember(target) { CompilationManager.get(context).owns(target.id) }
    val message = buildList {
        add(stringResource(R.string.delete_script_message, target.title))
        if (compiling) add(stringResource(R.string.delete_cancels_compile))
        if (deployed) add(stringResource(R.string.delete_keeps_deployment))
    }.joinToString("\n\n")
    ConfirmDialog(
        show,
        stringResource(R.string.delete_script_title),
        message,
        confirm = DialogAction(stringResource(if (deployed) R.string.delete_local_files else R.string.delete), destructive = true) {
            close()
            try {
                CompilationManager.get(context).deleteDocument(target.id, target.editRevision())
                Toast.makeText(context, resources.getString(R.string.script_deleted, target.title), Toast.LENGTH_SHORT).show()
                completed = true
            } catch (e: Exception) {
                Toast.makeText(context, resources.getString(R.string.delete_failed, e.message), Toast.LENGTH_LONG).show()
            }
        },
        dismiss = close,
        extra = if (!deployed) {
            null
        } else {
            DialogAction(stringResource(R.string.manage_deployments)) {
                close()
                context.openControl(target.id)
            }
        },
        onClosed = {
            pending = null
            if (completed) {
                completed = false
                deleted()
            }
        },
    )
}
