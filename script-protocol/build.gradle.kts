plugins { alias(libs.plugins.android.library) }
android {
    namespace = "io.github.xiaotong6666.meowscope.protocol"
    compileSdk = 37
    defaultConfig { minSdk = 27 }
    buildFeatures { aidl = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies { testImplementation(libs.junit) }
