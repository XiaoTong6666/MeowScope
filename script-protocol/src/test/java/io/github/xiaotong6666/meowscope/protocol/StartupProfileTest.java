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

import static org.junit.Assert.*;

import java.io.*;
import java.util.*;
import org.junit.Test;

public class StartupProfileTest {
    private StartupProfile profile(String id) {
        return new StartupProfile(
                "test.target",
                "test.target:remote",
                id,
                7,
                11,
                "a".repeat(64),
                123,
                StartupProfile.Stage.PACKAGE_READY,
                10);
    }

    @Test
    public void roundTripKeepsIdentityAndSelectorsImmutable() {
        var result = StartupProfile.decode(StartupProfile.encode(List.of(profile("s"))));
        var p = result.get(0);
        assertEquals(profile("s").key(), p.key());
        assertEquals(7, p.generation);
        assertEquals(11, p.revision);
        assertEquals(10, p.userId);
        assertEquals("artifact-" + "a".repeat(64) + ".dexs", p.file);
        assertTrue(p.matches("test.target", "test.target:remote"));
        assertFalse(p.matches("test.target", "test.target"));
        assertThrows(UnsupportedOperationException.class, result::clear);
    }

    @Test
    public void malformedCountsTruncationAndTrailingDataAreRejected() {
        String valid = StartupProfile.encode(List.of(profile("s")));
        byte[] data = Base64.getDecoder().decode(valid);
        assertThrows(
                IllegalArgumentException.class,
                () -> StartupProfile.decode(Base64.getEncoder().encodeToString(Arrays.copyOf(data, 12))));
        assertThrows(
                IllegalArgumentException.class,
                () -> StartupProfile.decode(Base64.getEncoder().encodeToString(Arrays.copyOf(data, data.length + 1))));
        data[7] = 33;
        assertThrows(
                IllegalArgumentException.class,
                () -> StartupProfile.decode(Base64.getEncoder().encodeToString(data)));
        assertThrows(IllegalArgumentException.class, () -> StartupProfile.decode("A".repeat(65537)));
        assertThrows(IllegalArgumentException.class, () -> StartupProfile.decode("!?"));
    }

    @Test
    public void duplicatesAndCapacityFailClosed() {
        assertThrows(IllegalArgumentException.class, () -> StartupProfile.encode(List.of(profile("s"), profile("s"))));
        List<StartupProfile> profiles = new ArrayList<>();
        for (int i = 0; i < 33; i++) profiles.add(profile("s" + i));
        assertThrows(IllegalArgumentException.class, () -> StartupProfile.encode(profiles));
    }

    private String originalSnapshot() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(1);
        out.writeInt(1);
        out.writeUTF("test.target");
        out.writeUTF("test.target:remote");
        out.writeUTF("user-script");
        out.writeLong(7);
        out.writeLong(11);
        out.writeUTF("a".repeat(64));
        out.writeInt(123);
        out.writeUTF("PACKAGE_READY");
        out.writeInt(10);
        out.flush();
        return Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    @Test
    public void originalSnapshotKeepsItsExistingRemoteFileWhenReencoded() throws Exception {
        StartupProfile original = StartupProfile.decode(originalSnapshot()).get(0);
        assertEquals(ArtifactFile.legacyName(original.sha256), original.file);
        StartupProfile restored =
                StartupProfile.decode(StartupProfile.encode(List.of(original))).get(0);
        assertEquals(original.file, restored.file);
        assertEquals(original.key(), restored.key());
        assertEquals(original.revision, restored.revision);
        assertEquals(original.generation, restored.generation);
    }

    @Test
    public void currentFormatPreservesBothOldAndNewNamesWithoutChangingContentIdentity() throws Exception {
        StartupProfile original = StartupProfile.decode(originalSnapshot()).get(0);
        StartupProfile updated = original.withArtifactFile(ArtifactFile.name(original.sha256));
        StartupProfile restored =
                StartupProfile.decode(StartupProfile.encode(List.of(updated))).get(0);
        assertEquals(updated.file, restored.file);
        assertEquals(original.artifactIdentity(), restored.artifactIdentity());
        assertNotEquals(original.file, restored.file);
    }

    @Test
    public void artifactNamesRemainBoundToDigestAndCannotEscapeRemoteStorage() {
        String digest = "a".repeat(64);
        assertTrue(ArtifactFile.isUpload(ArtifactFile.name(digest)));
        assertTrue(ArtifactFile.isUpload(ArtifactFile.legacyName(digest)));
        assertTrue(ArtifactFile.matches(ArtifactFile.legacyName(digest), digest));
        assertFalse(ArtifactFile.matches(ArtifactFile.name(digest), "b".repeat(64)));
        assertFalse(ArtifactFile.isUpload("../" + ArtifactFile.name(digest)));
        assertFalse(ArtifactFile.isUpload(ArtifactFile.name(digest) + "/other"));
        assertThrows(IllegalArgumentException.class, () -> profile("s").withArtifactFile("../other.dexs"));
        assertThrows(
                IllegalArgumentException.class, () -> profile("s").withArtifactFile(ArtifactFile.name("b".repeat(64))));
    }
}
