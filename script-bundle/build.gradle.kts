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
