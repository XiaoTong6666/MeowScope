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
