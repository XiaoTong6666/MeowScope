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
import android.os.*;
import android.provider.OpenableColumns;
import android.system.*;
import java.io.*;

/** Test-owned source: holds a pipe writer open and deliberately does not cooperate with cancellation. */
public final class IdleDocumentProvider extends ContentProvider {
    private ParcelFileDescriptor writer;
    private boolean opened;

    private void authorize() {
        if (!"io.github.xiaotong6666.meowscope".equals(getCallingPackage()))
            throw new SecurityException("Controller only");
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        authorize();
        MatrixCursor result = new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME});
        result.addRow(new Object[] {"/native".equals(uri.getPath()) ? "libblocked.so" : "blocked.dexs"});
        return result;
    }

    @Override
    public synchronized ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        authorize();
        if (!"r".equals(mode)) throw new FileNotFoundException("Read only");
        try {
            if (writer != null) writer.close();
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            writer = pipe[1];
            opened = true;
            return pipe[0];
        } catch (IOException failure) {
            throw new FileNotFoundException("Cannot create test pipe");
        }
    }

    @Override
    public synchronized Bundle call(String method, String argument, Bundle input) {
        authorize();
        Bundle result = new Bundle();
        try {
            if ("release".equals(method)) {
                if (writer != null) writer.close();
                writer = null;
                opened = false;
                return result;
            }
            result.putBoolean("opened", opened);
            result.putBoolean("writerHeld", writer != null);
            if (writer != null) {
                StructPollfd status = new StructPollfd();
                status.fd = writer.getFileDescriptor();
                status.events = (short) (OsConstants.POLLOUT | OsConstants.POLLERR);
                Os.poll(new StructPollfd[] {status}, 0);
                result.putBoolean("readerClosed", (status.revents & OsConstants.POLLERR) != 0);
            }
            return result;
        } catch (IOException | ErrnoException failure) {
            throw new IllegalStateException("Cannot inspect test pipe", failure);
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
    public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
