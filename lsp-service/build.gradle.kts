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
