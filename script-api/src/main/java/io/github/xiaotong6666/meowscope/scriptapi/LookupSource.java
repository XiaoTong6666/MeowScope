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

package io.github.xiaotong6666.meowscope.scriptapi;

import java.util.Objects;

/** Diagnostic source snapshot. File metadata is not an authenticity guarantee. */
public final class LookupSource {
    private final String engine, version, location;
    private final long size, modified;

    public LookupSource(String engine, String version, String location, long size, long modified) {
        this.engine = Objects.requireNonNull(engine);
        this.version = Objects.requireNonNull(version);
        this.location = Objects.requireNonNull(location);
        this.size = size;
        this.modified = modified;
    }

    public String engine() {
        return engine;
    }

    public String version() {
        return version;
    }

    public String location() {
        return location;
    }

    public long size() {
        return size;
    }

    public long modified() {
        return modified;
    }
}
