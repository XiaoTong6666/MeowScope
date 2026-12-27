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
