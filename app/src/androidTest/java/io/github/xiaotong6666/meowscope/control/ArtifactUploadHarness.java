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

import android.app.Instrumentation;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import io.github.libxposed.service.XposedService;
import io.github.xiaotong6666.meowscope.bundle.BundleSigner;
import io.github.xiaotong6666.meowscope.protocol.ArtifactFile;
import java.io.ByteArrayInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/** Verifies upload compatibility using temporary files owned only by this test. */
final class ArtifactUploadHarness {
    private final ControlState control;
    private final XposedService service;
    private final Set<String> owned = new LinkedHashSet<>();
    private int checks;

    private ArtifactUploadHarness(Instrumentation instrumentation) throws Exception {
        control = ControlState.get(instrumentation.getTargetContext());
        var field = ControlState.class.getDeclaredField("service");
        field.setAccessible(true);
        long deadline = SystemClock.elapsedRealtime() + 15000;
        XposedService ready;
        while ((ready = (XposedService) field.get(control)) == null) {
            if (SystemClock.elapsedRealtime() >= deadline) throw new AssertionError("LSP service unavailable");
            Thread.sleep(100);
        }
        service = ready;
    }

    static Bundle run(Instrumentation instrumentation) throws Exception {
        return new ArtifactUploadHarness(instrumentation).run();
    }

    private void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    private Set<String> files() {
        return new HashSet<>(Arrays.asList(service.listRemoteFiles()));
    }

    private byte[] data() {
        return ("artifact-upload-fixture:" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
    }

    private void write(String name, byte[] bytes) throws Exception {
        if (!owned.contains(name)) {
            check(!files().contains(name), "Fixture must not overwrite an existing upload");
            owned.add(name);
        }
        try (FileOutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(service.openRemoteFile(name))) {
            output.getChannel().truncate(0);
            output.write(bytes);
            output.flush();
            output.getFD().sync();
        }
    }

    private Bundle stage(byte[] bytes) throws Exception {
        return control.stage(new ByteArrayInputStream(bytes));
    }

    private void rejected(byte[] bytes, String reason) throws Exception {
        try {
            stage(bytes);
            throw new AssertionError("Expected upload rejection: " + reason);
        } catch (IOException expected) {
            check(expected.getMessage().contains(reason), "Unexpected rejection: " + expected);
        }
    }

    private Bundle run() throws Exception {
        Set<String> before = files();
        long existing = before.stream().filter(ArtifactFile::isUpload).count();
        check(existing <= 30, "Upload regression needs two free fixture slots");
        byte[] content = data();
        String digest = BundleSigner.sha256Hex(content);
        String legacy = ArtifactFile.legacyName(digest), canonical = ArtifactFile.name(digest);
        check(!before.contains(canonical), "Fixture name collision");
        owned.add(canonical);
        try {
            write(legacy, content);
            check(legacy.equals(stage(content).getString("file")), "Existing legacy upload was not reused");
            check(!files().contains(canonical), "Legacy upload duplicated under the new name");
            String filler = null;
            for (long count = existing + 1; count < 32; count++) {
                byte[] bytes = data();
                filler = ArtifactFile.legacyName(BundleSigner.sha256Hex(bytes));
                write(filler, bytes);
            }
            check(files().stream().filter(ArtifactFile::isUpload).count() == 32, "Quota fixture incomplete");
            check(legacy.equals(stage(content).getString("file")), "Legacy reuse failed at full quota");
            check(files().stream().filter(ArtifactFile::isUpload).count() == 32, "Reuse consumed extra quota");

            byte[] extra = data();
            String extraName = ArtifactFile.name(BundleSigner.sha256Hex(extra));
            check(!before.contains(extraName), "Fixture name collision");
            owned.add(extraName);
            rejected(extra, "Artifact limit reached");
            check(!files().contains(extraName), "Quota rejection created a file");

            write(legacy, new byte[] {1, 2, 3});
            rejected(content, "Content-addressed artifact is incomplete");
            check(!files().contains(canonical), "Corrupt legacy upload silently replaced");
            write(legacy, content);
            check(service.deleteRemoteFile(filler), "Fixture slot was not released");
            write(canonical, content);
            check(canonical.equals(stage(content).getString("file")), "Canonical name was not preferred");
            check(service.deleteRemoteFile(legacy), "Legacy fixture slot was not released");
            check(extraName.equals(stage(extra).getString("file")), "Fresh canonical upload failed");
            check(files().stream().filter(ArtifactFile::isUpload).count() == 32, "Fresh upload quota mismatch");
        } finally {
            for (String name : owned) {
                if (files().contains(name)) service.deleteRemoteFile(name);
            }
            check(before.equals(files()), "Upload regression did not restore the original remote files");
        }
        Bundle result = new Bundle();
        result.putString("stream", "ARTIFACT UPLOAD PASS checks=" + checks + "\n");
        return result;
    }
}
