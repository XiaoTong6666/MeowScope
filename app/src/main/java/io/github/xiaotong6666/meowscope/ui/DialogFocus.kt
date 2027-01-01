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

// Adapted from miuix-skills DialogFocus.kt. See third_party/notices/miuix/skill-LICENSE.
package io.github.xiaotong6666.meowscope.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import top.yukonga.miuix.kmp.utils.overScrollVertical

// The page keeps one instance per trigger, even when the row leaves the list.
internal class DialogFocus(
    val fallback: FocusRequester = FocusRequester(),
) {
    private var trigger: FocusRequester? = null
    val first = FocusRequester()
    val last = FocusRequester()
    private var active by mutableStateOf(false)

    // Only the page goes behind this boundary. The root popup host stays interactive.
    val background: Modifier
        get() = Modifier
            .focusProperties {
                onEnter = {
                    if (active) {
                        cancelFocusChange()
                    }
                }
            }
            .focusGroup()
            .then(if (active) Modifier.clearAndSetSemantics { } else Modifier)

    fun rememberTrigger(requester: FocusRequester?) {
        trigger = requester
    }

    fun restore() {
        active = false
        val previous = trigger
        trigger = null
        if (previous?.let { runCatching { it.requestFocus() }.getOrDefault(false) } != true) {
            runCatching { fallback.requestFocus() }
        }
    }

    @Composable
    fun Panel(
        show: Boolean,
        onDismiss: () -> Unit,
        modifier: Modifier = Modifier,
        initial: FocusRequester = first,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        val manager = LocalFocusManager.current
        DisposableEffect(this) {
            onDispose { active = false }
        }
        LaunchedEffect(this, show) {
            if (show) {
                active = true
                initial.requestFocus()
            }
        }
        // Miuix handles Back while visible. Keep a second Back inside the exiting panel.
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = !show,
            onBackCompleted = onDismiss,
        )
        Column(
            modifier = modifier
                .onPreviewKeyEvent { event ->
                    if (!show) {
                        return@onPreviewKeyEvent true
                    }
                    when (event.key) {
                        Key.Escape -> {
                            if (event.type == KeyEventType.KeyUp) {
                                onDismiss()
                            }
                            true
                        }

                        Key.Tab -> {
                            if (event.type == KeyEventType.KeyDown) {
                                val direction = if (event.isShiftPressed) {
                                    FocusDirection.Previous
                                } else {
                                    FocusDirection.Next
                                }
                                manager.moveFocus(direction)
                            }
                            true
                        }

                        else -> false
                    }
                }
                .focusProperties {
                    onExit = {
                        if (active) {
                            val target = when (requestedFocusDirection) {
                                FocusDirection.Next -> first
                                FocusDirection.Previous -> last
                                else -> null
                            }
                            if (target?.requestFocus() != true) {
                                cancelFocusChange()
                            }
                        }
                    }
                }
                .focusGroup()
                .overScrollVertical()
                .verticalScroll(
                    state = rememberScrollState(),
                    overscrollEffect = null,
                ),
            content = content,
        )
    }
}
