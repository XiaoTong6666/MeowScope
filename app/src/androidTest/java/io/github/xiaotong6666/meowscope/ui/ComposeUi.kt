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

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import io.github.rosemoe.sora.widget.CodeEditor

/** Real Compose semantics used by the existing instrumentation runners. Call on the main thread. */
@OptIn(ExperimentalComposeUiApi::class)
object ComposeUi {
    @JvmStatic
    fun editor(activity: Activity): CodeEditor? {
        fun find(view: View): CodeEditor? {
            if (view is CodeEditor && !view.isReleased && view.isShown) return view
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        return find(activity.window.decorView)
    }

    @JvmStatic
    fun replaceSource(activity: Activity, value: String) {
        val content = checkNotNull(editor(activity)).text
        content.replace(0, content.length, value)
    }

    @JvmStatic
    fun nodes(activity: Activity): List<Node> = nodes(activity.window.decorView)

    @JvmStatic
    fun nodes(view: View): List<Node> {
        val result = mutableListOf<Node>()
        fun visit(node: SemanticsNode) {
            result += Node(view, node.id)
            node.children.forEach(::visit)
        }
        fun roots(v: View) {
            if (v is ViewRootForTest) {
                v.updateSemanticsForTest()
                visit(v.semanticsOwner.rootSemanticsNode)
            } else if (v is ViewGroup) {
                for (i in 0 until v.childCount) roots(v.getChildAt(i))
            }
        }
        roots(view)
        return result
    }

    private fun resolve(view: View, id: Int): SemanticsNode? {
        fun search(node: SemanticsNode): SemanticsNode? = if (node.id == id) node else node.children.firstNotNullOfOrNull(::search)
        if (view is ViewRootForTest) {
            view.updateSemanticsForTest()
            return search(view.semanticsOwner.rootSemanticsNode)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) resolve(view.getChildAt(i), id)?.let { return it }
        }
        return null
    }

    @JvmStatic
    fun tag(activity: Activity, tag: String): Node? = nodes(activity).firstOrNull { it.tag == tag }

    @JvmStatic
    fun button(activity: Activity, label: String): Node = button(activity.window.decorView, label)

    @JvmStatic
    fun button(view: View, label: String): Node = nodes(view).firstOrNull {
        it.clickable && (label in it.labels || label in it.descriptions)
    } ?: throw AssertionError("Missing Compose action '$label'")

    @JvmStatic
    fun text(activity: Activity): String = nodes(activity).joinToString("\n") { it.text }

    class Node internal constructor(private val view: View, private val id: Int) {
        private val node get() = resolve(view, id) ?: throw AssertionError("Compose node no longer exists")
        private val config get() = node.config
        val tag: String? get() = config.getOrNull(SemanticsProperties.TestTag)
        val labels: List<String> get() = config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()
        val descriptions: List<String> get() = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        val text: String get() = config.getOrNull(SemanticsProperties.EditableText)?.text ?: labels.joinToString("\n")
        val isEditable: Boolean get() = config.contains(SemanticsActions.SetText)
        val isEnabled: Boolean get() = !config.contains(SemanticsProperties.Disabled)
        val clickable: Boolean get() = config.contains(SemanticsActions.OnClick)
        val isChecked: Boolean get() = config.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On
        val selectionStart: Int get() = config.getOrNull(SemanticsProperties.TextSelectionRange)?.start ?: -1
        fun performClick(): Boolean = isEnabled && config.getOrNull(SemanticsActions.OnClick)?.action?.invoke() == true
        fun setText(value: CharSequence) {
            check(isEnabled && config.getOrNull(SemanticsActions.SetText)?.action?.invoke(AnnotatedString(value.toString())) == true) {
                "Cannot edit Compose field '$tag'"
            }
        }
        fun append(value: CharSequence) = setText(text + value)
    }
}
