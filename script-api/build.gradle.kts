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

dependencies { compileOnlyApi(project(":lsp-api")) }
// Only compiler inputs contain the public LSP class files. APK runtime still gets them from LSP.
val lspCompilerSdk = configurations.create("lspCompilerSdk")
dependencies { add(lspCompilerSdk.name, project(":lsp-api")) }
tasks.register<Jar>("compilerJar") {
    dependsOn(tasks.named("classes"), ":lsp-api:jar")
    archiveClassifier.set("compiler")
    from(sourceSets.main.get().output)
    from(provider { lspCompilerSdk.files.map { zipTree(it) } })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}
