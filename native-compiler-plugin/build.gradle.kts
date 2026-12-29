plugins { alias(libs.plugins.android.application) }

// AGP enables Kotlin by default; this resource-only package has no runtime code.
configurations.matching { it.name.endsWith("RuntimeClasspath") || it.name.endsWith("CompileClasspath") }
    .configureEach { exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib") }

abstract class PrepareCompiler : Exec() {
    @get:OutputDirectory abstract val nativeLibraries: DirectoryProperty
    @get:OutputDirectory abstract val compilerAssets: DirectoryProperty
}

val architectures = mapOf("arm64" to "arm64-v8a", "arm32" to "armeabi-v7a", "x64" to "x86_64", "x86" to "x86")
val sdk = providers.environmentVariable("ANDROID_HOME").orElse("/opt/android-sdk")
val preparations = architectures.mapValues { (flavor, abi) ->
    tasks.register<PrepareCompiler>("prepare${flavor.replaceFirstChar { it.uppercaseChar() }}Compiler") {
        inputs.file(rootProject.file("scripts/build-native-compiler.py"))
        inputs.dir(rootProject.file("scripts/native-compiler"))
        inputs.dir(rootProject.file("third_party/notices/native-compiler"))
        inputs.file(rootProject.file("script-compiler/src/main/cpp/compiler_process.c"))
        inputs.file(rootProject.file("script-native/src/main/cpp/lsp_native_api.h"))
        inputs.file(sdk.map { "$it/ndk/29.0.14206865/source.properties" })
        nativeLibraries.set(rootProject.layout.buildDirectory.dir("native-compiler/$abi/jniLibs"))
        compilerAssets.set(rootProject.layout.buildDirectory.dir("native-compiler/$abi/assets"))
        outputs.file(rootProject.layout.buildDirectory.file("native-compiler/$abi/distribution.json"))
        commandLine("python3", rootProject.file("scripts/build-native-compiler.py"), rootDir, sdk.get(), abi)
    }
}

android {
    namespace = "io.github.xiaotong6666.meowscope.compilerplugin"
    compileSdk = 37
    defaultConfig {
        applicationId = "io.github.xiaotong6666.meowscope.compiler"
        minSdk = 29
        targetSdk = 36
        versionCode = rootProject.extra["gitCommitCount"] as Int
        versionName = "1.${versionCode}"
    }
    flavorDimensions += "abi"
    productFlavors {
        architectures.forEach { (flavor, abi) ->
            create(flavor) {
                dimension = "abi"
                ndk { abiFilters += abi }
                manifestPlaceholders["compilerAbi"] = abi
            }
        }
    }
    signingConfigs.getByName("debug") {
        providers.environmentVariable("MEOWSCOPE_SIGNING_STORE").orNull?.let {
            storeFile = file(it)
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes.getByName("release") {
        signingConfig = signingConfigs.getByName("debug")
        // Drop generated R classes; the installed plugin supplies only resources and executables.
        isMinifyEnabled = true
    }
    packaging { jniLibs {
        useLegacyPackaging = true
        keepDebugSymbols += "**/*.so"
    } }
}

androidComponents.onVariants { variant ->
    val flavor = variant.productFlavors.single().second
    val prepare = preparations.getValue(flavor)
    variant.sources.jniLibs?.addGeneratedSourceDirectory(prepare, PrepareCompiler::nativeLibraries)
    variant.sources.assets?.addGeneratedSourceDirectory(prepare, PrepareCompiler::compilerAssets)
}
