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

public final class LookupException extends Exception {
    public enum Code {
        NOT_FOUND,
        AMBIGUOUS,
        UNSUPPORTED_TARGET,
        SESSION_STOPPED,
        NATIVE_LOAD_FAILED,
        SOURCE_UNAVAILABLE,
        SOURCE_CHANGED,
        RESULT_LIMIT,
        QUERY_FAILED,
        RESOLUTION_FAILED
    }

    private final Code code;

    public LookupException(Code code, String message) {
        super(message);
        this.code = java.util.Objects.requireNonNull(code);
    }

    public LookupException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = java.util.Objects.requireNonNull(code);
    }

    public Code code() {
        return code;
    }
}
