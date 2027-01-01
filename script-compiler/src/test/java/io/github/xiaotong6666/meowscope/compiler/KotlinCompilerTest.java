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

import static io.github.xiaotong6666.meowscope.bundle.BuildMessages.message;
import static org.junit.Assert.*;

import io.github.xiaotong6666.meowscope.bundle.DexsBundleReader;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicIntegerArray;
import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

public class KotlinCompilerTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private static URLClassLoader kotlin;
    private static File stdlib;

    @BeforeClass
    public static void compilerDistribution() throws Exception {
        Path directory = Path.of(System.getProperty("compiler.kotlinHome"));
        JSONArray paths =
                new JSONObject(Files.readString(directory.resolve("distribution.json"))).getJSONArray("classpath");
        URL[] urls = new URL[paths.length()];
        for (int i = 0; i < urls.length; i++)
            urls[i] = Path.of(paths.getString(i)).toUri().toURL();
        kotlin = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader());
        stdlib = directory.resolve("assets/compiler/kotlin-stdlib.jar").toFile();
    }

    @AfterClass
    public static void closeCompiler() throws Exception {
        if (kotlin != null) kotlin.close();
    }

    private ScriptCompiler.Result compile(String source) throws Exception {
        return new ScriptCompiler()
                .compile(
                        ScriptCompiler.Language.KOTLIN,
                        "scripts.Example",
                        source,
                        new File(System.getProperty("compiler.androidJar")),
                        new File(System.getProperty("compiler.apiJar")),
                        new File(System.getProperty("compiler.lambdaJar")),
                        stdlib,
                        kotlin,
                        temporary.newFolder(),
                        () -> false);
    }

    @Test
    public void kotlinFeaturesAndLspCompileIntoBundleWithoutSdkOrStdlibDefinitions() throws Exception {
        var result = compile("""
                package scripts
                import io.github.xiaotong6666.meowscope.scriptapi.*
                data class Box<T>(val value: T)
                class Example : DynamicScript {
                    override fun onStart(c: ScriptContext) {
                        val box = Box(listOf(1, 2).map { it + 1 })
                        val text = "${box.value.sum()}:${c.lsp().frameworkName}:${android.os.Build.MODEL}"
                        c.onClose { c.log(text) }
                    }
                }
                """);
        assertTrue(result.problems.stream().map(p -> p.message).reduce("", (a, b) -> a + "\n" + b), result.success());
        try (var input = new FileInputStream(result.artifact)) {
            var bundle = new DexsBundleReader().read(input, DexsBundleReader.LOCAL_FIXTURE);
            assertEquals("scripts.Example", bundle.meta().entryPoint);
            assertEquals(2, bundle.meta().version);
            Set<String> definitions = new HashSet<>();
            for (var buffer : bundle.buffers()) {
                byte[] bytes = new byte[buffer.remaining()];
                buffer.duplicate().get(bytes);
                var dex = new org.jf.dexlib2.dexbacked.DexBackedDexFile(null, bytes);
                for (var type : dex.getClasses()) {
                    definitions.add(type.getType());
                    assertTrue(type.getType(), type.getType().startsWith("Lscripts/"));
                }
            }
            assertTrue(definitions.contains("Lscripts/Box;"));
            assertTrue(definitions.contains("Lscripts/Example;"));
        }
    }

    @Test
    public void typeErrorsHaveLocationsAndNoArtifact() throws Exception {
        var result = compile("package scripts\nval broken: Int = \"wrong\"\n");
        assertFalse(result.success());
        assertTrue(result.problems.stream()
                .anyMatch(p -> p.stage.equals("KOTLIN") && p.severity.equals("ERROR") && p.line == 2 && p.column > 0));
        assertNull(result.artifact);
    }

    @Test
    public void singletonEntryIsRejectedByTheConstructorContract() throws Exception {
        var result = compile("""
                package scripts
                import io.github.xiaotong6666.meowscope.scriptapi.*
                object Example : DynamicScript { override fun onStart(c: ScriptContext) {} }
                """);
        assertFalse(result.success());
        assertTrue(result.problems.stream()
                .anyMatch(p -> p.message.startsWith(message("entry_error", ""))
                        || p.message.equals(message("entry_contract"))));
    }

    @Test
    public void sourceAliasesAndCallableSingletonsCannotStandInForAConstructibleEntry() throws Exception {
        for (String declaration : List.of(
                "class Actual : DynamicScript { override fun onStart(c: ScriptContext) {} }\ntypealias Example = Actual",
                "object Example : DynamicScript { override fun onStart(c: ScriptContext) {} ; operator fun invoke(): Example = this }",
                "fun Example(): DynamicScript = object : DynamicScript { override fun onStart(c: ScriptContext) {} }")) {
            var result =
                    compile("package scripts\nimport io.github.xiaotong6666.meowscope.scriptapi.*\n" + declaration);
            assertFalse(declaration, result.success());
            assertTrue(result.problems.stream().anyMatch(p -> p.severity.equals("ERROR")));
        }
    }

    @Test
    public void defaultArgumentsProduceAUsableNoArgConstructor() throws Exception {
        var result = compile("""
                package scripts
                import io.github.xiaotong6666.meowscope.scriptapi.*
                class Example(val text: String = "hello") : DynamicScript {
                    override fun onStart(c: ScriptContext) { c.log(text) }
                }
                """);
        assertTrue(result.problems.stream().map(p -> p.message).reduce("", (a, b) -> a + "\n" + b), result.success());
    }

    @Test
    public void compilerLoaderDoesNotSeeControllerClasses() throws Exception {
        assertSame(
                kotlin,
                kotlin.loadClass("io.github.xiaotong6666.meowscope.compiler.KotlinCompilerBridge")
                        .getClassLoader());
        assertThrows(ClassNotFoundException.class, () -> kotlin.loadClass(ScriptCompiler.class.getName()));
    }

    private static final class Counter {
        volatile int value;
    }

    @Test(timeout = 10000)
    public void androidAtomicAdapterPreservesConcurrentOldValuesAndOverflow() throws Exception {
        Class<?> unsafe = kotlin.loadClass("org.jetbrains.kotlin.com.intellij.util.containers.Unsafe");
        var fieldOffset = unsafe.getDeclaredMethod("objectFieldOffset", java.lang.reflect.Field.class);
        var increment = unsafe.getDeclaredMethod("getAndAddInt", Object.class, long.class, int.class);
        fieldOffset.setAccessible(true);
        increment.setAccessible(true);
        long offset = (Long) fieldOffset.invoke(null, Counter.class.getDeclaredField("value"));
        Counter counter = new Counter();
        AtomicIntegerArray oldValues = new AtomicIntegerArray(2000);
        CountDownLatch ready = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> results = new ArrayList<>();
            for (int thread = 0; thread < 4; thread++) {
                results.add(workers.submit(() -> {
                    ready.await();
                    for (int i = 0; i < 500; i++) {
                        int previous = (Integer) increment.invoke(null, counter, offset, 1);
                        assertEquals(0, oldValues.getAndIncrement(previous));
                    }
                    return null;
                }));
            }
            ready.countDown();
            for (Future<?> result : results) result.get();
            assertEquals(2000, counter.value);
            for (int i = 0; i < oldValues.length(); i++) assertEquals(1, oldValues.get(i));
        } finally {
            workers.shutdownNow();
        }
        counter.value = Integer.MAX_VALUE;
        assertEquals(Integer.MAX_VALUE, increment.invoke(null, counter, offset, 1));
        assertEquals(Integer.MIN_VALUE, counter.value);
        assertEquals(Integer.MIN_VALUE, increment.invoke(null, counter, offset, -1));
        assertEquals(Integer.MAX_VALUE, counter.value);
    }

    @Test
    public void languageParticipatesInRevisionWithoutChangingJavaIdentity() {
        String entry = "scripts.Example", source = "source";
        assertEquals(
                ScriptCompiler.revision(entry, source),
                ScriptCompiler.revision(ScriptCompiler.Language.JAVA, entry, source));
        assertNotEquals(
                ScriptCompiler.revision(entry, source),
                ScriptCompiler.revision(ScriptCompiler.Language.KOTLIN, entry, source));
    }

    @Test
    public void resultTransportIsBoundedEvenForEscapedDiagnostics() throws Exception {
        List<ScriptCompiler.Problem> problems = new ArrayList<>();
        for (int i = 0; i < 100; i++)
            problems.add(new ScriptCompiler.Problem("KOTLIN", "ERROR", i + 1, 2, "\u0001".repeat(4096)));
        String fingerprint = "a".repeat(64);
        String serialized = new ScriptCompiler.Result(null, problems, false)
                .withBuildFingerprint(fingerprint)
                .serialize();
        assertTrue(serialized.length() <= 256 * 1024);
        var restored = ScriptCompiler.Result.deserialize(serialized, temporary.newFolder());
        assertFalse(restored.success());
        assertFalse(restored.problems.isEmpty());
        assertTrue(restored.problems.size() < 100);
        assertEquals(1, restored.problems.get(0).line);
        assertEquals(problems.get(0).message, restored.problems.get(0).message);
        assertEquals(fingerprint, restored.buildFingerprint);
    }
}
