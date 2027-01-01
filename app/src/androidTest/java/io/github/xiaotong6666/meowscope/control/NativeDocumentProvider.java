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

package io.github.xiaotong6666.meowscope.control;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;
import java.nio.file.Files;
import java.util.zip.*;

/** Test-owned document picker source backed only by the installed Debug native fixture. */
public final class NativeDocumentProvider extends ContentProvider {
    private void authorize() {
        if (!"io.github.xiaotong6666.meowscope".equals(getCallingPackage()))
            throw new SecurityException("Controller only");
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] arguments, String order) {
        authorize();
        MatrixCursor cursor = new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME});
        cursor.addRow(new Object[] {uri.getLastPathSegment()});
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        authorize();
        String path = uri.getPath();
        if (!"r".equals(mode)
                || path == null
                || !path.matches("/(arm64-v8a|armeabi-v7a|x86_64|x86|invalid)/lib[A-Za-z0-9_.-]+\\.so"))
            throw new FileNotFoundException("Fixture path/mode");
        try {
            File file = new File(getContext().getCacheDir(), "native-editor-document.so");
            if (path.startsWith("/invalid/")) Files.write(file.toPath(), new byte[64]);
            else {
                var assets = getContext()
                        .createPackageContext("io.github.xiaotong6666.meowscope", 0)
                        .getAssets();
                boolean found = false;
                try (ZipInputStream zip = new ZipInputStream(assets.open("lsp-native.dexs"))) {
                    ZipEntry entry;
                    while ((entry = zip.getNextEntry()) != null) {
                        if (!entry.getName().equals("lib" + path)) continue;
                        try (OutputStream output = new FileOutputStream(file)) {
                            byte[] bytes = new byte[8192];
                            int count;
                            while ((count = zip.read(bytes)) != -1) output.write(bytes, 0, count);
                        }
                        found = true;
                        break;
                    }
                }
                if (!found) throw new FileNotFoundException("No native fixture for ABI");
            }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (Exception failure) {
            throw new FileNotFoundException(failure.toString());
        }
    }

    @Override
    public String getType(Uri uri) {
        return "application/octet-stream";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] arguments) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] arguments) {
        throw new UnsupportedOperationException();
    }
}
