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
