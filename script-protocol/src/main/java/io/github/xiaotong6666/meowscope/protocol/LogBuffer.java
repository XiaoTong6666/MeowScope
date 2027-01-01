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

import java.util.*;

/** Sequence cursor remains meaningful when old lines are evicted. */
public final class LogBuffer {
    public static final class Line {
        public final long sequence;
        public final String text;

        Line(long sequence, String text) {
            this.sequence = sequence;
            this.text = text;
        }
    }

    private final int capacity;
    private final ArrayDeque<Line> lines = new ArrayDeque<>();
    private long sequence;

    public LogBuffer(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException();
        this.capacity = capacity;
    }

    public synchronized void add(String text) {
        String value = String.valueOf(text);
        if (lines.size() == capacity) lines.removeFirst();
        lines.addLast(new Line(++sequence, value.substring(0, Math.min(4096, value.length()))));
    }

    public synchronized List<Line> after(long cursor, int limit) {
        if (cursor < 0 || limit < 1 || limit > 32) throw new IllegalArgumentException("Invalid log cursor/limit");
        List<Line> result = new ArrayList<>();
        for (Line line : lines)
            if (line.sequence > cursor) {
                result.add(line);
                if (result.size() == limit) break;
            }
        return Collections.unmodifiableList(result);
    }

    public synchronized long oldest() {
        return lines.isEmpty() ? sequence + 1 : lines.getFirst().sequence;
    }

    public synchronized long latest() {
        return sequence;
    }
}
