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

plugins { alias(libs.plugins.android.library) }
android {
    namespace = "io.github.xiaotong6666.meowscope.lookup"
    compileSdk = 37
    defaultConfig {
        minSdk = 27
        buildConfigField("String", "DEXKIT_VERSION", "\"${libs.versions.dexkit.get()}\"")
        buildConfigField("String", "EZXHELPER_VERSION", "\"${libs.versions.ezxhelper.get()}\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    implementation(project(":script-runtime"))
    implementation(libs.dexkit)
    implementation(libs.ezxhelper.core)
    testImplementation(libs.junit)
}
