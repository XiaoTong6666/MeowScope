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
