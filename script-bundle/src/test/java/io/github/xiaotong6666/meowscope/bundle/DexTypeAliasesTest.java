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

package io.github.xiaotong6666.meowscope.bundle;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.jf.dexlib2.dexbacked.DexBackedDexFile;
import org.junit.Test;

public class DexTypeAliasesTest {
    private ByteBuffer[] fixture() throws Exception {
        try (var input = Files.newInputStream(Path.of(System.getProperty("runtime.fixture")))) {
            return new DexsBundleReader()
                    .read(input, DexsBundleReader.LOCAL_FIXTURE)
                    .buffers();
        }
    }

    @Test
    public void reboundInterfacesAndMethodParametersKeepArtifactUnchanged() throws Exception {
        var input = fixture();
        byte[] original = new byte[input[0].remaining()];
        input[0].duplicate().get(original);
        var output = DexTypeAliases.apply(
                input,
                Map.of(
                        "Lio/github/xiaotong6666/meowscope/scriptapi/DynamicScript;", "Lz/RunningApi;",
                        "Lio/github/xiaotong6666/meowscope/scriptapi/ScriptContext;", "La/RunningContext;"));
        byte[] rewritten = new byte[output[0].remaining()];
        output[0].duplicate().get(rewritten);
        var dex = new DexBackedDexFile(null, rewritten);
        var entry = dex.getClasses().stream()
                .filter(c -> c.getType().equals("Lpayload/HelloScript;"))
                .findFirst()
                .orElseThrow();
        assertEquals(java.util.List.of("Lz/RunningApi;"), entry.getInterfaces());
        boolean start = false;
        for (var method : entry.getMethods())
            if (method.getName().equals("onStart")) {
                assertEquals(
                        "La/RunningContext;", method.getParameterTypes().get(0).toString());
                start = true;
            }
        assertTrue(start);
        String previous = "";
        for (String value : dex.getStringSection()) {
            assertTrue(previous.compareTo(value) <= 0);
            previous = value;
        }
        byte[] after = new byte[input[0].remaining()];
        input[0].duplicate().get(after);
        assertArrayEquals(original, after);
        assertTrue(output[0].isReadOnly());
    }

    @Test
    public void unrenamedFrameworkNeedsNoTransformation() throws Exception {
        var input = fixture();
        assertSame(input, DexTypeAliases.apply(input, Map.of("Loriginal/Api;", "Loriginal/Api;")));
    }
}
