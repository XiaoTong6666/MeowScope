package io.github.xiaotong6666.meowscope.bundle;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Verified native attachment. This is artifact metadata, not a Hook API. */
public final class NativeLibraryFile {
    public static final int MAX_COUNT = 64;
    static final String NAME_PATTERN = "lib[A-Za-z0-9_+.-]{1,96}\\.so";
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

    public static String path(String abi, String name) throws IOException {
        if (!("arm64-v8a".equals(abi) || "x86_64".equals(abi)) || name == null || !name.matches(NAME_PATTERN))
            throw new IOException("Expected arm64-v8a/x86_64 and libNAME.so");
        return "lib/" + abi + "/" + name;
    }

    public static NativeLibraryFile read(String name, boolean entry, byte[] input) throws Exception {
        byte[] bytes = input.clone();
        if (bytes.length < 64) throw new IOException("Native library is not an ELF64 shared object");
        int machine = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getShort(18);
        String abi = machine == 183 ? "arm64-v8a" : machine == 62 ? "x86_64" : "";
        String path = path(abi, name);
        validateElf(bytes, abi, path);
        return new NativeLibraryFile(abi, name, BundleSigner.sha256Hex(bytes), entry, bytes);
    }

    static void validateElf(byte[] bytes, String abi, String path) throws IOException {
        ByteBuffer header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int machine = abi.equals("arm64-v8a") ? 183 : 62;
        if (bytes.length < 64
                || header.getInt(0) != 0x464c457f
                || bytes[4] != 2
                || bytes[5] != 1
                || header.getShort(16) != 3
                || header.getShort(18) != machine) throw new IOException("Native ELF ABI mismatch: " + path);
    }

    public byte[] bytes() {
        return bytes.clone();
    }
}
