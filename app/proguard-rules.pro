# Copyright 2026-2027 XiaoTong6666
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     https://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#
# SPDX-License-Identifier: Apache-2.0

# Vector reads this name from META-INF/xposed/java_init.list.
-keep,allowoptimization class io.github.xiaotong6666.meowscope.module.MeowScopeModule {
    public <init>();
}
-dontwarn io.github.libxposed.annotation.**

# Separately compiled scripts link against script-api.jar and kotlin-stdlib.jar.
-keep class io.github.xiaotong6666.meowscope.scriptapi.** { *; }
-keep class !kotlin.reflect.jvm.**,!kotlin.reflect.full.**,kotlin.** { *; }

# The native library exports name-based JNI symbols.
-keepclasseswithmembernames,includedescriptorclasses class io.github.xiaotong6666.meowscope.nativebridge.LspNativeHost {
    native <methods>;
}

# Android app_process resolves these entry points outside the app's call graph.
-keepclasseswithmembers,allowoptimization class io.github.xiaotong6666.meowscope.** {
    public static void main(java.lang.String[]);
}

# Both compilers read package-relative resources. ECJ binds messages by field name.
-keepnames class io.github.xiaotong6666.meowscope.bundle.BuildMessages
-keepnames class org.eclipse.jdt.internal.compiler.parser.**
-keep class org.eclipse.jdt.internal.compiler.util.Messages { public static java.lang.String *; }
# ECJ's batch logger enumerates IProblem.getFields() and reads each ID with Field.get(null).
-keep interface org.eclipse.jdt.core.compiler.IProblem { public static int *; }

# ScriptCompiler passes -proc:none. ECJ's desktop annotation processors are unused.
-dontwarn javax.annotation.processing.**
-dontwarn javax.lang.model.**
-dontwarn javax.tools.**

# The bundled D8 is already optimized. Reoptimizing it crashes AGP 9.5.3's R8.
-keep,allowshrinking class com.android.tools.r8.** { *; }
# D8 instantiates its threading providers by name, outside the service loader.
-keep class * implements com.android.tools.r8.threading.ThreadingModuleProvider {
    public <init>();
}

# Desktop diagnostics in D8 and Ktor, and the standalone R8 resource shrinker.
-dontwarn com.sun.management.HotSpotDiagnosticMXBean
-dontwarn java.lang.ProcessHandle
-dontwarn java.lang.ProcessHandle$Info
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean
-dontwarn javax.management.MBeanServer
-dontwarn javax.management.MBeanServerConnection
-dontwarn javax.xml.stream.**
