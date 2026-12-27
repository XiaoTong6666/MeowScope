# Official LSP API verification sources

- `third_party/lsp-example` pins libxposed/example at `b94ee7e5f53d7039d38446b61605d6fa2a393c8f`.
- `third_party/lsp-lint` pins libxposed/lint at `f02cf910d465a754fc2d941e09d50b16b4247ad8`.
- Both projects use Apache-2.0; their original license files remain in the submodules. The example license is also preserved as [LICENSE](LICENSE) for the adapted fixture.

The build-only `lsp-api-checks` adapter compiles the unmodified Java `ModuleMain` and Kotlin `ModuleMainKt` against meowscope's pinned official SDK and Android classpath. It also runs the unmodified upstream lint test sources against the released `io.github.libxposed:lint:1.0.0` package, using Android lint 32.5.3 to match the app's AGP version rather than the upstream standalone catalog's 32.2.0. The app consumes that same rule package via `lintChecks`; neither the lint engine nor the example module is a production runtime dependency.

`samples/lsp-native/src/java/payload/JavaApiChecks.java` adapts the example's Hook chains, receiver/argument changes, repeated `proceed`, constructor exception, ORIGIN/partial/FULL Invoker, special invocation, preferences and remote-file patterns into assertions. Unlike the demonstration's placeholder `Example` class and mismatched sample arguments, it uses the project's `LspApiProbe` with valid signatures and receivers. It adds handle replacement, class initialization, deoptimization, file-content oracles and a before-Application marker. It uses `context.lsp()` to call the real framework and removes every temporary hook. It does not install the example module or synthesize framework lifecycle callbacks.

Native v2 verification continues to use the project's existing C++ fixture, because the official example repository has no native implementation. The broader compile-only fixture and public-interface method-reference coverage check are project-owned. Upstream worktrees and the user's original clones are not modified.
