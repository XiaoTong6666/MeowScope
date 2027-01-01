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

// Consume the exact framework-vendored service SDK, without copying or modifying it.
plugins { alias(libs.plugins.android.library) }
android {
    namespace = "io.github.libxposed.service"
    compileSdk = 37
    defaultConfig { minSdk = 27 }
    buildFeatures { aidl = true }
    val lsp = providers.gradleProperty("lspServiceDir").orElse(rootProject.layout.projectDirectory.dir("third_party/lsp-service").asFile.absolutePath)
    sourceSets.getByName("main") {
        java.directories.add("${lsp.get()}/service/src/main/java")
        aidl.directories.add("${lsp.get()}/interface/src/main/aidl")
        manifest.srcFile("${lsp.get()}/service/src/main/AndroidManifest.xml")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    compileOnly(libs.androidx.annotation)
    compileOnly(libs.libxposed.annotation)
}
