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

// Compile the pinned public SDK as a compile-only JAR for Android and dynamic scripts.
plugins { `java-library` }
java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }
val lsp = providers.gradleProperty("lspApiDir").orElse(rootProject.layout.projectDirectory.dir("third_party/lsp-api").asFile.absolutePath)
sourceSets.main { java.srcDir(lsp.map { "$it/api/src/main/java" }) }
dependencies {
    compileOnly(files(providers.environmentVariable("ANDROID_HOME").orElse("/opt/android-sdk").map { "$it/platforms/android-35/android.jar" }))
    compileOnly(libs.androidx.annotation)
    compileOnly(libs.libxposed.annotation)
}
