package io.github.xiaotong6666.meowscope.editor;

import android.content.Context;
import android.util.AtomicFile;
import io.github.xiaotong6666.meowscope.bundle.BundleSigner;
import io.github.xiaotong6666.meowscope.compiler.JavaScriptCompiler;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.json.*;

/** Controller-private source library. Metadata replacement is atomic; build publication checks the source revision. */
public final class ScriptLibrary {
    public static final String DEFAULT_ENTRY = "scripts.Main";
    public static final String DEFAULT_SOURCE = "package scripts;\n\n"
            + "import io.github.xiaotong6666.meowscope.scriptapi.*;\n\n"
            + "public final class Main implements DynamicScript {\n"
            + "    @Override public void onStart(ScriptContext context) throws Exception {\n"
            + "        context.log(\"Hello from \" + context.target().packageName());\n"
            + "        context.onClose(() -> context.log(\"Resources closed\"));\n"
            + "        // 使用 context.hookUnique(...) 或 context.hook(...) 注册 Hook。\n"
            + "    }\n\n"
            + "    @Override public void onStop(ScriptContext context) {\n"
            + "        context.log(\"Script stopped\");\n"
            + "    }\n}\n";
    private static ScriptLibrary singleton;

    public static synchronized ScriptLibrary get(Context context) {
        if (singleton == null) singleton = new ScriptLibrary(new File(context.getFilesDir(), "scripts-v1"));
        return singleton;
    }

    private final File root;

    private ScriptLibrary(File root) {
        this.root = root;
    }

    public static final class Document {
        public final String id, title, entry, source, revision, builtRevision, artifact, artifactHash;
        public final String diagnostics;
        public final long modified;

        private Document(JSONObject data) throws Exception {
            id = data.getString("id");
            validateId(id);
            title = data.getString("title");
            entry = data.getString("entry");
            source = data.getString("source");
            JavaScriptCompiler.validateInput(entry, source);
            revision = JavaScriptCompiler.revision(entry, source);
            builtRevision = data.optString("builtRevision");
            artifact = data.optString("artifact");
            artifactHash = data.optString("artifactHash");
            diagnostics = data.optString("diagnostics", "[]");
            modified = data.optLong("modified");
        }

        public String scriptId() {
            return "local." + id;
        }

        public boolean compiled() {
            return revision.equals(builtRevision) && !artifact.isEmpty();
        }

        private JSONObject json() throws Exception {
            return new JSONObject()
                    .put("id", id)
                    .put("title", title)
                    .put("entry", entry)
                    .put("source", source)
                    .put("builtRevision", builtRevision)
                    .put("artifact", artifact)
                    .put("artifactHash", artifactHash)
                    .put("diagnostics", diagnostics)
                    .put("modified", modified);
        }
    }

    public static void validateId(String id) {
        if (id == null || !id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("无效的脚本身份");
    }

    private File directory(String id) {
        validateId(id);
        return new File(root, id);
    }

    public synchronized Document load(String id) throws Exception {
        AtomicFile metadata = new AtomicFile(new File(directory(id), "script.json"));
        try (InputStream input = metadata.openRead()) {
            byte[] data = readBounded(input, 2 * 1024 * 1024);
            Document result = new Document(new JSONObject(new String(data, StandardCharsets.UTF_8)));
            if (!id.equals(result.id)) throw new IOException("脚本身份不匹配");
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
        if (list().size() >= 32) throw new IOException("脚本库最多保存 32 个脚本");
        String id = UUID.randomUUID().toString();
        Document doc = new Document(new JSONObject()
                .put("id", id)
                .put("title", "新脚本")
                .put("entry", DEFAULT_ENTRY)
                .put("source", DEFAULT_SOURCE)
                .put("modified", System.currentTimeMillis()));
        write(doc);
        return doc;
    }

    public synchronized Document save(String id, String title, String entry, String source) throws Exception {
        if (title == null || title.trim().isEmpty() || title.length() > 80)
            throw new IllegalArgumentException("名称须为 1～80 字符");
        JavaScriptCompiler.validateInput(entry, source);
        Document old = load(id);
        JSONObject data = old.json()
                .put("title", title.trim())
                .put("entry", entry)
                .put("source", source)
                .put("modified", System.currentTimeMillis());
        if (!old.revision.equals(JavaScriptCompiler.revision(entry, source)))
            data.put("builtRevision", "")
                    .put("artifact", "")
                    .put("artifactHash", "")
                    .put("diagnostics", "[]");
        Document updated = new Document(data);
        write(updated);
        if (!updated.artifact.equals(old.artifact)) removeArtifact(old);
        return updated;
    }

    public synchronized boolean publish(String id, String expectedRevision, JavaScriptCompiler.Result result)
            throws Exception {
        Document current = load(id);
        if (!current.revision.equals(expectedRevision)) return false;
        JSONArray diagnostics = new JSONArray();
        for (JavaScriptCompiler.Problem p : result.problems)
            diagnostics.put(new JSONObject()
                    .put("stage", p.stage)
                    .put("severity", p.severity)
                    .put("line", p.line)
                    .put("column", p.column)
                    .put("message", p.message));
        JSONObject data = current.json()
                .put("diagnostics", diagnostics.toString())
                .put("builtRevision", "")
                .put("artifact", "")
                .put("artifactHash", "");
        File published = null;
        if (result.success()) {
            byte[] bytes;
            try (InputStream input = new FileInputStream(result.artifact)) {
                bytes = readBounded(input, JavaScriptCompiler.MAX_OUTPUT_BYTES);
            }
            String digest = BundleSigner.sha256Hex(bytes), name = "artifact-" + digest + ".dexs";
            published = new File(directory(id), name);
            writeAtomic(published, bytes);
            data.put("builtRevision", expectedRevision).put("artifact", name).put("artifactHash", digest);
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
        if (!doc.compiled()) throw new IllegalStateException("当前源码尚未编译成功，请回编辑页编译");
        File file = artifactFile(doc);
        byte[] data;
        try (InputStream input = new FileInputStream(file)) {
            data = readBounded(input, JavaScriptCompiler.MAX_OUTPUT_BYTES);
        }
        if (!BundleSigner.sha256Hex(data).equals(doc.artifactHash)) throw new IOException("编译产物校验失败，请重新编译");
        return new ByteArrayInputStream(data);
    }

    public synchronized void delete(String id) throws Exception {
        deleteTree(directory(id).toPath());
    }

    private File artifactFile(Document doc) throws IOException {
        if (!doc.artifact.matches("artifact-[0-9a-f]{64}\\.dexs") || !doc.artifactHash.matches("[0-9a-f]{64}"))
            throw new IOException("无效的编译产物记录");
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

    static byte[] readBounded(InputStream input, int max) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (count > max - output.size()) throw new IOException("文件超过大小限制");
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
