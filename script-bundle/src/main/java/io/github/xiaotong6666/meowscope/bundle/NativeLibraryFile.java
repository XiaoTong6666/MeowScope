package io.github.xiaotong6666.meowscope.bundle;

/** Verified native attachment. This is artifact metadata, not a Hook API. */
public final class NativeLibraryFile {
    public final String abi, name, sha256;
    public final boolean entry;
    private final byte[] bytes;

    NativeLibraryFile(String abi, String name, String sha256, boolean entry, byte[] bytes) {
        this.abi = abi;
        this.name = name;
        this.sha256 = sha256;
        this.entry = entry;
        this.bytes = bytes;
    }

    public byte[] bytes() {
        return bytes.clone();
    }
}
