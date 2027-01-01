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

package io.github.xiaotong6666.meowscope.ui;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.SystemClock;
import androidx.annotation.StringRes;
import io.github.xiaotong6666.meowscope.R;
import io.github.xiaotong6666.meowscope.control.ControlActivity;
import io.github.xiaotong6666.meowscope.editor.ScriptEditorActivity;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

/** Navigate the same Miuix destinations and selectors used by a person. */
public final class UiNavigation {
    private final Instrumentation instrumentation;

    public UiNavigation(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
    }

    public <T> T main(Callable<T> operation) throws Exception {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            try {
                result.set(operation.call());
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        if (failure.get() != null) throw new AssertionError(failure.get());
        return result.get();
    }

    public void settle() {
        instrumentation.waitForIdleSync();
        SystemClock.sleep(120);
        instrumentation.waitForIdleSync();
    }

    public boolean has(Activity activity, String label) throws Exception {
        return main(() -> ComposeUi.nodes(activity).stream()
                .anyMatch(node -> node.getClickable()
                        && (node.getLabels().contains(label)
                                || node.getDescriptions().contains(label))));
    }

    public void tap(Activity activity, String label) throws Exception {
        long until = SystemClock.elapsedRealtime() + 6000;
        while (!has(activity, label) && SystemClock.elapsedRealtime() < until) settle();
        main(() -> {
            var node = ComposeUi.button(activity, label);
            if (!node.isEnabled() || !node.performClick())
                throw new AssertionError("Disabled or unhandled UI action " + label);
            return null;
        });
        settle();
    }

    public void awaitTag(Activity activity, String tag) throws Exception {
        long until = SystemClock.elapsedRealtime() + 6000;
        while (main(() -> ComposeUi.tag(activity, tag) == null) && SystemClock.elapsedRealtime() < until) settle();
        if (main(() -> ComposeUi.tag(activity, tag) == null)) throw new AssertionError("Missing tag " + tag);
    }

    public void tag(Activity activity, String tag) throws Exception {
        awaitTag(activity, tag);
        main(() -> {
            var node = ComposeUi.tag(activity, tag);
            if (node == null || !node.performClick()) throw new AssertionError("Missing or disabled tag " + tag);
            return null;
        });
        settle();
    }

    public void openEditor(Activity activity) throws Exception {
        if (main(() -> ComposeUi.editor(activity) != null)) return;
        tag(activity, "source");
        long until = SystemClock.elapsedRealtime() + 6000;
        while (main(() -> ComposeUi.editor(activity) == null)) {
            if (SystemClock.elapsedRealtime() >= until) throw new AssertionError("Sora editor did not open");
            settle();
        }
    }

    public void select(Activity activity, String tag, String label) throws Exception {
        tag(activity, tag);
        tap(activity, label);
    }

    public void section(Activity activity, String section) throws Exception {
        if (main(() -> ComposeUi.tag(activity, "section-" + section) == null))
            tap(activity, activity.getString(R.string.back));
        tag(activity, "section-" + section);
    }

    public static String prefix(Context context, @StringRes int id) {
        String format = context.getString(id);
        return format.substring(0, format.indexOf('%'));
    }

    private static boolean matches(Activity activity, String label, @StringRes int... ids) {
        for (int id : ids) if (label.equals(activity.getString(id))) return true;
        return false;
    }

    public void prepare(Activity activity, String label) throws Exception {
        settle();
        if (has(activity, label)) return;
        if (activity instanceof ControlActivity) {
            String section;
            if (matches(
                    activity,
                    label,
                    R.string.request_scope,
                    R.string.remove_scope,
                    R.string.enable_isolated,
                    R.string.disable_isolated)) section = "Scope";
            else if (matches(
                    activity,
                    label,
                    R.string.deploy_selected,
                    R.string.deploy_example,
                    R.string.choose_bundle,
                    R.string.cancel_import)) section = "Deployment";
            else if (matches(activity, label, R.string.check_startup, R.string.disable_startup)) section = "Startup";
            else if (matches(
                    activity,
                    label,
                    R.string.root_trace,
                    R.string.native_capabilities,
                    R.string.open_logs,
                    R.string.open_timeline)) section = "Inspection";
            else if (matches(activity, label, R.string.reload_all, R.string.check_reload)) section = "Reload";
            else section = "Session";
            section(activity, section);
        } else if (activity instanceof ScriptEditorActivity) {
            if (label.equals(activity.getString(R.string.add_library))
                    || label.startsWith(prefix(activity, R.string.remove_library))
                    || label.startsWith(prefix(activity, R.string.copy_loader))) {
                tap(activity, activity.getString(R.string.attachments));
            } else {
                tap(activity, activity.getString(R.string.back));
            }
        }
    }
}
