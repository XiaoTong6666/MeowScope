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

/** Immutable bounded summary. No target object, Class, Throwable or borrowed native pointer is retained. */
public final class ObservationValue {
    public final String type, text;
    public final long objectId;
    public final int length;
    public final boolean truncated;

    public ObservationValue(String type, String text, long objectId, int length, boolean truncated) {
        this.type = type;
        this.text = text;
        this.objectId = objectId;
        this.length = length;
        this.truncated = truncated;
    }
}
