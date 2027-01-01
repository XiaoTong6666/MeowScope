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

package io.github.xiaotong6666.meowscope.editor;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.AtomicFile;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.bundle.BundleSigner;
import io.github.xiaotong6666.meowscope.bundle.NativeBundleWriter;
import io.github.xiaotong6666.meowscope.bundle.NativeLibraryFile;
import io.github.xiaotong6666.meowscope.compiler.NativeCompiler;
import io.github.xiaotong6666.meowscope.compiler.ScriptCompiler;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.json.*;

/** Controller-private source library. Metadata replacement is atomic; build publication checks the source revision. */
public final class ScriptLibrary {
    public static final String DEFAULT_ENTRY = "scripts.Main";
    private static final String HOOK_TEMPLATE_MARKER = "// Insert a hook with the editor template.";
    private static final String JAVA_TEMPLATE = "package scripts;\n\n"
            + "import io.github.xiaotong6666.meowscope.scriptapi.*;\n\n"
            + "public final class Main implements DynamicScript {\n"
            + "    @Override public void onStart(ScriptContext context) throws Exception {\n"
            + "        context.log(\"Hello from \" + context.target().packageName());\n"
            + "        context.onClose(() -> context.log(\"Resources closed\"));\n"
            + "        // %s\n"
            + "        " + HOOK_TEMPLATE_MARKER + "\n"
            + "    }\n\n"
            + "    @Override public void onStop(ScriptContext context) {\n"
            + "        context.log(\"Script stopped\");\n"
            + "    }\n}\n";
    private static final String KOTLIN_TEMPLATE = """
            package scripts

            import io.github.xiaotong6666.meowscope.scriptapi.*

            class Main : DynamicScript {
                override fun onStart(context: ScriptContext) {
                    context.log("Hello from ${context.target().packageName()}")
                    context.onClose { context.log("Resources closed") }
                    // %s
                    // Insert a hook with the editor template.
                }

                override fun onStop(context: ScriptContext) {
                    context.log("Script stopped")
                }
            }
            """;
    private static final String JAVA_HOOK_TEMPLATE = """
            MethodQuery query = MethodQuery.dex()
                    .declaringClass("com.example.Target")
                    .name("targetMethod")
                    .build();
            context.hookUnique(query, "example-hook", chain -> {
                context.log("before args=" + chain.arguments());
                Object result = chain.proceed();
                context.log("after result=" + result);
                return result;
            });
            """;
    private static final String KOTLIN_HOOK_TEMPLATE = """
            val query = MethodQuery.dex()
                .declaringClass("com.example.Target")
                .name("targetMethod")
                .build()
            context.hookUnique(query, "example-hook") { chain ->
                context.log("before args=${chain.arguments()}")
                val result = chain.proceed()
                context.log("after result=$result")
                result
            }
            """;
    private static ScriptLibrary singleton;

    public static synchronized ScriptLibrary get(Context context) {
        if (singleton == null) singleton = new ScriptLibrary(context.getApplicationContext());
        return singleton;
    }

    private final Context context;
    private final File root;

    private ScriptLibrary(Context context) {
        this.context = context;
        root = new File(context.getFilesDir(), "scripts-v1");
    }

    public static String hookTemplate(ScriptCompiler.Language language) {
        return language == ScriptCompiler.Language.KOTLIN ? KOTLIN_HOOK_TEMPLATE : JAVA_HOOK_TEMPLATE;
    }

    public static String insertHookTemplate(String source, ScriptCompiler.Language language) {
        Objects.requireNonNull(source);
        Objects.requireNonNull(language);
        String snippet = hookTemplate(language).stripTrailing();
        int marker = source.indexOf(HOOK_TEMPLATE_MARKER);
        if (marker >= 0)
            return source.substring(0, marker) + snippet + source.substring(marker + HOOK_TEMPLATE_MARKER.length());
        int start = source.indexOf("onStart(");
        int open = start < 0 ? -1 : source.indexOf('{', start);
        if (open < 0) throw new IllegalArgumentException("Could not find the onStart method");
        String indented = "        " + snippet.replace("\n", "\n        ");
        return source.substring(0, open + 1) + "\n" + indented + "\n" + source.substring(open + 1);
    }

    public static final class NativeAttachment {
        public final String abi, name, sha256;
        public final int size;
        public final boolean entry;

        private NativeAttachment(Context context, JSONObject data) throws Exception {
            abi = data.getString("abi");
            name = data.getString("name");
            NativeLibraryFile.path(abi, name);
            sha256 = data.getString("sha256");
            long length = data.getLong("size");
            if (!sha256.matches("[0-9a-f]{64}") || length < 52 || length > ScriptCompiler.MAX_OUTPUT_BYTES)
                throw new IOException(context.getString(R.string.invalid_library_record));
            size = (int) length;
            entry = data.getBoolean("entry");
        }

        private JSONObject json() throws Exception {
            return new JSONObject()
                    .put("abi", abi)
                    .put("name", name)
                    .put("sha256", sha256)
                    .put("size", size)
                    .put("entry", entry);
        }
    }

    public final class Document {
        public final String id, title, entry, source, revision, builtRevision, buildFingerprint, artifact, artifactHash;
        private final String editRevision;
        public final String diagnostics;
        public final long modified;
        public final ScriptCompiler.Language language;
        public final List<NativeAttachment> nativeLibraries;

        private Document(JSONObject data) throws Exception {
            id = data.getString("id");
            validateId(id);
            title = data.getString("title");
            entry = data.getString("entry");
            source = data.getString("source");
            language = ScriptCompiler.Language.valueOf(data.optString("language", "JAVA"));
            ScriptCompiler.validateInput(entry, source);
            List<NativeAttachment> libraries = new ArrayList<>();
            JSONArray nativeFiles = data.has("nativeLibraries") ? data.getJSONArray("nativeLibraries") : null;
            if (nativeFiles != null) {
                if (nativeFiles.length() > NativeLibraryFile.MAX_COUNT)
                    throw new IOException(context.getString(R.string.too_many_libraries));
                Set<String> paths = new HashSet<>();
                Map<String, Boolean> entries = new HashMap<>();
                long bytes = 0;
                for (int i = 0; i < nativeFiles.length(); i++) {
                    NativeAttachment library = new NativeAttachment(context, nativeFiles.getJSONObject(i));
                    if (!paths.add(NativeLibraryFile.path(library.abi, library.name)))
                        throw new IOException(context.getString(R.string.duplicate_library));
                    Boolean previous = entries.putIfAbsent(library.name, library.entry);
                    if (previous != null && previous != library.entry)
                        throw new IOException(context.getString(R.string.entry_mismatch));
                    bytes += library.size;
                    if (bytes > ScriptCompiler.MAX_OUTPUT_BYTES)
                        throw new IOException(context.getString(R.string.libraries_too_large));
                    libraries.add(library);
                }
            }
            libraries.sort(Comparator.comparing((NativeAttachment library) -> library.abi)
                    .thenComparing(library -> library.name));
            nativeLibraries = Collections.unmodifiableList(libraries);
            String sourceRevision = ScriptCompiler.revision(language, entry, source);
            StringBuilder identity = new StringBuilder(sourceRevision).append("\u0000native-v1\u0000");
            for (NativeAttachment library : libraries)
                identity.append(library.abi)
                        .append('/')
                        .append(library.name)
                        .append('\u0000')
                        .append(library.sha256)
                        .append('\u0000')
                        .append(library.size)
                        .append('\u0000')
                        .append(library.entry)
                        .append('\n');
            // Source-only documents retain their original revision and compiled-artifact identity.
            revision = libraries.isEmpty()
                    ? sourceRevision
                    : BundleSigner.sha256Hex(identity.toString().getBytes(StandardCharsets.UTF_8));
            editRevision = BundleSigner.sha256Hex((title + "\u0000" + revision).getBytes(StandardCharsets.UTF_8));
            builtRevision = data.optString("builtRevision");
            buildFingerprint = data.optString("buildFingerprint");
            if (!buildFingerprint.isEmpty() && !buildFingerprint.matches("[0-9a-f]{64}"))
                throw new IOException(context.getString(R.string.invalid_artifact_record));
            artifact = data.optString("artifact");
            artifactHash = data.optString("artifactHash");
            diagnostics = data.optString("diagnostics", "[]");
            modified = data.optLong("modified");
        }

        public String scriptId() {
            return ScriptLibrary.this.scriptId(id);
        }

        public boolean compiled() {
            String currentFingerprint = CompilerFingerprint.current(context, language);
            return revision.equals(builtRevision)
                    && !artifact.isEmpty()
                    && !buildFingerprint.isEmpty()
                    // A missing optional native plugin must not make an already published bundle undeployable.
                    && (currentFingerprint.isEmpty() || buildFingerprint.equals(currentFingerprint));
        }

        /** Editing also protects the title; compiler publication does not change this identity. */
        public String editRevision() {
            return editRevision;
        }

        public void requireEditRevision(String expected) {
            if (!editRevision().equals(expected)) throw new RevisionConflictException(context);
        }

        public String nativeLoadingCode(String libraryName) throws Exception {
            NativeLibraryFile.path(Build.SUPPORTED_ABIS[0], libraryName);
            String name = libraryName.substring(3, libraryName.length() - 3);
            return language.nativeCode()
                    ? "// #include <dlfcn.h>\nvoid *handle = dlopen(\"" + libraryName + "\", RTLD_NOW | RTLD_LOCAL);"
                    : language == ScriptCompiler.Language.JAVA
                            ? "static { System.loadLibrary(\"" + name + "\"); }"
                            : "companion object { init { System.loadLibrary(\"" + name + "\") } }";
        }

        private JSONObject json() throws Exception {
            return new JSONObject()
                    .put("id", id)
                    .put("title", title)
                    .put("entry", entry)
                    .put("source", source)
                    .put("language", language.name())
                    .put("nativeLibraries", nativeJson())
                    .put("builtRevision", builtRevision)
                    .put("buildFingerprint", buildFingerprint)
                    .put("artifact", artifact)
                    .put("artifactHash", artifactHash)
                    .put("diagnostics", diagnostics)
                    .put("modified", modified);
        }

        private JSONArray nativeJson() throws Exception {
            JSONArray files = new JSONArray();
            for (NativeAttachment library : nativeLibraries) files.put(library.json());
            return files;
        }
    }

    public static final class RevisionConflictException extends IllegalStateException {
        public RevisionConflictException(Context context) {
            super(context.getString(R.string.revision_conflict));
        }
    }

    public void validateId(String id) {
        if (id == null || !id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw new IllegalArgumentException(context.getString(R.string.invalid_script_id));
    }

    public String scriptId(String id) {
        validateId(id);
        return "local." + id;
    }

    public SharedPreferences deploymentState(String id) {
        validateId(id);
        return context.getSharedPreferences("ui-control-" + id, 0);
    }

    public boolean hasDeploymentRecord(String id) {
        return !deploymentState(id).getAll().isEmpty()
                || context.getSharedPreferences("deleted-deployments", 0).contains(id);
    }

    public synchronized void rememberDeployment(String id) throws Exception {
        Document document = load(id);
        if (!context.getSharedPreferences("deleted-deployments", 0)
                .edit()
                .putString(id, document.title)
                .commit()) throw new IOException(context.getString(R.string.save_record_failed));
    }

    public synchronized Map<String, String> deletedDeployments() {
        Map<String, String> records = new TreeMap<>();
        for (var record :
                context.getSharedPreferences("deleted-deployments", 0).getAll().entrySet())
            if (!directory(record.getKey()).exists()) records.put(record.getKey(), (String) record.getValue());
        return records;
    }

    private File directory(String id) {
        validateId(id);
        return new File(root, id);
    }

    public synchronized Document load(String id) throws Exception {
        AtomicFile metadata = new AtomicFile(new File(directory(id), "script.json"));
        try (InputStream input = metadata.openRead()) {
            byte[] data = readBounded(context, input, 2 * 1024 * 1024);
            Document result = new Document(new JSONObject(new String(data, StandardCharsets.UTF_8)));
            if (!id.equals(result.id)) throw new IOException(context.getString(R.string.script_id_mismatch));
            pruneOrphanArtifacts(result);
            return result;
        }
    }

    public synchronized List<Document> list() throws Exception {
        List<Document> result = new ArrayList<>();
        File[] entries = root.listFiles();
        if (entries != null)
            for (File entry : entries) {
                if (entry.isDirectory() && entry.getName().matches("[0-9a-f-]{36}")) result.add(load(entry.getName()));
            }
        result.sort(Comparator.comparingLong((Document d) -> d.modified).reversed());
        return result;
    }

    public synchronized Document create() throws Exception {
        return create(ScriptCompiler.Language.JAVA);
    }

    public synchronized Document create(ScriptCompiler.Language language) throws Exception {
        return create(UUID.randomUUID().toString(), language);
    }

    /** A caller-supplied identity lets a disconnected client retry creation without duplicating documents. */
    public synchronized Document create(String id, ScriptCompiler.Language language) throws Exception {
        Objects.requireNonNull(language);
        validateId(id);
        if (directory(id).exists()) {
            Document existing = load(id);
            if (existing.language != language)
                throw new IllegalArgumentException(context.getString(R.string.script_language_mismatch));
            return existing;
        }
        if (list().size() >= 32) throw new IOException(context.getString(R.string.library_full));
        Document doc = new Document(new JSONObject()
                .put("id", id)
                .put(
                        "title",
                        language.nativeCode()
                                ? context.getString(R.string.default_module_name, language.label)
                                : context.getString(R.string.default_script_name))
                .put("entry", language.nativeCode() ? "scripts.Native" + id.replace("-", "") : DEFAULT_ENTRY)
                .put(
                        "source",
                        language.nativeCode()
                                ? NativeCompiler.template(language)
                                : String.format(
                                        Locale.ROOT,
                                        language == ScriptCompiler.Language.JAVA ? JAVA_TEMPLATE : KOTLIN_TEMPLATE,
                                        context.getString(
                                                R.string.script_template_comment,
                                                "context.hookUnique(...)",
                                                "context.hook(...)")))
                .put("language", language.name())
                .put("modified", System.currentTimeMillis()));
        write(doc);
        return doc;
    }

    synchronized Document duplicate(Document original) throws Exception {
        Document current = load(original.id);
        current.requireEditRevision(original.editRevision());
        if (list().size() >= 32) throw new IOException(context.getString(R.string.library_full));
        String id = UUID.randomUUID().toString();
        String title = context.getString(
                R.string.ui_copy_name, current.title.substring(0, Math.min(70, current.title.length())));
        Document copy = new Document(new JSONObject()
                .put("id", id)
                .put("title", title)
                .put("entry", current.entry)
                .put("language", current.language.name())
                .put("source", current.source)
                .put("nativeLibraries", current.nativeJson())
                .put("modified", System.currentTimeMillis()));
        try {
            Files.createDirectories(directory(id).toPath());
            for (NativeLibraryFile library : nativeLibraries(current))
                writeAtomic(nativeFile(id, library.sha256), library.bytes());
            write(copy);
            return copy;
        } catch (Exception failure) {
            deleteTree(directory(id).toPath());
            throw failure;
        }
    }

    public synchronized Document save(String id, String title, String entry, String source) throws Exception {
        return save(id, title, entry, source, null);
    }

    public synchronized Document save(String id, String title, String entry, String source, String editRevision)
            throws Exception {
        if (title == null || title.trim().isEmpty() || title.length() > 80)
            throw new IllegalArgumentException(context.getString(R.string.invalid_script_name));
        ScriptCompiler.validateInput(entry, source);
        Document old = load(id);
        if (editRevision != null) old.requireEditRevision(editRevision);
        JSONObject data = old.json()
                .put("title", title.trim())
                .put("entry", entry)
                .put("source", source)
                .put("modified", System.currentTimeMillis());
        return update(old, data);
    }

    private Document update(Document old, JSONObject data) throws Exception {
        data.put("modified", System.currentTimeMillis());
        if (!old.revision.equals(new Document(data).revision))
            data.put("builtRevision", "")
                    .put("buildFingerprint", "")
                    .put("artifact", "")
                    .put("artifactHash", "")
                    .put("diagnostics", "[]");
        Document updated = new Document(data);
        write(updated);
        if (!updated.artifact.equals(old.artifact)) removeArtifact(old);
        cleanNativeFiles(updated);
        return updated;
    }

    public synchronized Document addNativeLibrary(String id, String name, byte[] bytes) throws Exception {
        return addNativeLibrary(id, name, bytes, null);
    }

    public synchronized Document addNativeLibrary(String id, String name, byte[] bytes, String editRevision)
            throws Exception {
        if (bytes.length > ScriptCompiler.MAX_OUTPUT_BYTES)
            throw new IOException(context.getString(R.string.library_too_large));
        NativeLibraryFile parsed = NativeLibraryFile.read(name, false, bytes);
        Document old = load(id);
        if (editRevision != null) old.requireEditRevision(editRevision);
        if (old.language.nativeCode() && NativeCompiler.libraryName(old.entry).equals(name))
            throw new IOException(context.getString(R.string.reserved_library_name));
        cleanNativeFiles(old);
        boolean entry = !old.language.nativeCode() && old.nativeLibraries.isEmpty();
        JSONArray files = new JSONArray();
        for (NativeAttachment library : old.nativeLibraries) {
            if (library.name.equals(name)) entry = library.entry;
            if (!(library.name.equals(name) && library.abi.equals(parsed.abi))) files.put(library.json());
        }
        files.put(new JSONObject()
                .put("abi", parsed.abi)
                .put("name", name)
                .put("sha256", parsed.sha256)
                .put("size", bytes.length)
                .put("entry", entry));
        JSONObject data = old.json().put("nativeLibraries", files);
        new Document(data); // Validate the entire attachment set before writing a new file.
        writeAtomic(nativeFile(id, parsed.sha256), parsed.bytes());
        try {
            return update(old, data);
        } catch (Exception failure) {
            try {
                cleanNativeFiles(load(id));
            } catch (Exception cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    public synchronized Document removeNativeLibrary(String id, String abi, String name, String editRevision)
            throws Exception {
        Document old = load(id);
        if (editRevision != null) old.requireEditRevision(editRevision);
        JSONArray files = new JSONArray();
        for (NativeAttachment library : old.nativeLibraries)
            if (!(library.abi.equals(abi) && library.name.equals(name))) files.put(library.json());
        return update(old, old.json().put("nativeLibraries", files));
    }

    public synchronized Document nativeEntry(String id, String name, boolean entry) throws Exception {
        return nativeEntry(id, name, entry, null);
    }

    public synchronized Document nativeEntry(String id, String name, boolean entry, String editRevision)
            throws Exception {
        Document old = load(id);
        if (editRevision != null) old.requireEditRevision(editRevision);
        JSONArray files = new JSONArray();
        for (NativeAttachment library : old.nativeLibraries)
            files.put(library.name.equals(name) ? library.json().put("entry", entry) : library.json());
        return update(old, old.json().put("nativeLibraries", files));
    }

    private File nativeFile(String id, String sha256) {
        return new File(directory(id), "native-" + sha256 + ".so");
    }

    private void cleanNativeFiles(Document document) throws IOException {
        Set<String> retained = new HashSet<>();
        for (NativeAttachment library : document.nativeLibraries)
            retained.add(nativeFile(document.id, library.sha256).getName());
        File[] files = directory(document.id).listFiles();
        if (files != null)
            for (File file : files)
                if (file.getName().matches("native-[0-9a-f]{64}\\.so") && !retained.contains(file.getName()))
                    Files.deleteIfExists(file.toPath());
    }

    private void pruneOrphanArtifacts(Document document) {
        File[] files = directory(document.id).listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.getName().matches("artifact-[0-9a-f]{64}\\.dexs")
                    && !file.getName().equals(document.artifact)) {
                try {
                    Files.deleteIfExists(file.toPath());
                } catch (IOException ignored) {
                    // Cleanup is best effort; a read of valid metadata must remain available.
                }
            }
        }
    }

    private List<NativeLibraryFile> nativeLibraries(Document document) throws Exception {
        List<NativeLibraryFile> libraries = new ArrayList<>();
        for (NativeAttachment attachment : document.nativeLibraries) {
            byte[] bytes;
            try (InputStream input = new FileInputStream(nativeFile(document.id, attachment.sha256))) {
                bytes = readBounded(context, input, attachment.size);
            }
            NativeLibraryFile library = NativeLibraryFile.read(attachment.name, attachment.entry, bytes);
            if (bytes.length != attachment.size
                    || !library.abi.equals(attachment.abi)
                    || !library.sha256.equals(attachment.sha256))
                throw new IOException(context.getString(R.string.library_check_failed, attachment.name));
            libraries.add(library);
        }
        return libraries;
    }

    public synchronized boolean publish(String id, String expectedRevision, ScriptCompiler.Result result)
            throws Exception {
        Document current = load(id);
        if (!current.revision.equals(expectedRevision)) return false;
        JSONArray diagnostics = new JSONArray();
        for (ScriptCompiler.Problem p : result.problems)
            diagnostics.put(new JSONObject()
                    .put("stage", p.stage)
                    .put("severity", p.severity)
                    .put("line", p.line)
                    .put("column", p.column)
                    .put("message", p.message));
        JSONObject data = current.json()
                .put("diagnostics", diagnostics.toString())
                .put("builtRevision", "")
                .put("buildFingerprint", "")
                .put("artifact", "")
                .put("artifactHash", "");
        File published = null;
        if (result.success()) {
            if (current.language.nativeCode() != (result.nativeLibrary != null))
                throw new IOException(context.getString(R.string.compile_type_mismatch));
            String currentFingerprint = CompilerFingerprint.current(context, current.language);
            if (result.buildFingerprint.isEmpty() || !result.buildFingerprint.equals(currentFingerprint))
                throw new IOException(context.getString(R.string.compiler_changed));
            byte[] bytes;
            try (InputStream input = new FileInputStream(result.artifact)) {
                bytes = readBounded(context, input, ScriptCompiler.MAX_OUTPUT_BYTES);
            }
            List<NativeLibraryFile> libraries = nativeLibraries(current);
            if (result.nativeLibrary != null) {
                try (InputStream input = new FileInputStream(result.nativeLibrary)) {
                    libraries.add(NativeLibraryFile.read(
                            NativeCompiler.libraryName(current.entry),
                            true,
                            readBounded(context, input, ScriptCompiler.MAX_OUTPUT_BYTES)));
                }
            }
            if (!libraries.isEmpty())
                bytes = NativeBundleWriter.attach(bytes, libraries, ScriptCompiler.MAX_OUTPUT_BYTES);
            String digest = BundleSigner.sha256Hex(bytes), name = "artifact-" + digest + ".dexs";
            published = new File(directory(id), name);
            writeAtomic(published, bytes);
            data.put("builtRevision", expectedRevision)
                    .put("buildFingerprint", result.buildFingerprint)
                    .put("artifact", name)
                    .put("artifactHash", digest);
        }
        Document updated = new Document(data);
        try {
            write(updated);
        } catch (Exception failure) {
            if (published != null && !updated.artifact.equals(current.artifact))
                Files.deleteIfExists(published.toPath());
            throw failure;
        }
        if (!updated.artifact.equals(current.artifact)) removeArtifact(current);
        return true;
    }

    public synchronized InputStream openCompiled(String id) throws Exception {
        Document doc = load(id);
        if (!doc.compiled()) throw new IllegalStateException(context.getString(R.string.compile_first));
        File file = artifactFile(doc);
        byte[] data;
        try (InputStream input = new FileInputStream(file)) {
            data = readBounded(context, input, ScriptCompiler.MAX_OUTPUT_BYTES);
        }
        if (!BundleSigner.sha256Hex(data).equals(doc.artifactHash))
            throw new IOException(context.getString(R.string.artifact_check_failed));
        return new ByteArrayInputStream(data);
    }

    public synchronized void delete(String id) throws Exception {
        File directory = directory(id);
        // Persist navigation before removing source, including unconfirmed first deployments.
        if (directory.exists() && hasDeploymentRecord(id)) rememberDeployment(id);
        deleteTree(directory.toPath());
    }

    private File artifactFile(Document doc) throws IOException {
        if (!doc.artifact.matches("artifact-[0-9a-f]{64}\\.dexs") || !doc.artifactHash.matches("[0-9a-f]{64}"))
            throw new IOException(context.getString(R.string.invalid_artifact_record));
        return new File(directory(doc.id), doc.artifact);
    }

    private void removeArtifact(Document doc) throws Exception {
        if (!doc.artifact.isEmpty()) Files.deleteIfExists(artifactFile(doc).toPath());
    }

    private void write(Document doc) throws Exception {
        Files.createDirectories(directory(doc.id).toPath());
        writeAtomic(
                new File(directory(doc.id), "script.json"),
                doc.json().toString().getBytes(StandardCharsets.UTF_8));
    }

    static void writeAtomic(File file, byte[] bytes) throws IOException {
        AtomicFile atomic = new AtomicFile(file);
        FileOutputStream output = null;
        try {
            output = atomic.startWrite();
            output.write(bytes);
            atomic.finishWrite(output);
        } catch (IOException failure) {
            if (output != null) atomic.failWrite(output);
            throw failure;
        }
    }

    static byte[] readBounded(Context context, InputStream input, int max) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (count > max - output.size()) throw new IOException(context.getString(R.string.file_too_large));
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    static void deleteTree(Path path) throws IOException {
        if (!Files.exists(path)) return;
        try (var paths = Files.walk(path)) {
            for (Path file : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator)
                Files.deleteIfExists(file);
        }
    }
}
