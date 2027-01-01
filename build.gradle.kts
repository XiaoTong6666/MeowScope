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

plugins {
    idea
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.spotless)
}

val gitCommitCount = providers.exec {
    commandLine("git", "rev-list", "--count", "HEAD")
}.standardOutput.asText.map { it.trim().toInt() }.get()
extra["gitCommitCount"] = gitCommitCount

for (source in listOf("lsp-api/api/src/main/java", "lsp-service/service/src/main/java",
        "dexlab/src/extension.ts", "dexrunner/app/src/main/java",
        "lsp-example/app/src/main/java", "lsp-lint/lint/src/test/java")) {
    check(file("third_party/$source").exists()) {
        "Missing source dependency third_party/$source. Run: git submodule update --init --recursive"
    }
}

spotless {
    lineEndings = com.diffplug.spotless.LineEnding.UNIX

    java {
        target("**/src/*/java/**/*.java")
        targetExclude("**/build/**", "third_party/**")
        palantirJavaFormat()
        importOrder()
        removeUnusedImports()
        formatAnnotations()
    }

    kotlin {
        target("**/src/*/kotlin/**/*.kt", "**/src/*/java/**/*.kt")
        targetExclude("**/build/**", "third_party/**")
        ktlint().editorConfigOverride(
            mapOf(
                "ktlint_standard_max-line-length" to "disabled",
                "ktlint_function_naming_ignore_when_annotated_with" to "Composable"
            )
        )
    }
}

tasks.register("format") {
    dependsOn("spotlessApply")
    group = "formatting"
    description = "Formats Java and Kotlin sources"
}

tasks.register("lspApiCompatibilityCheck") {
    group = "verification"
    description = "Compiles the official Java/Kotlin examples, runs upstream lint tests and checks dynamic API compilation"
    dependsOn(":lsp-api-checks:check", ":script-compiler:test", ":app:lintDebug", "spotlessCheck")
}

val androidSdk = providers.environmentVariable("ANDROID_HOME").orElse("/opt/android-sdk")
val deviceSerial = providers.gradleProperty("deviceSerial").orElse("emulator-5554")
val nativeCompilerFlavor = providers.gradleProperty("nativeCompilerAbi").orElse(providers.exec {
    commandLine("${androidSdk.get()}/platform-tools/adb", "-s", deviceSerial.get(), "shell", "getprop", "ro.product.cpu.abi")
}.standardOutput.asText.map { it.trim() }).map { abi ->
    when (abi) {
        "arm64-v8a" -> "Arm64"
        "armeabi-v7a" -> "Arm32"
        "x86_64" -> "X64"
        "x86" -> "X86"
        else -> error("Unsupported compiler plugin ABI: $abi")
    }
}
val lspCli = providers.gradleProperty("lspCli").orElse("/data/adb/modules/zygisk_vector/cli")
val dexlabDirectory = providers.gradleProperty("dexlabDir")
    .orElse(layout.projectDirectory.dir("third_party/dexlab").asFile.absolutePath)
val scriptCompilerJar = project(":script-api").layout.buildDirectory.file("libs/script-api-compiler.jar")

fun registerDexFixture(name: String, sample: String, workspaceName: String, bundle: String) {
    val workspace = layout.buildDirectory.dir(workspaceName)
    val prepare = tasks.register<Sync>("prepare" + name.replaceFirstChar { it.uppercaseChar() }) {
        from("samples/$sample")
        into(workspace)
    }
    tasks.register<Exec>(name) {
        dependsOn(prepare, ":script-api:compilerJar")
        inputs.dir("samples/$sample")
        inputs.file("scripts/dexlab-fixture.cjs")
        inputs.file(dexlabDirectory.map { "$it/src/extension.ts" })
        inputs.file(scriptCompilerJar)
        outputs.file(workspace.map { it.file("build/$bundle") })
        commandLine("node", "scripts/dexlab-fixture.cjs", dexlabDirectory.get(), workspace.get().asFile,
            scriptCompilerJar.get().asFile, androidSdk.get())
    }
}

fun Exec.deviceCommand(script: String, vararg arguments: String) {
    commandLine("node", "scripts/$script", rootDir, androidSdk.get(), deviceSerial.get(), *arguments)
}

registerDexFixture("runtimeFixture", "hello-hook", "fixture-workspace", "hello-runtime.dexs")

for (mode in listOf("runtime", "lsp")) {
    tasks.register<Exec>(if (mode == "runtime") "runtimeDeviceTest" else "runtimeLspDeviceTest") {
        group = "verification"
        description = "Builds, installs and verifies RUNTIME $mode on the selected Android device"
        dependsOn(":test-target:assembleDebug", ":test-target:assembleDebugAndroidTest")
        if (mode == "lsp") dependsOn(":app:assembleDebug")
        // Always execute against live device state; these tasks have no cacheable outputs.
        deviceCommand("runtime-device.cjs", mode,
            lspCli.get())
    }
}

registerDexFixture("hookLifecycleFixture", "lifecycle-hook", "hook-lifecycle-fixture-workspace", "hook-lifecycle.dexs")
tasks.register<Exec>("hookLifecycleDeviceTest") {
    group = "verification"
    description = "Builds and runs the real LSP Hook lifecycle acceptance suite on AVD"
    dependsOn(":app:assembleDebug", ":test-target:assembleDebug", ":test-target:assembleDebugAndroidTest")
    deviceCommand("runtime-device.cjs", "hook-lifecycle",
        lspCli.get())
}

registerDexFixture("methodLookupFixture", "method-lookup", "method-lookup-fixture-workspace", "method-lookup.dexs")

tasks.register<Exec>("methodLookupDeviceTest") {
    group = "verification"
    description = "Builds and runs the real LSP DexKit/reflection lookup acceptance suite on AVD"
    dependsOn(":app:assembleDebug", ":test-target:assembleDebug", ":test-target:assembleDebugAndroidTest")
    deviceCommand("runtime-device.cjs", "lookup",
        lspCli.get())
}

registerDexFixture("deploymentFixture", "control-hook", "deployment-fixture-workspace", "deployment-hook.dexs")


tasks.register<Exec>("deploymentDeviceTest") {
    group = "verification"
    description = "Runs real cross-process controller deployment and reconnect tests on AVD"
    dependsOn(":app:assembleDebug", ":app:assembleDebugAndroidTest", ":test-target:assembleDebug", ":test-secondary:assembleDebug")
    deviceCommand("deployment-device.cjs",
        lspCli.get())
}

registerDexFixture("externalImportFixture", "external-hook", "external-import-fixture-workspace", "external-import.dexs")

tasks.register<Exec>("editorDeviceTest") {
    group = "verification"
    description = "Runs on-device Java editing, compilation, deployment, update, logs and stop on AVD"
    dependsOn(":app:assembleDebug", ":app:assembleDebugAndroidTest", ":test-secondary:assembleDebug", "adbTransportTest")
    deviceCommand("editor-device.cjs",
        lspCli.get())
}


tasks.register<Exec>("kotlinEditorDeviceTest") {
    group = "verification"
    description = "Verifies Kotlin editing/deployment and compiler process cancellation, death and recovery"
    dependsOn(":app:assembleDebug", ":app:assembleDebugAndroidTest", ":test-secondary:assembleDebug", "adbTransportTest")
    deviceCommand("editor-device.cjs", lspCli.get(), "kotlin")
}

tasks.register<Exec>("compilerDeviceTest") {
    group = "verification"
    description = "Verifies compiler isolation, cancellation and recovery without an LSP framework"
    dependsOn(":app:assembleDebug", ":app:assembleDebugAndroidTest", "adbTransportTest")
    deviceCommand("editor-device.cjs", lspCli.get(), "compiler")
}

tasks.register<Exec>("nativeEditorDeviceTest") {
    group = "verification"
    description = "Verifies native attachment editing, cancellation, packaging and live/startup deployment"
    dependsOn(":app:assembleDebug", ":app:assembleDebugAndroidTest", ":test-secondary:assembleDebug", "adbTransportTest")
    deviceCommand("editor-device.cjs", lspCli.get(), "native")
}

tasks.register<Exec>("nativeCompilerDeviceTest") {
    group = "verification"
    description = "Verifies on-device C/C++ compilation and child process cancellation, death and recovery"
    dependsOn(":app:assembleDebug", ":app:assembleDebugAndroidTest", "adbTransportTest")
    dependsOn(nativeCompilerFlavor.map { ":native-compiler-plugin:assemble${it}Debug" })
    deviceCommand("editor-device.cjs", lspCli.get(), "native-compiler")
}

tasks.register<Exec>("nativeSourceEditorDeviceTest") {
    group = "verification"
    description = "Verifies the C/C++ editor, compilation and native loading in the secondary fixture"
    dependsOn(":app:assembleDebug", ":app:assembleDebugAndroidTest", ":test-secondary:assembleDebug", "adbTransportTest")
    dependsOn(nativeCompilerFlavor.map { ":native-compiler-plugin:assemble${it}Debug" })
    deviceCommand("editor-device.cjs", lspCli.get(), "native-source")
}

tasks.register<Exec>("scriptLibraryDeviceTest") {
    group = "verification"
    description = "Verifies script deletion, confirmation, compilation cancellation and deployment guidance"
    dependsOn(":app:assembleDebug", ":app:assembleDebugAndroidTest", "adbTransportTest")
    dependsOn(nativeCompilerFlavor.map { ":native-compiler-plugin:assemble${it}Debug" })
    deviceCommand("editor-device.cjs", lspCli.get(), "library")
}


tasks.register<Exec>("stabilityDeviceTest") {
    group = "verification"
    description = "Verifies hot update, draining, failures and recovery through real LSP transport"
    dependsOn(":app:assembleDebug", ":app:assembleDebugAndroidTest", ":test-secondary:assembleDebug")
    deviceCommand("stability-device.cjs",
        lspCli.get())
}

tasks.register("nativeCompilerAssets") {
    group = "build"
    description = "Prepares the optional ARM64, ARM32, x86-64 and x86 native compiler plugins"
    dependsOn(":native-compiler-plugin:prepareArm64Compiler", ":native-compiler-plugin:prepareArm32Compiler",
        ":native-compiler-plugin:prepareX64Compiler", ":native-compiler-plugin:prepareX86Compiler")
}

val kotlinCompilerLibraries by configurations.creating
val kotlinCompilerSources by configurations.creating { isTransitive = false }
val kotlinCompilerTools by configurations.creating { isTransitive = false }
dependencies {
    kotlinCompilerLibraries("org.jetbrains.kotlin:kotlin-compiler-embeddable:${libs.versions.kotlin.get()}")
    kotlinCompilerSources("org.jetbrains.kotlin:kotlin-compiler-embeddable:${libs.versions.kotlin.get()}:sources@jar")
    kotlinCompilerTools("org.jetbrains.intellij.deps:trove4j:1.0.20200330")
    kotlinCompilerTools(libs.r8)
}
val prepareKotlinCompiler = tasks.register("prepareKotlinCompiler") {
    doLast {
        sync { from(kotlinCompilerLibraries); into(layout.buildDirectory.dir("kotlin-compiler/deps")) }
        sync { from(kotlinCompilerSources, kotlinCompilerTools); into(layout.buildDirectory.dir("kotlin-compiler/inputs")) }
    }
}
val kotlinCompilerAssets = tasks.register<Exec>("kotlinCompilerAssets") {
    dependsOn(prepareKotlinCompiler)
    inputs.files(kotlinCompilerLibraries, kotlinCompilerSources, kotlinCompilerTools)
    inputs.files("scripts/build-kotlin-compiler.py")
    inputs.dir("scripts/kotlin-compiler")
    inputs.dir("script-compiler/src/kotlin/java")
    inputs.dir("script-compiler/src/kotlinAdapter/java")
    inputs.dir("third_party/notices/kotlin-compiler")
    inputs.file(androidSdk.map { "$it/platforms/android-35/android.jar" })
    inputs.file(androidSdk.map { "$it/build-tools/35.0.0/core-lambda-stubs.jar" })
    outputs.dir(layout.buildDirectory.dir("kotlin-compiler/assets"))
    outputs.file(layout.buildDirectory.file("kotlin-compiler/distribution.json"))
    outputs.file(layout.buildDirectory.file("kotlin-compiler/kotlin-compiler-android.jar"))
    commandLine("python3", "scripts/build-kotlin-compiler.py", rootDir, androidSdk.get())
}
tasks.register<Exec>("kotlinAndroidProbe") {
    group = "verification"
    description = "Verifies the packaged Kotlin compiler on independent Android VMs"
    dependsOn(kotlinCompilerAssets, ":script-api:compilerJar")
    commandLine("python3", "scripts/kotlin-probe/android-probe.py", rootDir,
        androidSdk.get(), providers.gradleProperty("kotlinProbeSerials").orElse("emulator-5554").get())
}

val adbTransportTest = tasks.register<Exec>("adbTransportTest") {
    group = "verification"
    description = "Checks remote ADB exit status, truncated streams and literal shell argument handling"
    commandLine("node", "--test", "scripts/adb-test-transport.test.cjs")
}
tasks.named("stabilityDeviceTest") { dependsOn(adbTransportTest) }

fun registerIntegrationTest(name: String, description: String, phase: String? = null, target: String = "test-secondary") {
    tasks.register<Exec>(name) {
        group = "verification"
        this.description = description
        dependsOn(adbTransportTest, ":app:assembleDebug", ":app:assembleDebugAndroidTest", ":$target:assembleDebug")
        deviceCommand("integration-device.cjs", *if (phase == null) emptyArray() else arrayOf(phase))
    }
}

registerIntegrationTest("startupDeviceTest",
    "Verifies identical live/startup artifacts, lifecycle coverage and session adoption")
registerIntegrationTest("multiprocessDeviceTest",
    "Verifies independent ordinary-process sessions, updates and wildcard startup stop", "multiprocess")

mapOf(
    "moduleLifecycleDeviceTest" to "module-lifecycle",
    "flutterInteropDeviceTest" to "flutter",
    "syscallDeviceTest" to "syscall",
    "syscallRejectionDeviceTest" to "syscall-rejection",
    "isolatedProcessDeviceTest" to "isolated",
    "zygoteChildDeviceTest" to "zygote-child",
    "processExtensionRejectionDeviceTest" to "process-rejection"
).forEach { (name, phase) ->
    registerIntegrationTest(name, "Runs INTEGRATION device acceptance: $phase", phase)
}

registerIntegrationTest("observationDeviceTest",
    "Verifies Java/JNI observations, source identity, event transport and timeline on LSP", "observation")

for (phase in listOf("recovery", "recovery-death")) {
    registerIntegrationTest(if (phase == "recovery") "stopRecoveryDeviceTest" else "stopDeathRecoveryDeviceTest",
        "Verifies durable stop recovery across real controller process death on the AVD", phase)
}

tasks.register<Exec>("lspPatchFailureHostTest") {
    group = "verification"
    description = "Injects mprotect failures into the pinned LSP inline installer"
    commandLine("python3", "scripts/test-lsp-patch-failure-host.py")
}

tasks.register<Exec>("lspNativeFixture") {
    dependsOn(":script-api:compilerJar")
    inputs.dir("samples/lsp-native")
    inputs.files("scripts/build-lsp-native-fixture.py", "scripts/pack-native-bundle.py", "scripts/dexlab-fixture.cjs",
        "script-native/src/main/cpp/lsp_native_api.h")
    inputs.file(project(":script-api").layout.buildDirectory.file("libs/script-api-compiler.jar"))
    outputs.file(layout.buildDirectory.file("lsp-native-fixture/lsp-native.dexs"))
    commandLine("python3", "scripts/build-lsp-native-fixture.py", rootDir,
        androidSdk.get())
}


registerIntegrationTest("lspApiDeviceTest",
    "Verifies direct LSP Java API and standard native_init in live/startup payloads", "lsp-api", "test-target")
