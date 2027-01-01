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

plugins { `java-library` }
java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }
dependencies {
    implementation(libs.ecj)
    implementation(libs.r8)
    implementation(project(":script-bundle"))
    compileOnly(libs.json)
    testImplementation(libs.json)
    testImplementation(libs.junit)
    testImplementation(libs.dexlib2)
}

tasks.test {
    // Match ART/CLI assertion defaults for D8; project and JUnit assertions remain enabled.
    jvmArgs("-da:com.android.tools.r8...")
    dependsOn(":script-api:compilerJar", rootProject.tasks.named("kotlinCompilerAssets"))
    systemProperty("compiler.kotlinHome", rootProject.layout.buildDirectory.dir("kotlin-compiler").get().asFile.absolutePath)
    val sdk = providers.environmentVariable("ANDROID_HOME").orElse("/opt/android-sdk").get()
    val androidJar = file("$sdk/platforms/android-35/android.jar")
    val lambdaJar = file("$sdk/build-tools/35.0.0/core-lambda-stubs.jar")
    val apiJar = project(":script-api").layout.buildDirectory.file("libs/script-api-compiler.jar").get().asFile
    inputs.files(androidJar, lambdaJar, apiJar)
    systemProperty("compiler.lambdaJar", lambdaJar.absolutePath)
    systemProperty("compiler.androidJar", androidJar.absolutePath)
    systemProperty("compiler.apiJar", apiJar.absolutePath)
}
