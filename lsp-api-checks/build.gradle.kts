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

// Build-only verification. No production module depends on these example classes or tests.
plugins {
    `java-library`
    // The root/AGP classpath already supplies the Kotlin plugin implementation.
    id("org.jetbrains.kotlin.jvm")
}

java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }
kotlin { jvmToolchain(17) }

val exampleSources = rootProject.layout.projectDirectory.dir("third_party/lsp-example/app/src/main/java")
sourceSets.main {
    java.srcDir(exampleSources)
    java.include("io/github/libxposed/example/ModuleMain.java")
}
kotlin.sourceSets.main {
    kotlin.srcDir(exampleSources)
    kotlin.include("io/github/libxposed/example/ModuleMainKt.kt")
}
sourceSets.test {
    java.srcDir(rootProject.layout.projectDirectory.dir("third_party/lsp-lint/lint/src/test/java"))
}

val sdk = providers.environmentVariable("ANDROID_HOME").orElse("/opt/android-sdk")
dependencies {
    compileOnly(project(":lsp-api"))
    compileOnly(files(sdk.map { "$it/platforms/android-35/android.jar" }))
    compileOnly(libs.androidx.annotation)
    compileOnly(libs.libxposed.annotation)
    testImplementation(libs.libxposed.lint)
    testImplementation(libs.lint.api)
    testImplementation(libs.lint.tests)
    testImplementation(libs.junit)
}

tasks.test {
    environment("ANDROID_HOME", sdk.get())
    maxHeapSize = "2g"
}
