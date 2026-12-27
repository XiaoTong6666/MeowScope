# Optional LSP framework patches

The framework submodule is pinned at `7afa2b83a37c53403fb06b95045e5875344dd52c`; its LSPlant dependency is `2d22a122fbd061b57501c678908d57f2616b5e0d`, and Dobby is `05a09ac6807a6bb1726350e40ea4b127c1c79809`. Upstream names and licenses remain intact.

| Patch | Purpose |
| --- | --- |
| `lsp-native-jni-backup.patch` | Use ART's generic JNI trampoline for native method backups under existing GC/suspension guards |
| `lsp-native-extensions.patch` | Negotiate optional native capabilities and authenticated isolated-child process transport |
| `lsp-dobby-patch-failure.patch` | Preserve actual code-write failure results and retain backups that may already be executable |

```sh
git submodule update --init --recursive
python3 scripts/apply-lsp-extensions.py
./gradlew -p third_party/lsp-runtime :zygisk:zipRelease --max-workers=2
```

The application script validates exact revisions, recognizes already-applied patches and refuses conflicting worktree changes. It does not reset repositories. Framework builds use the SDK, NDK and CMake versions declared by upstream.

Standard native v2 modules continue to receive the framework's original Hook/Unhook functions. Optional capabilities are negotiated separately; absence of a capability must not be treated as successful support. Native method observation requires the JNI backup capability. Isolated-child transport additionally requires verified process ownership, module scope and package opt-in; it does not inject the App Zygote parent.

MeowScope uses the installed framework's public API for normal deployment. Early native loading uses startup profiles and target process restart. These patches are only for the optional JNI observation and isolated-process capabilities, and for framework code-write failure handling.

`./gradlew lspPatchFailureHostTest` runs host fault-injection checks for the code-write failure contract. Device compatibility remains dependent on the framework, Android version and ABI.
