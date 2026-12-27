package io.github.xiaotong6666.meowscope.control;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/** Test-owned writable content URI; validates the production JSONL exporter without touching user documents. */
public final class TimelineExportProvider extends ContentProvider {
    private File file() {
        if (!"io.github.xiaotong6666.meowscope".equals(getCallingPackage()))
            throw new SecurityException("Controller only");
        return new File(getContext().getCacheDir(), "observation-export.jsonl");
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"/timeline".equals(uri.getPath()) || !"wt".equals(mode))
            throw new FileNotFoundException("Fixture path/mode");
        return ParcelFileDescriptor.open(
                file(),
                ParcelFileDescriptor.MODE_CREATE
                        | ParcelFileDescriptor.MODE_TRUNCATE
                        | ParcelFileDescriptor.MODE_WRITE_ONLY);
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        File file = file();
        Bundle result = new Bundle();
        try {
            if ("reset".equals(method)) {
                Files.deleteIfExists(file.toPath());
                return result;
            }
            if (!"read".equals(method) || !file.isFile() || file.length() > 5 * 1024 * 1024)
                throw new IllegalStateException("Invalid export fixture");
            result.putStringArrayList(
                    "rows", new ArrayList<>(Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)));
            return result;
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Override
    public String getType(Uri uri) {
        return "application/x-ndjson";
    }

    @Override
    public Cursor query(Uri uri, String[] p, String s, String[] a, String o) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String s, String[] a) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues v, String s, String[] a) {
        throw new UnsupportedOperationException();
    }
}
