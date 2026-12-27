plugins { alias(libs.plugins.android.application) }
android {
    namespace = "io.github.xiaotong6666.meowscope.secondary"
    compileSdk = 37
    ndkVersion = "29.0.14206865"
    defaultConfig {
        applicationId = "io.github.xiaotong6666.meowscope.secondary"
        minSdk = 27
        targetSdk = 36
        versionCode = 1
        versionName = "0.0.1-test"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        externalNativeBuild { cmake { cppFlags += "-std=c++17" } }
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

val nativeAnnotationStubs = tasks.register<JavaCompile>("nativeAnnotationStubs") {
    source(fileTree("src/compileOnly/java") { include("**/*.java") })
    classpath = files()
    destinationDirectory.set(layout.buildDirectory.dir("native-annotation-stubs"))
    options.release.set(17)
}
dependencies { compileOnly(files(nativeAnnotationStubs.flatMap { it.destinationDirectory })) }
