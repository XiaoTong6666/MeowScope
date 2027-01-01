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

import android.os.Bundle
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.analysis.SimpleAnalyzeManager
import io.github.rosemoe.sora.lang.completion.CompletionPublisher
import io.github.rosemoe.sora.lang.completion.SimpleCompletionItem
import io.github.rosemoe.sora.lang.styling.MappedSpans
import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.text.ContentReference
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import io.github.rosemoe.sora.widget.schemes.SchemeDarcula
import io.github.xiaotong6666.meowscope.compiler.ScriptCompiler.Language

/** The preview, editor and indentation command share lexical boundaries. */
internal class ScriptLanguage(private val language: Language, private val options: EditorOptions) : EmptyLanguage() {
    private val keywords = (
        "if else while for do return break continue switch case default const true false " + when (language) {
            Language.KOTLIN -> "package import class fun val var object companion override private protected public internal abstract inline suspend in is as by when try catch finally throw this super null data interface typealias constructor init sealed enum open out get set lateinit operator"
            Language.JAVA -> "package import class interface enum public private protected final new void boolean byte short char int long float double static throws throw try catch finally instanceof this super null abstract implements extends synchronized volatile native transient strictfp assert var record yield"
            Language.C -> "void char short int long float double signed unsigned struct union enum typedef sizeof static extern register volatile restrict inline auto goto _Bool _Atomic"
            Language.CPP -> "void bool char short int long float double signed unsigned struct union enum typedef sizeof static extern volatile inline auto goto class virtual override final public private protected this new delete template typename namespace using nullptr constexpr noexcept operator try catch throw return static_cast reinterpret_cast"
        }
        ).split(' ').toSet()

    private val triple = "\"\"\""
    private inner class Scanner {
        var end: String? = null
        fun scan(line: String, emit: (Int, Int, Int) -> Unit) {
            var i = 0
            while (i < line.length) {
                val start = i
                val c = line[i]
                val delimiter = end
                val style = when {
                    delimiter != null -> {
                        val j = line.indexOf(delimiter, i)
                        i = if (j < 0) {
                            line.length
                        } else {
                            end = null
                            j + delimiter.length
                        }
                        if (delimiter == "*/") EditorColorScheme.COMMENT else EditorColorScheme.LITERAL
                    }

                    line.startsWith("//", i) -> {
                        i = line.length
                        EditorColorScheme.COMMENT
                    }

                    line.startsWith("/*", i) || (!language.nativeCode() && line.startsWith(triple, i)) -> {
                        val close = if (c == '/') "*/" else triple
                        val j = line.indexOf(close, i + close.length)
                        i = if (j < 0) {
                            end = close
                            line.length
                        } else {
                            j + close.length
                        }
                        if (c == '/') EditorColorScheme.COMMENT else EditorColorScheme.LITERAL
                    }

                    c == '"' || c == '\'' -> {
                        i++
                        while (i < line.length) {
                            val ch = line[i++]
                            if (ch == c) break
                            if (ch == '\\' && i < line.length) i++
                        }
                        EditorColorScheme.LITERAL
                    }

                    (c == '#' && language.nativeCode()) || (c == '@' && !language.nativeCode()) -> {
                        i++
                        while (i < line.length && (line[i].isLetterOrDigit() || line[i] == '_')) i++
                        EditorColorScheme.ANNOTATION
                    }

                    c.isDigit() -> {
                        i++
                        while (i < line.length && (line[i].isLetterOrDigit() || line[i] in "._")) i++
                        EditorColorScheme.LITERAL
                    }

                    c.isLetter() || c == '_' -> {
                        i++
                        while (i < line.length && (line[i].isLetterOrDigit() || line[i] == '_')) i++
                        when {
                            line.substring(start, i) in keywords -> EditorColorScheme.KEYWORD
                            line.getOrNull(i) == '(' -> EditorColorScheme.FUNCTION_NAME
                            c.isUpperCase() -> EditorColorScheme.IDENTIFIER_NAME
                            else -> continue
                        }
                    }

                    else -> {
                        i++
                        continue
                    }
                }
                emit(start, i, style)
            }
        }
    }

    private val analyzer = object : SimpleAnalyzeManager<Unit>() {
        override fun analyze(text: StringBuilder, delegate: Delegate<Unit>): Styles {
            val spans = MappedSpans.Builder()
            val scanner = Scanner()
            var row = 0
            for (line in text.lineSequence()) {
                if (delegate.isCancelled) break
                scanner.scan(line) { start, end, style ->
                    spans.addIfNeeded(row, start, style.toLong())
                    spans.addIfNeeded(row, end, EditorColorScheme.TEXT_NORMAL.toLong())
                }
                row++
            }
            spans.determine((row - 1).coerceAtLeast(0))
            return Styles(spans.build())
        }
    }
    override fun getAnalyzeManager() = analyzer

    override fun requireAutoComplete(content: ContentReference, position: CharPosition, publisher: CompletionPublisher, extraArguments: Bundle) {
        if (!options.completion) return
        val prefix = content.getLine(position.line).take(position.column).takeLastWhile { it.isLetterOrDigit() || it == '_' }
        if (prefix.length < 2) return
        keywords.filter { it.startsWith(prefix) && it != prefix }.forEach { publisher.addItem(SimpleCompletionItem(prefix.length, it)) }
    }

    fun scheme(dark: Boolean): EditorColorScheme {
        val scheme = if (dark) SchemeDarcula() else EditorColorScheme()
        fun color(key: Int, lightColor: Long, darkColor: Long) = scheme.setColor(key, (if (dark) darkColor else lightColor).toInt())
        color(EditorColorScheme.COMMENT, 0xff556970, 0xffa4adb8)
        color(EditorColorScheme.LITERAL, 0xff247442, 0xffa4d39d)
        color(EditorColorScheme.KEYWORD, 0xff8046ae, 0xffd9a5ff)
        color(EditorColorScheme.FUNCTION_NAME, 0xff2358ae, 0xff8cbfff)
        color(EditorColorScheme.IDENTIFIER_NAME, 0xff006773, 0xff81d7d4)
        color(EditorColorScheme.ANNOTATION, 0xff9f4d0d, 0xffffbf84)
        return scheme
    }

    fun preview(source: String, dark: Boolean): AnnotatedString = buildAnnotatedString {
        val scanner = Scanner()
        val palette = scheme(dark)
        append(source)
        var offset = 0
        source.split('\n').forEach { line ->
            scanner.scan(line) { start, end, style ->
                addStyle(SpanStyle(color = Color(palette.getColor(style))), offset + start, offset + end)
            }
            offset += line.length + 1
        }
    }

    fun reindent(source: String): String {
        val scanner = Scanner()
        var depth = 0
        return source.split('\n').joinToString("\n") { line ->
            val literal = scanner.end != null
            val code = StringBuilder(line)
            scanner.scan(line) { start, end, style ->
                if (style == EditorColorScheme.LITERAL || style == EditorColorScheme.COMMENT) for (index in start until end) code[index] = ' '
            }
            val level = (depth - if (code.trimStart().startsWith("}")) 1 else 0).coerceIn(0, 128)
            depth = (depth + code.count { it == '{' } - code.count { it == '}' }).coerceAtLeast(0)
            if (literal || line.isBlank() || line.trimStart().startsWith('#')) line else " ".repeat(level * options.indent) + line.trimStart()
        }
    }
}
