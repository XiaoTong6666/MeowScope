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

package scripts

private data class Box<T>(val value: T)
private sealed interface Result {
    data class Value(val number: Int) : Result
    data object Empty : Result
}

fun computeAnswer(): Int {
    val values = listOf(1, 2, 3).map { Box(it * 7) }
    var total = 0
    for ((value) in values) total += value
    val result: Result = Result.Value(total)
    val nullable: Int? = when (result) {
        is Result.Value -> result.number
        Result.Empty -> null
    }
    var finalized = false
    val answer = try {
        require(nullable != null)
        nullable
    } catch (_: IllegalArgumentException) {
        -1
    } finally {
        finalized = true
    }
    check(finalized)
    return answer
}
