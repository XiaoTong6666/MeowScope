package io.github.xiaotong6666.meowscope.bundle;

import java.io.*;

/** Shared verifier for live and startup artifacts. Caller must first authenticate the transport/provenance. */
public final class ArtifactVerifier {
    public static DexsBundleReader.Bundle read(InputStream in, int size, String digest) throws Exception {
        if (size < 1 || size > 8 * 1024 * 1024 || digest == null || !digest.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Invalid artifact descriptor");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer)) != -1) {
            if (count > size - out.size()) throw new IOException("Artifact size mismatch");
            out.write(buffer, 0, count);
        }
        byte[] bytes = out.toByteArray();
        if (bytes.length != size || !BundleSigner.sha256Hex(bytes).equals(digest))
            throw new IOException("Artifact digest/size mismatch");
        return new DexsBundleReader().read(new ByteArrayInputStream(bytes), new DexsBundleReader.Trust() {
            public boolean allowUnsigned() {
                return true;
            }

            public byte[] keyFor(BundleMeta meta) {
                return null;
            }
        });
    }

    private ArtifactVerifier() {}
}
