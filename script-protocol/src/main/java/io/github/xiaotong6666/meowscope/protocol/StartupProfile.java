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

package io.github.xiaotong6666.meowscope.protocol;

import java.io.*;
import java.util.*;

/** Immutable startup configuration. It names a future package/process, never an old PID. */
public final class StartupProfile {
    public static final String GROUP = "meowscope.startup.v1";
    public static final String KEY = "profiles";
    public static final int LIMIT = 32;

    public enum Stage {
        PACKAGE_LOADED,
        PACKAGE_READY
    }

    public final String packageName, processName, scriptId, sha256, file;
    public final long generation, revision;
    public final int size, userId;
    public final Stage stage;

    public StartupProfile(
            String pkg,
            String process,
            String id,
            long generation,
            long revision,
            String sha256,
            int size,
            Stage stage,
            int userId) {
        this(pkg, process, id, generation, revision, sha256, size, stage, userId, ArtifactFile.name(sha256));
    }

    private StartupProfile(
            String pkg,
            String process,
            String id,
            long generation,
            long revision,
            String sha256,
            int size,
            Stage stage,
            int userId,
            String file) {
        if (pkg == null
                || pkg.length() > 255
                || !pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
                || process == null
                || process.length() > 255
                || !(process.equals("*") || process.matches("[A-Za-z][A-Za-z0-9_.:]*")))
            throw new IllegalArgumentException("Invalid startup target");
        CommandFields.scriptId(id);
        if (generation < 1
                || revision < 1
                || userId < 0
                || sha256 == null
                || !sha256.matches("[a-f0-9]{64}")
                || size < 1
                || size > ControlProtocol.MAX_UPLOAD)
            throw new IllegalArgumentException("Invalid startup artifact/version");
        this.packageName = pkg;
        this.processName = process;
        this.scriptId = id;
        this.generation = generation;
        this.revision = revision;
        this.sha256 = sha256;
        if (!ArtifactFile.matches(file, sha256)) throw new IllegalArgumentException("Artifact identity mismatch");
        this.file = file;
        this.size = size;
        this.stage = Objects.requireNonNull(stage);
        this.userId = userId;
    }

    public String key() {
        return userId + "/" + packageName + "/" + processName + "/" + scriptId;
    }

    public boolean matches(String pkg, String process) {
        return packageName.equals(pkg) && (processName.equals("*") || processName.equals(process));
    }

    public String artifactIdentity() {
        return sha256 + ":" + size + ":1";
    }

    public StartupProfile withArtifactFile(String file) {
        return new StartupProfile(
                packageName, processName, scriptId, generation, revision, sha256, size, stage, userId, file);
    }

    public static String encode(Collection<StartupProfile> profiles) {
        if (profiles.size() > LIMIT) throw new IllegalArgumentException("Startup profile limit exceeded");
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(2);
            out.writeInt(profiles.size());
            Set<String> keys = new HashSet<>();
            for (StartupProfile p : profiles) {
                if (!keys.add(p.key())) throw new IllegalArgumentException("Duplicate startup profile");
                out.writeUTF(p.packageName);
                out.writeUTF(p.processName);
                out.writeUTF(p.scriptId);
                out.writeLong(p.generation);
                out.writeLong(p.revision);
                out.writeUTF(p.sha256);
                out.writeInt(p.size);
                out.writeUTF(p.stage.name());
                out.writeInt(p.userId);
                out.writeUTF(p.file);
            }
            out.flush();
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static List<StartupProfile> decode(String encoded) {
        if (encoded == null || encoded.isEmpty()) return Collections.emptyList();
        if (encoded.length() > 65536) throw new IllegalArgumentException("Oversized startup configuration");
        try {
            DataInputStream in = new DataInputStream(
                    new ByteArrayInputStream(Base64.getDecoder().decode(encoded)));
            int version = in.readInt();
            if (version != 1 && version != 2) throw new IllegalArgumentException("Unsupported startup configuration");
            int count = in.readInt();
            if (count < 0 || count > LIMIT) throw new IllegalArgumentException("Invalid startup profile count");
            List<StartupProfile> result = new ArrayList<>();
            Set<String> keys = new HashSet<>();
            for (int i = 0; i < count; i++) {
                StartupProfile p = new StartupProfile(
                        in.readUTF(),
                        in.readUTF(),
                        in.readUTF(),
                        in.readLong(),
                        in.readLong(),
                        in.readUTF(),
                        in.readInt(),
                        Stage.valueOf(in.readUTF()),
                        in.readInt());
                p = p.withArtifactFile(version == 1 ? ArtifactFile.legacyName(p.sha256) : in.readUTF());
                if (!keys.add(p.key())) throw new IllegalArgumentException("Duplicate startup profile");
                result.add(p);
            }
            if (in.read() != -1) throw new IllegalArgumentException("Trailing startup configuration data");
            return Collections.unmodifiableList(result);
        } catch (IOException malformed) {
            throw new IllegalArgumentException("Malformed startup configuration", malformed);
        }
    }
}
