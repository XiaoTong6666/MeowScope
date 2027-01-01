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

import java.util.*;

public final class ObservationPage {
    public final List<ObservationEvent> events;
    public final long oldest, latest, dropped, errors;
    public final boolean gap;

    public ObservationPage(
            List<ObservationEvent> events, long oldest, long latest, long dropped, long errors, boolean gap) {
        this.events = Collections.unmodifiableList(new ArrayList<>(events));
        this.oldest = oldest;
        this.latest = latest;
        this.dropped = dropped;
        this.errors = errors;
        this.gap = gap;
    }
}
