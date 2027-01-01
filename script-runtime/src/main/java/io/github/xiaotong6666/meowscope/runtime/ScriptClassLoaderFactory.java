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

package io.github.xiaotong6666.meowscope.runtime;

import dalvik.system.InMemoryDexClassLoader;
import io.github.xiaotong6666.meowscope.scriptapi.DynamicScript;
import java.nio.ByteBuffer;

public final class ScriptClassLoaderFactory {
    public ClassLoader create(ByteBuffer[] dexes) {
        return create(dexes, null);
    }

    public ClassLoader create(ByteBuffer[] dexes, String nativeDirectory) {
        if (dexes.length < 1 || dexes.length > 64) throw new IllegalArgumentException("Invalid DEX count");
        ByteBuffer[] buffers = new ByteBuffer[dexes.length];
        for (int i = 0; i < dexes.length; i++) {
            ByteBuffer source = dexes[i].duplicate();
            ByteBuffer direct = ByteBuffer.allocateDirect(source.remaining());
            direct.put(source).flip();
            buffers[i] = direct.asReadOnlyBuffer();
        }
        // Parent owns the one shared SDK identity. Target classes are resolved via ScriptContext.
        if (nativeDirectory != null) {
            if (android.os.Build.VERSION.SDK_INT < 29)
                throw new UnsupportedOperationException("Native payloads require Android 10+");
            return new InMemoryDexClassLoader(buffers, nativeDirectory, DynamicScript.class.getClassLoader());
        }
        return new InMemoryDexClassLoader(buffers, DynamicScript.class.getClassLoader());
    }
}
