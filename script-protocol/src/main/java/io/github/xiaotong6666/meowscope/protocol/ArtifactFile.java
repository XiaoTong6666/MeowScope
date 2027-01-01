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

/** Content-addressed upload names, including the original persisted storage format. */
public final class ArtifactFile {
    private static final String PREFIX = "artifact-";
    // Persisted by the original profile format; changing this would orphan existing user uploads.
    private static final String LEGACY_PREFIX = "m3-";

    private ArtifactFile() {}

    public static String name(String digest) {
        requireDigest(digest);
        return PREFIX + digest + ".dexs";
    }

    public static String legacyName(String digest) {
        requireDigest(digest);
        return LEGACY_PREFIX + digest + ".dexs";
    }

    public static boolean matches(String file, String digest) {
        if (digest == null || !digest.matches("[a-f0-9]{64}")) return false;
        return name(digest).equals(file) || legacyName(digest).equals(file);
    }

    public static boolean isUpload(String file) {
        if (file == null) return false;
        String prefix = file.startsWith(PREFIX) ? PREFIX : file.startsWith(LEGACY_PREFIX) ? LEGACY_PREFIX : null;
        return prefix != null && file.substring(prefix.length()).matches("[a-f0-9]{64}\\.dexs");
    }

    private static void requireDigest(String digest) {
        if (digest == null || !digest.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Invalid artifact digest");
    }
}
