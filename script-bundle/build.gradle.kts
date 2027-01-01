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

// Compile the pinned upstream classes with two namespace/owner adaptations; no maintained source copies.
val adaptDexRunner = tasks.register<Sync>("adaptDexRunner") {
    from(rootProject.layout.projectDirectory.dir("third_party/dexrunner/app/src/main/java/com/thr0ttlin/dexrunner/bundle")) {
        include("BundleMeta.java", "BundleSigner.java")
        filter { line: String ->
            line.replace("package com.thr0ttlin.dexrunner.bundle;",
                "// Adapted from pinned DexRunner; see third_party/notices/dexrunner.\npackage io.github.xiaotong6666.meowscope.bundle;")
                .replace("BundleManager.MAX_DEX_ENTRY_BYTES", "DexsBundleReader.MAX_DEX_ENTRY_BYTES")
        }
    }
    into(layout.buildDirectory.dir("generated/sources/dexrunner"))
}
sourceSets.main { java.srcDir(adaptDexRunner) }
dependencies {
    implementation(libs.dexlib2)
    compileOnly(libs.json)
    testImplementation(libs.json)
    testImplementation(libs.junit)
}

tasks.test {
    dependsOn(rootProject.tasks.named("runtimeFixture"))
    systemProperty("runtime.fixture", rootProject.layout.buildDirectory.file("fixture-workspace/build/hello-runtime.dexs").get().asFile.absolutePath)
}
