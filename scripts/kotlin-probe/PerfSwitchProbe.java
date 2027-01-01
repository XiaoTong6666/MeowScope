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

package probe;

import java.util.Arrays;
import org.jetbrains.kotlin.cli.common.ExitCode;
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments;
import org.jetbrains.kotlin.cli.common.arguments.ParseCommandLineArgumentsKt;
import org.jetbrains.kotlin.cli.common.messages.MessageRenderer;
import org.jetbrains.kotlin.cli.common.messages.PrintingMessageCollector;
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler;
import org.jetbrains.kotlin.config.Services;

/** Prints the actual settings before compilation; neither patches the compiler nor supplies missing JDK classes. */
public final class PerfSwitchProbe {
    public static void main(String[] args) {
        String mode = args[0];
        String[] compilerArgs = Arrays.copyOfRange(args, 1, args.length);
        System.out.println("PROBE_MODE=" + mode);
        System.out.println("PROBE_VM=" + System.getProperty("java.vm.name"));
        System.out.println("KOTLIN_REPORT_PERF_PRESENT=" + (System.getenv("KOTLIN_REPORT_PERF") != null));
        try {
            K2JVMCompiler compiler = new K2JVMCompiler();
            compiler.setReadingSettingsFromEnvironmentAllowed(false);
            K2JVMCompilerArguments options = compiler.createArguments();
            ParseCommandLineArgumentsKt.parseCommandLineArguments(Arrays.asList(compilerArgs), options, false);
            if ("off".equals(mode)) {
                options.setReportPerf(false);
                options.setDetailedPerf(false);
                options.setProfilePhases(false);
                options.setDumpPerf(null);
                options.setProfileCompilerCommand(null);
            } else if ("on".equals(mode)) {
                options.setReportPerf(true);
                options.setDetailedPerf(true);
            } else if (!"default".equals(mode)) {
                throw new IllegalArgumentException("Unknown probe mode");
            }
            System.out.println("READ_SETTINGS_FROM_ENV=" + compiler.isReadingSettingsFromEnvironmentAllowed());
            System.out.println("REPORT_PERF=" + options.getReportPerf());
            System.out.println("DETAILED_PERF=" + options.getDetailedPerf());
            System.out.println("PROFILE_PHASES=" + options.getProfilePhases());
            System.out.println("DUMP_PERF=" + options.getDumpPerf());
            System.out.println("PROFILE_COMPILER_COMMAND=" + options.getProfileCompilerCommand());
            ExitCode result = compiler.exec(
                    new PrintingMessageCollector(System.out, MessageRenderer.PLAIN_FULL_PATHS, false),
                    Services.EMPTY, options);
            System.out.println("PROBE_EXIT=" + result);
            System.exit(result.getCode());
        } catch (Throwable failure) {
            System.out.println("PROBE_THROW=" + failure.getClass().getName());
            failure.printStackTrace(System.out);
            System.exit(3);
        }
    }
}
