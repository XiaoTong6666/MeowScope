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

package io.github.xiaotong6666.meowscope.compiler;

import java.util.Arrays;
import java.util.List;
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments;
import org.jetbrains.kotlin.cli.common.arguments.ParseCommandLineArgumentsKt;
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity;
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSourceLocation;
import org.jetbrains.kotlin.cli.common.messages.MessageCollector;
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler;
import org.jetbrains.kotlin.config.Services;

/** Loaded with the adapted compiler; only platform types cross its class loader boundary. */
public final class KotlinCompilerBridge {
    public static String compile(String[] arguments, List<String[]> diagnostics) {
        K2JVMCompiler compiler = new K2JVMCompiler();
        compiler.setReadingSettingsFromEnvironmentAllowed(false);
        K2JVMCompilerArguments options = compiler.createArguments();
        ParseCommandLineArgumentsKt.parseCommandLineArguments(Arrays.asList(arguments), options, false);
        options.setReportPerf(false);
        options.setDetailedPerf(false);
        options.setProfilePhases(false);
        options.setDumpPerf(null);
        options.setProfileCompilerCommand(null);
        return compiler.exec(
                        new MessageCollector() {
                            private boolean errors;

                            @Override
                            public void clear() {
                                errors = false;
                                diagnostics.clear();
                            }

                            @Override
                            public boolean hasErrors() {
                                return errors;
                            }

                            @Override
                            public void report(
                                    CompilerMessageSeverity severity,
                                    String message,
                                    CompilerMessageSourceLocation location) {
                                errors |= severity.isError();
                                if (severity == CompilerMessageSeverity.LOGGING
                                        || severity == CompilerMessageSeverity.OUTPUT
                                        || diagnostics.size() >= 100) return;
                                diagnostics.add(new String[] {
                                    severity.isError() ? "ERROR" : severity.isWarning() ? "WARNING" : "INFO",
                                    location == null ? "" : location.getPath(),
                                    Integer.toString(location == null ? -1 : location.getLine()),
                                    Integer.toString(location == null ? -1 : location.getColumn()),
                                    message.substring(0, Math.min(message.length(), 4096))
                                });
                            }
                        },
                        Services.EMPTY,
                        options)
                .name();
    }

    private KotlinCompilerBridge() {}
}
