package io.github.xiaotong6666.meowscope.bundle;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Map;
import org.jf.dexlib2.dexbacked.DexBackedDexFile;
import org.jf.dexlib2.rewriter.DexRewriter;
import org.jf.dexlib2.rewriter.Rewriter;
import org.jf.dexlib2.rewriter.RewriterModule;
import org.jf.dexlib2.rewriter.Rewriters;
import org.jf.dexlib2.writer.io.MemoryDataStore;
import org.jf.dexlib2.writer.pool.DexPool;

/** Rebind verified DEX type references to the names of the running framework's public API. */
public final class DexTypeAliases {
    private DexTypeAliases() {}

    public static ByteBuffer[] apply(ByteBuffer[] sources, Map<String, String> aliases) throws IOException {
        if (aliases.entrySet().stream().allMatch(e -> e.getKey().equals(e.getValue()))) return sources;
        var rewriter = new DexRewriter(new RewriterModule() {
            @Override
            public Rewriter<String> getTypeRewriter(Rewriters rewriters) {
                return type -> {
                    int array = 0;
                    while (array < type.length() && type.charAt(array) == '[') array++;
                    String base = type.substring(array);
                    for (var alias : aliases.entrySet()) {
                        String prefix =
                                alias.getKey().substring(0, alias.getKey().length() - 1);
                        if (base.equals(alias.getKey()) || base.startsWith(prefix + "$"))
                            return type.substring(0, array)
                                    + alias.getValue()
                                            .substring(0, alias.getValue().length() - 1)
                                    + base.substring(prefix.length());
                    }
                    return type;
                };
            }
        });
        ByteBuffer[] output = new ByteBuffer[sources.length];
        for (int i = 0; i < sources.length; i++) {
            ByteBuffer source = sources[i].duplicate();
            byte[] bytes = new byte[source.remaining()];
            source.get(bytes);
            var dex = rewriter.getDexFileRewriter().rewrite(new DexBackedDexFile(null, bytes));
            MemoryDataStore store = new MemoryDataStore();
            try {
                // A real DEX writer reorders type/string/member IDs and regenerates the header.
                DexPool.writeTo(store, dex);
                if (store.getSize() > DexsBundleReader.MAX_DEX_ENTRY_BYTES)
                    throw new IOException("Remapped DEX exceeds size limit");
                output[i] = ByteBuffer.wrap(store.getData()).asReadOnlyBuffer();
            } finally {
                store.close();
            }
        }
        return output;
    }
}
