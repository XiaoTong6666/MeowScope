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

plugins { alias(libs.plugins.android.application) }
android {
    namespace = "io.github.xiaotong6666.meowscope.testtarget"
    compileSdk = 37
    ndkVersion = "29.0.14206865"
    defaultConfig {
        minSdk = 27
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_static" } }
        applicationId = "io.github.xiaotong6666.meowscope.testtarget"
        targetSdk = 36
        versionCode = 1
        versionName = "0.0.1"
        testInstrumentationRunner = "io.github.xiaotong6666.meowscope.testtarget.RuntimeInstrumentation"
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    packaging { jniLibs { useLegacyPackaging = true } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

abstract class FixtureAssets : DefaultTask() {
    @get:InputFile abstract val bundle: RegularFileProperty
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty
    @TaskAction fun copyBundle() {
        val output = outputDirectory.file("hello-runtime.dexs").get().asFile
        output.parentFile.mkdirs()
        bundle.get().asFile.copyTo(output, overwrite = true)
    }
}
val fixtureAssets = tasks.register<FixtureAssets>("fixtureAssets") {
    dependsOn(rootProject.tasks.named("runtimeFixture"))
    bundle.set(rootProject.layout.buildDirectory.file("fixture-workspace/build/hello-runtime.dexs"))
    outputDirectory.set(layout.buildDirectory.dir("generated/runtimeAssets"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(fixtureAssets, FixtureAssets::outputDirectory)
}
dependencies {
    // The standalone RUNTIME harness owns the runtime; the target APK must not shadow the injected SDK.
    androidTestImplementation(project(":script-runtime"))
    androidTestImplementation(project(":script-bundle"))
}
