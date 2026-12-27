package io.github.xiaotong6666.meowscope.scriptapi;

import java.util.Objects;

public final class ScriptTarget {
    private final String packageName;
    private final String processName;
    private final ClassLoader classLoader;
    private final java.util.List<String> apkPaths;
    private final String role;

    public ScriptTarget(String packageName, String processName, ClassLoader classLoader) {
        this(packageName, processName, classLoader, java.util.Collections.emptyList());
    }

    public ScriptTarget(
            String packageName, String processName, ClassLoader classLoader, java.util.List<String> apkPaths) {
        this(packageName, processName, classLoader, apkPaths, "app");
    }

    public ScriptTarget(
            String packageName,
            String processName,
            ClassLoader classLoader,
            java.util.List<String> apkPaths,
            String role) {
        this.packageName = Objects.requireNonNull(packageName);
        this.processName = Objects.requireNonNull(processName);
        this.classLoader = Objects.requireNonNull(classLoader);
        if (!java.util.List.of("app", "ISOLATED_CHILD", "APP_ZYGOTE_CHILD", "APP_ZYGOTE_PARENT")
                .contains(role)) throw new IllegalArgumentException("Invalid process role");
        this.role = role;
        for (String path : apkPaths)
            if (path == null || path.isEmpty()) throw new IllegalArgumentException("Invalid APK source");
        this.apkPaths = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(apkPaths));
    }

    public java.util.List<String> apkPaths() {
        return apkPaths;
    }

    public String packageName() {
        return packageName;
    }

    public String processName() {
        return processName;
    }

    public String role() {
        return role;
    }

    public ClassLoader classLoader() {
        return classLoader;
    }
}
