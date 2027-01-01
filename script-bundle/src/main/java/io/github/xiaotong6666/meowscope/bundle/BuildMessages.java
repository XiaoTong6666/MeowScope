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

package io.github.xiaotong6666.meowscope.bundle;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Shared diagnostics for the JVM compiler and bundle writer, including the Android compiler process. */
public final class BuildMessages {
    private static final ResourceBundle ENGLISH = load("strings.properties");
    private static final ResourceBundle CHINESE = load("strings_zh.properties");

    private BuildMessages() {}

    // Android's InputStream constructor reads ISO-8859-1. Use the same UTF-8 sources on both runtimes.
    private static ResourceBundle load(String file) {
        try (var input = BuildMessages.class.getResourceAsStream(file);
                var reader = new InputStreamReader(Objects.requireNonNull(input, file), StandardCharsets.UTF_8)) {
            return new PropertyResourceBundle(reader);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    public static String message(String key, Object... args) {
        Locale locale = Locale.getDefault();
        ResourceBundle strings = locale.getLanguage().equals("zh") ? CHINESE : ENGLISH;
        String pattern = strings.getString(key);
        return args.length == 0 ? pattern : String.format(locale, pattern, args);
    }
}
