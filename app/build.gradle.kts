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

import java.security.KeyStore
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}
android {
    namespace = "io.github.xiaotong6666.meowscope"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        minSdk = 27
        applicationId = "io.github.xiaotong6666.meowscope"
        targetSdk = 36
        versionCode = rootProject.extra["gitCommitCount"] as Int
        versionName = "1.${versionCode}"
        testInstrumentationRunner = "io.github.xiaotong6666.meowscope.control.ControlInstrumentation"
    }
    buildFeatures { buildConfig = true; aidl = true; compose = true }
    packaging { jniLibs { useLegacyPackaging = true } }
    signingConfigs.getByName("debug") {
        providers.environmentVariable("MEOWSCOPE_SIGNING_STORE").orNull?.let {
            storeFile = file(it)
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes.getByName("release") {
        signingConfig = signingConfigs.getByName("debug")
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}
dependencies {
    implementation("io.github.Rosemoe.sora-editor:editor:0.23.6")
    implementation(project(":script-runtime"))
    implementation(project(":script-native"))
    implementation(project(":lsp-service"))
    implementation(project(":script-protocol"))
    implementation(project(":script-lookup"))
    implementation(project(":script-bundle"))
    implementation(project(":script-compiler"))
    implementation(libs.kotlin.stdlib)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    implementation(libs.navigationevent.compose)
    implementation(libs.serialization.core)
    implementation(libs.miuix.ui)
    implementation(libs.miuix.glass)
    implementation(libs.miuix.blur)
    implementation(libs.miuix.nav)
    implementation(libs.miuix.preference)
    implementation(libs.miuix.symbols)
    implementation(libs.mcp.server)
    implementation(libs.ktor.server.cio)
    compileOnly(project(":lsp-api"))
    lintChecks(libs.libxposed.lint)
}

abstract class ControllerSignatureSource : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val signingStore: RegularFileProperty
    @get:Input abstract val signingAlias: Property<String>
    @get:Internal abstract val storePassword: Property<String>
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    @TaskAction fun generate() {
        val store = KeyStore.getInstance(signingStore.get().asFile, storePassword.get().toCharArray())
        val certificate = checkNotNull(store.getCertificate(signingAlias.get())) { "Missing controller signing certificate" }
        val signature = certificate.encoded.joinToString("") { "%02x".format(it.toInt() and 255) }
        val source = outputDirectory.file("io/github/xiaotong6666/meowscope/module/ControllerSignature.java").get().asFile
        source.parentFile.mkdirs()
        source.writeText("""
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

            package io.github.xiaotong6666.meowscope.module;

            final class ControllerSignature {
                static final String VALUE = "$signature";
                private ControllerSignature() {}
            }
        """.trimIndent() + "\n")
    }
}
androidComponents.onVariants { variant ->
    val name = variant.name.replaceFirstChar { it.uppercase() }
    val signing = android.signingConfigs.getByName("debug")
    val source = tasks.register<ControllerSignatureSource>("generate${name}ControllerSignature") {
        dependsOn("validateSigning$name")
        signingStore.set(signing.storeFile!!)
        signingAlias.set(signing.keyAlias!!)
        storePassword.set(signing.storePassword!!)
        outputDirectory.set(layout.buildDirectory.dir("generated/controllerSignature/${variant.name}"))
    }
    variant.sources.java?.addGeneratedSourceDirectory(source, ControllerSignatureSource::outputDirectory)
}

abstract class FixtureAssets : DefaultTask() {
    @get:InputFile abstract val bundle: RegularFileProperty
    @get:InputFile abstract val controlBundle: RegularFileProperty
    @get:InputFile abstract val lookupBundle: RegularFileProperty
    @get:InputFile abstract val lifecycleBundle: RegularFileProperty
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty
    @TaskAction fun copyBundle() {
        outputDirectory.get().asFile.deleteRecursively()
        val output = outputDirectory.file("hello-runtime.dexs").get().asFile
        output.parentFile.mkdirs()
        bundle.get().asFile.copyTo(output, overwrite = true)
        controlBundle.get().asFile.copyTo(outputDirectory.file("deployment-hook.dexs").get().asFile, overwrite = true)
        lookupBundle.get().asFile.copyTo(outputDirectory.file("method-lookup.dexs").get().asFile, overwrite = true)
        lifecycleBundle.get().asFile.copyTo(outputDirectory.file("hook-lifecycle.dexs").get().asFile, overwrite = true)
    }
}
val fixtureAssets = tasks.register<FixtureAssets>("fixtureAssets") {
    dependsOn(rootProject.tasks.named("runtimeFixture"), rootProject.tasks.named("hookLifecycleFixture"), rootProject.tasks.named("methodLookupFixture"), rootProject.tasks.named("deploymentFixture"))
    bundle.set(rootProject.layout.buildDirectory.file("fixture-workspace/build/hello-runtime.dexs"))
    lifecycleBundle.set(rootProject.layout.buildDirectory.file("hook-lifecycle-fixture-workspace/build/hook-lifecycle.dexs"))
    controlBundle.set(rootProject.layout.buildDirectory.file("deployment-fixture-workspace/build/deployment-hook.dexs"))
    lookupBundle.set(rootProject.layout.buildDirectory.file("method-lookup-fixture-workspace/build/method-lookup.dexs"))
    outputDirectory.set(layout.buildDirectory.dir("generated/runtimeAssets"))
}
androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(fixtureAssets, FixtureAssets::outputDirectory)
}

// Class files are compiler inputs in assets, never D8 program inputs for a user script.
abstract class CompilerAssets : DefaultTask() {
    @get:InputFile abstract val androidJar: RegularFileProperty
    @get:InputFile abstract val scriptApiJar: RegularFileProperty
    @get:InputFile abstract val lambdaJar: RegularFileProperty
    @get:InputDirectory abstract val kotlinDistribution: DirectoryProperty
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty
    @TaskAction fun copyLibraries() {
        val target = outputDirectory.dir("compiler").get().asFile
        target.mkdirs()
        kotlinDistribution.get().asFile.listFiles()!!.forEach { it.copyTo(target.resolve(it.name), overwrite = true) }
        androidJar.get().asFile.copyTo(target.resolve("android.jar"), overwrite = true)
        scriptApiJar.get().asFile.copyTo(target.resolve("script-api.jar"), overwrite = true)
        lambdaJar.get().asFile.copyTo(target.resolve("core-lambda-stubs.jar"), overwrite = true)
        for (name in listOf("android.jar", "script-api.jar", "core-lambda-stubs.jar")) {
            val digest = MessageDigest.getInstance("SHA-256")
            target.resolve(name).inputStream().use { input ->
                val buffer = ByteArray(8192)
                var count = input.read(buffer)
                while (count != -1) { digest.update(buffer, 0, count); count = input.read(buffer) }
            }
            target.resolve("$name.sha256").writeText(digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
        }
    }
}
val compilerAssets = tasks.register<CompilerAssets>("compilerAssets") {
    dependsOn(":script-api:compilerJar", rootProject.tasks.named("kotlinCompilerAssets"))
    val sdk = providers.environmentVariable("ANDROID_HOME").orElse("/opt/android-sdk")
    lambdaJar.set(layout.file(sdk.map { file("$it/build-tools/35.0.0/core-lambda-stubs.jar") }))
    androidJar.set(layout.file(sdk.map { file("$it/platforms/android-35/android.jar") }))
    scriptApiJar.set(project(":script-api").layout.buildDirectory.file("libs/script-api-compiler.jar"))
    kotlinDistribution.set(rootProject.layout.buildDirectory.dir("kotlin-compiler/assets/compiler"))
    outputDirectory.set(layout.buildDirectory.dir("generated/compilerAssets"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(compilerAssets, CompilerAssets::outputDirectory)
}


abstract class LspNativeFixtureAssets : DefaultTask() {
    @get:InputFile abstract val bundle: RegularFileProperty
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty
    @TaskAction fun copyBundle() {
        outputDirectory.get().asFile.deleteRecursively()
        val output = outputDirectory.file("lsp-native.dexs").get().asFile
        output.parentFile.mkdirs()
        bundle.get().asFile.copyTo(output, overwrite = true)
    }
}
val lspNativeFixtureAssets = tasks.register<LspNativeFixtureAssets>("lspNativeFixtureAssets") {
    dependsOn(rootProject.tasks.named("lspNativeFixture"))
    bundle.set(rootProject.layout.buildDirectory.file("lsp-native-fixture/lsp-native.dexs"))
    outputDirectory.set(layout.buildDirectory.dir("generated/lspNativeAssets"))
}
androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(lspNativeFixtureAssets, LspNativeFixtureAssets::outputDirectory)
}
