plugins { `java-library` }
java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }
dependencies {
    implementation(libs.ecj)
    implementation(libs.r8)
    implementation(project(":script-bundle"))
    compileOnly(libs.json)
    testImplementation(libs.json)
    testImplementation(libs.junit)
    testImplementation(libs.dexlib2)
}

tasks.test {
    // Released R8 8.5.35 has an internal sub-timing assertion failure with -ea.
    // Match ART/CLI defaults for this dependency; project and JUnit assertions remain enabled.
    jvmArgs("-da:com.android.tools.r8...")
    dependsOn(":script-api:compilerJar")
    val sdk = providers.environmentVariable("ANDROID_HOME").orElse("/opt/android-sdk").get()
    val androidJar = file("$sdk/platforms/android-35/android.jar")
    val lambdaJar = file("$sdk/build-tools/35.0.0/core-lambda-stubs.jar")
    val apiJar = project(":script-api").layout.buildDirectory.file("libs/script-api-compiler.jar").get().asFile
    inputs.files(androidJar, lambdaJar, apiJar)
    systemProperty("compiler.lambdaJar", lambdaJar.absolutePath)
    systemProperty("compiler.androidJar", androidJar.absolutePath)
    systemProperty("compiler.apiJar", apiJar.absolutePath)
}
