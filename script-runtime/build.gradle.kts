plugins { alias(libs.plugins.android.library) }
android {
    namespace = "io.github.xiaotong6666.meowscope.runtime"
    compileSdk = 37
    defaultConfig {
        minSdk = 27
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    api(project(":script-api"))
    implementation(project(":script-bundle"))
}
dependencies {
    compileOnly(project(":lsp-api"))
    testImplementation(project(":lsp-api"))
    testImplementation(libs.junit)
}
