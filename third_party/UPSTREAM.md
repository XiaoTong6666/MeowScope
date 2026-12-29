# Dependency provenance

| Submodule | Remote | Pinned commit | Integration |
| --- | --- | --- | --- |
| `third_party/lsp-api` | https://github.com/libxposed/api.git | 39cac0845771547c9c67a3e3ce255af110a54a0e | `lsp-api` compiles API102 as app compileOnly; no API classes packaged |
| `third_party/lsp-service` | https://github.com/libxposed/service.git | 3318940876192e29cf6ab07637e899e22a87ebf0 | `lsp-service` compiles service Java, AIDL and manifest; project-owned authentication adapter stays outside upstream |
| `third_party/dexlab` | https://github.com/thr0ttlin/dexlab_extension.git | 27067e47d71c967e2d12b2dde8a75a33bcb1c1da | Gradle fixtures call upstream buildProject/packDexsBundle through the headless adapter |
| `third_party/dexrunner` | https://github.com/thr0ttlin/DexRunner.git | 67f056f57ef123d4bdc44c0246798476f8f9b0c1 | `script-bundle:adaptDexRunner` generates BundleMeta/BundleSigner sources under build/; only package and size-constant owner change |
| `third_party/lsp-runtime` | https://github.com/JingMatrix/Vector.git | 7afa2b83a37c53403fb06b95045e5875344dd52c | Optional JNI frame, process capability and code-write failure patches are recorded under `patches/` |
| `third_party/lsp-example` | https://github.com/libxposed/example.git | b94ee7e5f53d7039d38446b61605d6fa2a393c8f | Unmodified Java/Kotlin module examples compiled by the build-only `lsp-api-checks` adapter; runtime invocation patterns adapted into controlled fixtures |
| `third_party/lsp-lint` | https://github.com/libxposed/lint.git | f02cf910d465a754fc2d941e09d50b16b4247ad8 | Unmodified upstream rule tests run by `lsp-api-checks` against the published lint package |


Initialize source dependencies with `git submodule update --init --recursive`. Gitlinks pin their revisions. Project adapters live outside upstream worktrees; formatting excludes upstream sources. Normal builds do not build the full LSP framework, DexRunner application or DEXLab extension.

## Build adapters

- `lsp-api` provides compile-only official API classes. The compiler SDK JAR contains those class files for symbol resolution; the controller APK and script DEX obtain runtime types from the installed framework.
- `lsp-service` consumes official Java/AIDL sources. The project-owned authenticated provider checks framework delivery before delegating to the official helper.
- The DEXLab headless adapter invokes upstream bundle-building functions without starting VS Code or modifying its checkout. It requires Node 22.13 or newer.
- `script-bundle` generates `BundleMeta` and `BundleSigner` from DexRunner, changing their package and the size-limit owner. Original license and adaptation notices are in [notices/dexrunner](notices/dexrunner).
- `lsp-api-checks` compiles official examples and runs upstream lint tests. It is a build-only module; see [its source notice](notices/lsp-api-checks/README.md).

## Published packages

DexKit, EzXHelper core, dexlib2, ECJ, Kotlin and R8 use Maven packages pinned in [the version catalog](../gradle/libs.versions.toml). DexKit owns its packaged native library; EzXHelper is used for explicit-class reflection, not as a second Hook backend. dexlib2 adapts public API type references when a framework changes their runtime names.

The HTTP MCP endpoint uses `io.modelcontextprotocol:kotlin-sdk-server:0.17.0` and `io.ktor:ktor-server-cio:3.6.1` from Maven Central. Their source trees are not vendored or modified. See [MCP dependency notices](notices/mcp/README.md).

The Compose UI uses the [Miuix](https://github.com/compose-miuix-ui/miuix) Android artifacts pinned in the version catalog ([Apache 2.0](notices/miuix/miuix-LICENSE)). The adaptive layout and dialog focus handling adapt the Miuix skill examples ([MIT](notices/miuix/skill-LICENSE)).

ECJ and D8 compile scripts against Android SDK stubs and the project compiler SDK. Annotation processing is disabled. The controller-owned `javax.lang.model.SourceVersion` compatibility enum supports ECJ's version probe; it is not a full JSR-269 implementation.

The official Kotlin compiler is adapted from published binary/source archives by `scripts/build-kotlin-compiler.py`. Reviewable source patches live in `scripts/kotlin-compiler/`; the host-only atomic adapter and isolated bridge live in `script-compiler/`. The compiler is packaged as a resource and loaded only in the private `:compiler` process. Its internal dependencies are isolated from the controller and script runtime. User scripts share the module's published Kotlin stdlib. Preserve [the compiler's licenses, notices and dependency provenance](notices/kotlin-compiler/README.md).

On-device C/C++ compilation uses published Termux Android builds of Clang/LLVM/LLD 21.1.8. Exact binary packages and SHA-256 values are pinned in `scripts/native-compiler/packages.json`; `scripts/build-native-compiler.py` extracts them without running package installers, gives their runtime libraries private names and packages the executables into optional, ABI-specific `native-compiler-plugin` APKs. The main app does not contain Clang/LLVM binaries. NDK 29.0.14206865 supplies the API 29 sysroots, JNI/C/C++ headers, static C++ runtime and compiler builtins. These binaries and headers remain generated build assets. The compiler's transitive libraries, including libffi, belong to its subprocess runtime and are not a Hook backend. Preserve [the native compiler notices and provenance](notices/native-compiler/README.md).

## Native modules and framework patches

`script-native` is a small C++ host for the framework's real LSP native ABI. It has no libffi dependency or additional inline Hook engine. Third-party modules such as DartPlant are supplied as `.so` attachments and are not bundled as meowscope dependencies.

Optional framework changes are kept as [reviewable patches](patches/README.md). Applying them changes the initialized submodule worktree while its recorded commit remains pinned; the application does not silently apply them during a normal build. Standard native v2 loading does not require these optional extensions.
