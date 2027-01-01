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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.xiaotong6666.meowscope.R
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.Symbol
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        SmallTitle(text = title, insideMargin = PaddingValues(horizontal = 16.dp, vertical = 8.dp))
        Card(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
internal fun Destination(
    title: String,
    modifier: Modifier = Modifier,
    summary: String? = null,
    icon: VariableSymbol? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    ArrowPreference(
        title = title,
        summary = summary,
        startAction = if (icon == null) {
            null
        } else {
            { Symbol(icon, null, Modifier.size(26.dp), tint = MiuixTheme.colorScheme.primary) }
        },
        modifier = modifier,
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
internal fun Action(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    summary: String? = null,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val color = when {
        !enabled -> MiuixTheme.colorScheme.disabledOnSurface
        destructive -> MiuixTheme.colorScheme.error
        else -> MiuixTheme.colorScheme.primary
    }
    BasicComponent(modifier = modifier, onClick = onClick, enabled = enabled, role = Role.Button) {
        Text(label, color = color, style = MiuixTheme.textStyles.main)
        if (!summary.isNullOrBlank()) Caption(summary)
    }
}

@Composable
internal fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(text = text, modifier = modifier, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
}

@Composable
internal fun Readout(text: String, modifier: Modifier = Modifier, monospace: Boolean = false) {
    if (text.isBlank()) return
    Card(modifier = modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        SelectionContainer {
            Text(text, style = MiuixTheme.textStyles.body2.copy(fontFamily = if (monospace) FontFamily.Monospace else null), color = MiuixTheme.colorScheme.onSurface)
        }
    }
}

@Composable
internal fun PrimaryButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(text = label, modifier = modifier, enabled = enabled, colors = ButtonDefaults.textButtonColorsPrimary(), onClick = onClick)
}

@Composable
internal fun Field(
    label: String,
    tag: String,
    value: String,
    enabled: Boolean = true,
    limit: Int = 255,
    onChange: (String) -> Unit,
) {
    TextField(
        value = value,
        onValueChange = { if (it.length <= limit) onChange(it) },
        label = label,
        singleLine = true,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
}

internal data class DialogAction(
    val label: String,
    val destructive: Boolean = false,
    val run: () -> Unit,
)

@Composable
internal fun ConfirmDialog(
    show: Boolean,
    title: String,
    message: String,
    confirm: DialogAction,
    dismiss: () -> Unit,
    cancel: String = stringResource(R.string.cancel),
    extra: DialogAction? = null,
    onClosed: () -> Unit = {},
) {
    val focus = LocalDialogFocus.current
    var accepting by remember { mutableStateOf(show) }
    LaunchedEffect(show) { accepting = show }
    val close = {
        accepting = false
        dismiss()
    }
    GlassDialog(
        show = show,
        title = title,
        backdrop = LocalPageBackdrop.current,
        onDismissRequest = close,
        onDismissFinished = {
            focus.restore()
            onClosed()
        },
    ) {
        focus.Panel(show, close) {
            Text(message, style = MiuixTheme.textStyles.body1, modifier = Modifier.padding(bottom = 18.dp))
            val cancelButton: @Composable (Modifier) -> Unit = { modifier ->
                GlassDialogButton(
                    onClick = { if (show && accepting) close() },
                    enabled = show && accepting,
                    modifier = modifier.focusRequester(focus.first),
                ) { Text(cancel, style = MiuixTheme.textStyles.button) }
            }
            val confirmButton: @Composable (Modifier) -> Unit = { modifier ->
                GlassDialogButton(
                    onClick = {
                        if (show && accepting) {
                            accepting = false
                            confirm.run()
                        }
                    },
                    enabled = show && accepting,
                    role = if (confirm.destructive) GlassDialogButtonRole.Destructive else GlassDialogButtonRole.Primary,
                    modifier = modifier.focusRequester(focus.last),
                ) { Text(confirm.label, style = MiuixTheme.textStyles.button) }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (extra != null || maxWidth < 250.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        cancelButton(Modifier.fillMaxWidth())
                        if (extra != null) {
                            GlassDialogButton(
                                onClick = {
                                    if (show && accepting) {
                                        accepting = false
                                        extra.run()
                                    }
                                },
                                role = if (extra.destructive) GlassDialogButtonRole.Destructive else GlassDialogButtonRole.Normal,
                                modifier = Modifier.fillMaxWidth(),
                                enabled = show && accepting,
                            ) { Text(extra.label, style = MiuixTheme.textStyles.button) }
                        }
                        confirmButton(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        cancelButton(Modifier.weight(1f))
                        confirmButton(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
