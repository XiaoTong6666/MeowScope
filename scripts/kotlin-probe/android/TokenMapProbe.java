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

package probe;

import java.lang.reflect.Field;
import java.util.TreeMap;
import org.jetbrains.kotlin.KtNodeTypes;
import org.jetbrains.kotlin.com.intellij.psi.tree.IElementType;
import org.jetbrains.kotlin.kmp.utils.PsiTokenUtilsKt;

/** Compare all node IDs against an unmodified host compiler, without assuming reflection order. */
public final class TokenMapProbe {
    public static void main(String[] args) throws Exception {
        TreeMap<String, Integer> ids = new TreeMap<>();
        for (Field field : KtNodeTypes.class.getDeclaredFields()) {
            if (!field.isAnnotationPresent(Deprecated.class)) {
                ids.put(field.getName(), PsiTokenUtilsKt.kmpId((IElementType) field.get(null)));
            }
        }
        ids.forEach((name, id) -> System.out.println("TOKEN=" + name + ":" + id));
        System.out.println("TOKEN_COUNT=" + ids.size());
    }
}
