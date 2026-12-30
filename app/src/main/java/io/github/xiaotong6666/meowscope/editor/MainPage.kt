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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.xiaotong6666.meowscope.BuildConfig
import io.github.xiaotong6666.meowscope.R
import io.github.xiaotong6666.meowscope.ui.BarButton
import io.github.xiaotong6666.meowscope.ui.Caption
import io.github.xiaotong6666.meowscope.ui.Destination
import io.github.xiaotong6666.meowscope.ui.Group
import io.github.xiaotong6666.meowscope.ui.LocalAppearance
import io.github.xiaotong6666.meowscope.ui.LocalPageBackdrop
import io.github.xiaotong6666.meowscope.ui.MainPager
import io.github.xiaotong6666.meowscope.ui.Readout
import io.github.xiaotong6666.meowscope.ui.ScopePage
import io.github.xiaotong6666.meowscope.ui.Tab
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.AddCircle
import top.yukonga.miuix.kmp.icon.symbol.FilePackage
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Layers
import top.yukonga.miuix.kmp.icon.symbol.Link
import top.yukonga.miuix.kmp.icon.symbol.MoreConnections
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
    control: (Boolean) -> Unit,
    compilerPlugin: () -> Unit,
    mcp: () -> Unit,
) {
    var themeMenu by remember { mutableStateOf(false) }
    MainPager(
        active = active,
        popupOpen = themeMenu,
        actions = { tab ->
            if (tab == Tab.Home) BarButton(MiuixIcons.Symbol.Refresh, stringResource(R.string.refresh), onClick = refresh)
            if (tab == Tab.Configuration) BarButton(MiuixIcons.Symbol.Add, stringResource(R.string.new_script)) { navigate(Page.New) }
        },
    ) { tab ->
        when (tab) {
            Tab.Home -> {
                StatusCard(framework) { control(false) }
                Group(stringResource(R.string.workspace)) {
                    Destination(stringResource(R.string.new_script), summary = stringResource(R.string.script_languages), icon = MiuixIcons.Symbol.AddCircle, modifier = Modifier.testTag("new-script")) { navigate(Page.New) }
                    val count = library.documents.count { !it.language.nativeCode() }
                    Destination(stringResource(R.string.library), summary = pluralStringResource(R.plurals.script_count, count, count), icon = MiuixIcons.Symbol.Folder, modifier = Modifier.testTag("library")) { navigate(Page.Library(false)) }
                }
                if (library.documents.isNotEmpty()) {
                    Group(stringResource(R.string.recent_documents)) {
                        library.documents.take(3).forEach { doc -> DocumentRow(doc) { edit(doc.id) } }
                    }
                } else {
                    Group(stringResource(R.string.device_info)) {
                        BasicComponent(title = Build.MODEL, summary = "Android ${Build.VERSION.RELEASE}  ·  API ${Build.VERSION.SDK_INT}  ·  ${Build.SUPPORTED_ABIS.first()}")
                    }
                }
            }

            Tab.Configuration -> {
                Group(stringResource(R.string.projects)) {
                    Destination(stringResource(R.string.library), summary = "Java 17 · Kotlin 2.5", icon = MiuixIcons.Symbol.Folder, modifier = Modifier.testTag("library")) { navigate(Page.Library(false)) }
                    Destination(stringResource(R.string.native_modules), summary = stringResource(R.string.native_modules_summary), icon = MiuixIcons.Symbol.Layers, modifier = Modifier.testTag("native-modules")) { navigate(Page.Library(true)) }
                }
                Group(stringResource(R.string.runtime)) {
                    Destination(stringResource(R.string.connections), summary = stringResource(R.string.connections_summary), icon = MiuixIcons.Symbol.MoreConnections, onClick = { control(false) })
                    Destination(stringResource(R.string.import_deploy), summary = stringResource(R.string.import_deploy_summary), icon = MiuixIcons.Symbol.FilePackage, onClick = { control(true) })
                }
                if (library.records.isNotEmpty()) DestinationHistory { navigate(Page.History) }
            }

            Tab.Settings -> {
                AppearanceGroup { themeMenu = it }
                Group(stringResource(R.string.build_tools)) {
                    Destination(stringResource(R.string.compiler_plugin), summary = stringResource(R.string.compiler_plugin_entry), icon = MiuixIcons.Symbol.FilePackage, onClick = compilerPlugin)
                }
                Group(stringResource(R.string.services)) {
                    Destination(stringResource(R.string.mcp_title), summary = stringResource(R.string.mcp_summary), icon = MiuixIcons.Symbol.Link, modifier = Modifier.testTag("mcp"), onClick = mcp)
                }
                Group(stringResource(R.string.application)) {
                    Destination(stringResource(R.string.about_app), summary = BuildConfig.VERSION_NAME, icon = MiuixIcons.Symbol.Info) { navigate(Page.About) }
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
        "${info.getString("message")}  ·  API ${info.getInt("api")}\n" + pluralStringResource(R.plurals.scoped_app_count, count, count)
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
