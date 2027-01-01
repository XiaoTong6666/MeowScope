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

package io.github.xiaotong6666.meowscope.compiler;

import static org.junit.Assert.*;

import io.github.xiaotong6666.meowscope.bundle.DexsBundleReader;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ScriptCompilerTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private ScriptCompiler.Result compile(String source, boolean canceled) throws Exception {
        File work = temporary.newFolder();
        return new ScriptCompiler()
                .compile(
                        "scripts.Example",
                        source,
                        new File(System.getProperty("compiler.androidJar")),
                        new File(System.getProperty("compiler.apiJar")),
                        new File(System.getProperty("compiler.lambdaJar")),
                        work,
                        () -> canceled);
    }

    @Test
    public void java17LambdaProducesCompatibleBundleWithoutBundlingSdk() throws Exception {
        var result = compile(
                "package scripts; import io.github.xiaotong6666.meowscope.scriptapi.*; "
                        + "public class Example implements DynamicScript { public void onStart(ScriptContext c) { "
                        + "var label = switch (c.scriptId()) { case \"a\" -> \"one\"; default -> \"other\"; }; "
                        + "c.onClose(() -> c.log(label + c.generation())); c.log(android.os.Build.MODEL); } }",
                false);
        assertTrue(result.problems.stream().map(p -> p.message).reduce("", (a, b) -> a + "\n" + b), result.success());
        try (InputStream input = new FileInputStream(result.artifact)) {
            var bundle = new DexsBundleReader().read(input, DexsBundleReader.LOCAL_FIXTURE);
            assertEquals("scripts.Example", bundle.meta().entryPoint);
            assertEquals(2, bundle.meta().version);
            assertTrue(bundle.meta().classes >= 1);
            assertTrue(bundle.meta().classes < 10);
        }
    }

    @Test
    public void officialLspApiIsCompileOnlyForDynamicScripts() throws Exception {
        String source;
        try (InputStream input = getClass().getResourceAsStream("/fixtures/LspApi102.java")) {
            assertNotNull(input);
            source = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        var result = compile(source, false);
        assertTrue(result.problems.stream().map(p -> p.message).reduce("", (a, b) -> a + "\n" + b), result.success());
        try (InputStream input = new FileInputStream(result.artifact)) {
            // Reader rejects any DEX definition of io.github.libxposed.* before deployment.
            var bundle = new DexsBundleReader().read(input, DexsBundleReader.LOCAL_FIXTURE);
            assertEquals("scripts.Example", bundle.meta().entryPoint);
            Set<String> referenced = new HashSet<>();
            for (var buffer : bundle.buffers()) {
                byte[] bytes = new byte[buffer.remaining()];
                buffer.duplicate().get(bytes);
                var dex = new org.jf.dexlib2.dexbacked.DexBackedDexFile(null, bytes);
                for (var method : dex.getMethodSection())
                    referenced.add(org.jf.dexlib2.util.ReferenceUtil.getMethodDescriptor(method));
            }
            // Android stubs are only for resolving SDK signatures. Keep them away from the
            // compiler's host runtime (notably the real org.json implementation).
            try (var sdkLoader = new java.net.URLClassLoader(
                    new java.net.URL[] {
                        new File(System.getProperty("compiler.apiJar")).toURI().toURL(),
                        new File(System.getProperty("compiler.androidJar"))
                                .toURI()
                                .toURL()
                    },
                    ClassLoader.getPlatformClassLoader())) {
                var api = Class.forName("io.github.libxposed.api.XposedInterface", false, sdkLoader);
                List<Class<?>> contracts = new ArrayList<>(List.of(api));
                for (Class<?> nested : api.getDeclaredClasses()) if (nested.isInterface()) contracts.add(nested);
                Set<String> missing = new TreeSet<>();
                int methods = 0;
                for (Class<?> contract : contracts)
                    for (var method : contract.getDeclaredMethods()) {
                        StringBuilder descriptor = new StringBuilder(contract.descriptorString())
                                .append("->")
                                .append(method.getName())
                                .append('(');
                        for (Class<?> parameter : method.getParameterTypes())
                            descriptor.append(parameter.descriptorString());
                        descriptor.append(')').append(method.getReturnType().descriptorString());
                        if (!referenced.contains(descriptor.toString())) missing.add(descriptor.toString());
                        methods++;
                    }
                assertEquals("Uncompiled public LSP API methods", Collections.emptySet(), missing);
                System.out.println("LSP API compile coverage: " + methods + " public interface methods");
            }
        }
    }

    @Test
    public void javaErrorHasLineAndColumnAndNoArtifact() throws Exception {
        var result = compile("package scripts;\npublic class Example {\n void broken() { int x = ; }\n}", false);
        assertFalse(result.success());
        assertNull(result.artifact);
        assertTrue(result.problems.stream().anyMatch(p -> p.severity.equals("ERROR") && p.line == 3 && p.column > 0));
    }

    @Test
    public void invalidEntryContractRejectedBeforeDex() throws Exception {
        var result = compile("package scripts; public class Example { }", false);
        assertFalse(result.success());
        assertNull(result.artifact);
        assertTrue(result.problems.stream().anyMatch(p -> p.message.contains("DynamicScript")));
    }

    @Test
    public void desktopJdkDoesNotLeakIntoAndroidClasspath() throws Exception {
        var result = compile("package scripts; public class Example { javax.tools.ToolProvider desktop; }", false);
        assertFalse(result.success());
        assertTrue(result.problems.stream().anyMatch(p -> p.message.contains("javax.tools")));
    }

    @Test(expected = IllegalArgumentException.class)
    public void validationHelperCannotBeUserEntry() {
        ScriptCompiler.validateInput("meowscope.compiler.validation.EntryContract", "class EntryContract {}");
    }

    @Test
    public void cancelDoesNotPublishArtifact() throws Exception {
        var result = compile("package scripts; public class Example {}", true);
        assertTrue(result.canceled);
        assertNull(result.artifact);
    }

    @Test
    public void revisionBindsEntryAndSource() {
        assertNotEquals(ScriptCompiler.revision("scripts.A", "hello"), ScriptCompiler.revision("scripts.B", "hello"));
        assertNotEquals(ScriptCompiler.revision("scripts.A", "hello"), ScriptCompiler.revision("scripts.A", "bye"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectOversizedSource() {
        char[] source = new char[ScriptCompiler.MAX_SOURCE_BYTES + 1];
        Arrays.fill(source, 'x');
        ScriptCompiler.validateInput("scripts.Example", new String(source));
    }
}
