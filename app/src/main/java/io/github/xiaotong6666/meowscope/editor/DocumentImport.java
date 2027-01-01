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

package io.github.xiaotong6666.meowscope.editor;

import static io.github.xiaotong6666.meowscope.protocol.ControlProtocol.MAX_UPLOAD;

import android.content.res.AssetFileDescriptor;
import android.os.*;
import android.system.*;
import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Shared bounded document I/O for bundles and native attachments; callers own publication. */
public final class DocumentImport {
    private DocumentImport() {}

    // A non-cooperative remote query must not create one leaked thread/Activity per retry.
    private static final ThreadPoolExecutor IMPORTS = new ThreadPoolExecutor(
            1,
            1,
            0,
            TimeUnit.MILLISECONDS,
            new SynchronousQueue<>(),
            runnable -> {
                Thread thread = new Thread(runnable, "meowscope-document-import");
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());
    private static final ThreadPoolExecutor IMPORT_CANCELLATIONS = new ThreadPoolExecutor(
            1,
            1,
            0,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(1),
            runnable -> {
                Thread thread = new Thread(runnable, "meowscope-document-cancel");
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());

    public static void execute(Runnable work) {
        IMPORTS.execute(work);
    }

    /** Cancellation remains independent of Activity and does not close an fd from under a native read. */
    public static final class ImportCancellation {
        private static final int READING = 0, CANCELED = 1, SAVING = 2, DONE = 3;
        private final AtomicInteger phase = new AtomicInteger(READING);
        public final CancellationSignal signal = new CancellationSignal();

        public boolean cancel() {
            if (phase.get() == CANCELED) return true;
            if (!phase.compareAndSet(READING, CANCELED)) return false;
            try {
                IMPORT_CANCELLATIONS.execute(() -> {
                    try {
                        signal.cancel();
                    } catch (RuntimeException ignored) {
                    }
                });
            } catch (RejectedExecutionException busy) {
                // Local poll/read cancellation still applies. Remote provider cancellation is cooperative only.
            }
            return true;
        }

        public void check() {
            if (phase.get() == CANCELED) throw new OperationCanceledException("Document import canceled");
        }

        public void saving() {
            if (!phase.compareAndSet(READING, SAVING)) throw new OperationCanceledException("Document import canceled");
        }

        public void done() {
            phase.compareAndSet(SAVING, DONE);
            phase.compareAndSet(READING, DONE);
        }

        public boolean canceled() {
            return phase.get() == CANCELED;
        }
    }

    /** Owns the AFD on the reading thread. Nonblocking reads + finite poll cancel a still-open pipe. */
    public static final class PollingDocumentInputStream extends InputStream {
        private final AssetFileDescriptor asset;
        private final FileDescriptor descriptor;
        private final boolean reopened;
        private final ImportCancellation cancellation;
        private long remaining;
        private boolean closed, eof;

        public static PollingDocumentInputStream take(AssetFileDescriptor asset, ImportCancellation cancellation)
                throws IOException {
            return take(asset, cancellation, MAX_UPLOAD);
        }

        public static PollingDocumentInputStream take(
                AssetFileDescriptor asset, ImportCancellation cancellation, long limit) throws IOException {
            try {
                return new PollingDocumentInputStream(asset, cancellation, limit);
            } catch (IOException | RuntimeException | Error failure) {
                try {
                    asset.close();
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        private PollingDocumentInputStream(AssetFileDescriptor asset, ImportCancellation cancellation, long limit)
                throws IOException {
            this.asset = asset;
            this.cancellation = cancellation;
            cancellation.check();
            remaining = asset.getDeclaredLength();
            if (remaining > limit)
                throw new IOException(limit == MAX_UPLOAD ? "Upload exceeds 8 MiB" : "Document exceeds size limit");
            FileDescriptor reading = asset.getFileDescriptor();
            boolean separate = false;
            try {
                if (Build.VERSION.SDK_INT >= 30) {
                    int flags = Os.fcntlInt(reading, OsConstants.F_GETFL, 0);
                    Os.fcntlInt(reading, OsConstants.F_SETFL, flags | OsConstants.O_NONBLOCK);
                } else {
                    // Public API 21 path. Reject descriptors (for example sockets) which cannot be reopened;
                    // never silently fall back to an uncancellable blocking read on older Android.
                    reading = Os.open(
                            "/proc/self/fd/" + asset.getParcelFileDescriptor().getFd(),
                            OsConstants.O_RDONLY | OsConstants.O_NONBLOCK | OsConstants.O_CLOEXEC,
                            0);
                    separate = true;
                }
                try {
                    Os.lseek(reading, asset.getStartOffset(), OsConstants.SEEK_SET);
                } catch (ErrnoException notSeekable) {
                    if (asset.getStartOffset() != 0 || notSeekable.errno != OsConstants.ESPIPE) throw notSeekable;
                }
            } catch (ErrnoException failure) {
                if (separate)
                    try {
                        Os.close(reading);
                    } catch (ErrnoException cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                throw new IOException("Cannot prepare nonblocking document descriptor", failure);
            }
            descriptor = reading;
            reopened = separate;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int count = read(one, 0, 1);
            return count < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] bytes, int offset, int count) throws IOException {
            if (offset < 0 || count < 0 || offset > bytes.length - count) throw new IndexOutOfBoundsException();
            if (count == 0) return 0;
            if (eof) return -1;
            if (closed) throw new IOException("Document stream closed");
            cancellation.check();
            if (remaining == 0) return finish();
            StructPollfd poll = new StructPollfd();
            poll.fd = descriptor;
            poll.events = (short) (OsConstants.POLLIN | OsConstants.POLLHUP | OsConstants.POLLERR);
            while (true) {
                cancellation.check();
                try {
                    if (Os.poll(new StructPollfd[] {poll}, 100) == 0) continue;
                    if ((poll.revents & (OsConstants.POLLNVAL | OsConstants.POLLERR)) != 0)
                        throw new IOException("Document descriptor failed");
                    cancellation.check();
                    int length = remaining < 0 ? count : (int) Math.min(count, remaining);
                    int read = Os.read(descriptor, bytes, offset, length);
                    if (read == 0) return finish();
                    if (remaining > 0) remaining -= read;
                    return read;
                } catch (ErrnoException failure) {
                    if (failure.errno == OsConstants.EAGAIN || failure.errno == OsConstants.EINTR) continue;
                    throw new IOException("Document read failed", failure);
                }
            }
        }

        private int finish() throws IOException {
            eof = true;
            try {
                ParcelFileDescriptor descriptor = asset.getParcelFileDescriptor();
                if (descriptor.canDetectErrors()) descriptor.checkError();
                return -1;
            } finally {
                close();
            }
        }

        @Override
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            IOException failure = null;
            if (reopened) {
                try {
                    Os.close(descriptor);
                } catch (ErrnoException error) {
                    failure = new IOException("Cannot close document read descriptor", error);
                }
            }
            try {
                asset.close();
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
            if (failure != null) throw failure;
        }
    }
}
