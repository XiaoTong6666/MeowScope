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

import android.content.Context;
import android.os.Bundle;
import io.github.xiaotong6666.meowscope.R;

public record TargetLogPage(long cursor, String lines, String status, boolean failed) {
    public static TargetLogPage read(Context context, String instance, long cursor) {
        Bundle query = new Bundle();
        query.putString("instance", instance);
        query.putLong("cursor", cursor);
        query.putInt("limit", 32);
        Bundle result;
        try {
            result = ControlState.get(context).route("logs", query);
        } catch (Exception failure) {
            result = new Bundle();
            result.putString("code", "ERROR");
            result.putString("message", failure.getMessage());
        }
        if (!"OK".equals(result.getString("code")))
            return new TargetLogPage(
                    cursor,
                    "",
                    context.getString(
                            R.string.logs_read_failed, result.getString("code"), result.getString("message", "")),
                    true);
        StringBuilder text = new StringBuilder();
        if (result.getBoolean("gap"))
            text.append(context.getString(R.string.logs_gap)).append('\n');
        var entries = result.<Bundle>getParcelableArrayList("lines");
        if (entries != null)
            for (Bundle line : entries) {
                cursor = line.getLong("sequence");
                text.append(cursor).append("  ").append(line.getString("text")).append('\n');
            }
        return new TargetLogPage(
                cursor,
                text.toString(),
                context.getString(R.string.logs_progress, cursor, result.getLong("oldest"), result.getLong("latest")),
                false);
    }

    public String append(Context context, String history) {
        String text = history + lines;
        return text.length() <= 48000
                ? text
                : context.getString(R.string.logs_limit) + "\n" + text.substring(text.length() - 48000);
    }
}
