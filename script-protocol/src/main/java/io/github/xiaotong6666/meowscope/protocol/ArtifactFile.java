package io.github.xiaotong6666.meowscope.protocol;

/** Content-addressed upload names, including the original persisted storage format. */
public final class ArtifactFile {
    private static final String PREFIX = "artifact-";
    // Persisted by the original profile format; changing this would orphan existing user uploads.
    private static final String LEGACY_PREFIX = "m3-";

    private ArtifactFile() {}

    public static String name(String digest) {
        requireDigest(digest);
        return PREFIX + digest + ".dexs";
    }

    public static String legacyName(String digest) {
        requireDigest(digest);
        return LEGACY_PREFIX + digest + ".dexs";
    }

    public static boolean matches(String file, String digest) {
        if (digest == null || !digest.matches("[a-f0-9]{64}")) return false;
        return name(digest).equals(file) || legacyName(digest).equals(file);
    }

    public static boolean isUpload(String file) {
        if (file == null) return false;
        String prefix = file.startsWith(PREFIX) ? PREFIX : file.startsWith(LEGACY_PREFIX) ? LEGACY_PREFIX : null;
        return prefix != null && file.substring(prefix.length()).matches("[a-f0-9]{64}\\.dexs");
    }

    private static void requireDigest(String digest) {
        if (digest == null || !digest.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Invalid artifact digest");
    }
}
