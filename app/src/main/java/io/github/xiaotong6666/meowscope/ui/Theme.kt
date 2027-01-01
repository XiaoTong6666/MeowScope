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

package io.github.xiaotong6666.meowscope.ui

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

internal class Appearance(context: Context) {
    private val storage = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh() }

    var mode by mutableStateOf(ColorSchemeMode.System)
        private set
    var smooth by mutableStateOf(true)
        private set
    var blur by mutableStateOf(true)
        private set

    init {
        refresh()
    }

    private fun refresh() {
        mode = ColorSchemeMode.entries.firstOrNull { it.name == storage.getString("mode", null) } ?: ColorSchemeMode.System
        smooth = storage.getBoolean("smooth", true)
        blur = storage.getBoolean("blur", true)
    }

    fun observe() {
        storage.registerOnSharedPreferenceChangeListener(listener)
        refresh()
    }

    fun dispose() = storage.unregisterOnSharedPreferenceChangeListener(listener)

    fun changeMode(value: ColorSchemeMode) = storage.edit { putString("mode", value.name) }
    fun changeSmooth(value: Boolean) = storage.edit { putBoolean("smooth", value) }
    fun changeBlur(value: Boolean) = storage.edit { putBoolean("blur", value) }
}

internal val LocalAppearance = staticCompositionLocalOf<Appearance> { error("Missing appearance") }
internal val LocalPageBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }
internal val LocalDialogFocus = staticCompositionLocalOf<DialogFocus> { error("Missing dialog host") }

internal fun Modifier.record(source: LayerBackdrop?): Modifier = if (source == null) this else layerBackdrop(source)

internal fun ComponentActivity.setScopeContent(content: @Composable () -> Unit) {
    enableEdgeToEdge()
    setContent {
        val settings = remember { Appearance(applicationContext) }
        DisposableEffect(settings) {
            settings.observe()
            onDispose { settings.dispose() }
        }
        val controller = remember(settings.mode) { ThemeController(colorSchemeMode = settings.mode) }
        CompositionLocalProvider(
            LocalSquircleEnabled provides settings.smooth,
            LocalAppearance provides settings,
        ) {
            MiuixTheme(controller = controller) {
                val surface = MiuixTheme.colorScheme.surface
                val bars = remember(window) { WindowCompat.getInsetsController(window, window.decorView) }
                val light = surface.luminance() >= 0.5f
                SideEffect {
                    bars.isAppearanceLightStatusBars = light
                    bars.isAppearanceLightNavigationBars = light
                    if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
                }
                if (Build.VERSION.SDK_INT >= 33) {
                    LaunchedEffect(surface) {
                        val color = surface.toArgb()
                        setTaskDescription(
                            ActivityManager.TaskDescription.Builder()
                                .setPrimaryColor(color)
                                .setBackgroundColor(color)
                                .setStatusBarColor(color)
                                .setNavigationBarColor(color)
                                .build(),
                        )
                    }
                }
                val page = if (settings.blur && isRuntimeShaderSupported()) rememberLayerBackdrop() else null
                val focus = remember { DialogFocus() }
                CompositionLocalProvider(LocalPageBackdrop provides page, LocalDialogFocus provides focus) {
                    // The window overlay host stays outside the recording, including while a dialog exits.
                    Scaffold(containerColor = Color.Transparent, contentWindowInsets = WindowInsets(0)) { _ ->
                        Box(Modifier.fillMaxSize().then(focus.background).record(page)) {
                            content()
                        }
                    }
                }
            }
        }
    }
}
