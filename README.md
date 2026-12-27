# MeowScope

An Android controller and LSP module for editing, compiling and running dynamic DEX scripts in authorized application processes.

## Features

- A private script library, Java editor and on-device ECJ → D8 compiler.
- Import and deploy precompiled `.dexs` bundles, replace script generations and stop managed sessions.
- Access the original libxposed Java API through `context.lsp()`.
- Load standard LSP C/C++ modules from verified native attachments through `System.loadLibrary`, `JNI_OnLoad` and `native_init`.
- Optional method lookup with DexKit and EzXHelper, bounded logs and method observations.
- Run the same script immediately or from a startup profile before Application creation.

The target must already be injected by a compatible LSP framework. The controller uses the standard service SDK for scope, process inventory, remote preferences and files. Commands and replies use an authenticated one-way Binder channel.

Managed hooks belong to a script session. Direct LSP handles and native resources remain the responsibility of the script or library. Native callbacks remain resident until process exit: update the startup profile, end the selected injected process and reopen the target to load a replacement. Process self-exit affects one process and does not put the package into Android's force-stopped state. Java framework reload is available for eligible sessions.

Scripts execute with the target process's privileges; they are not sandboxed. Optional observation and process extensions depend on the running framework. Kotlin compilation is currently an isolated experiment, not part of the editor workflow.

## Repository layout

| Directory | Responsibility |
| --- | --- |
| `app/` | Controller UI, script storage, injected module and process transport |
| `script-api/` | Script entry points and public contracts |
| `script-runtime/` | Sessions, managed hooks, resource ownership and lifecycle |
| `script-bundle/` | Bundle verification, metadata and DEX compatibility |
| `script-compiler/` | Java compilation, D8 conversion and diagnostics |
| `script-protocol/` | Binder messages, startup profiles and bounded reply tracking |
| `script-lookup/` | Reflection and DexKit adapters |
| `script-native/` | Standard LSP native module host |
| `lsp-api/`, `lsp-service/` | Build adapters for the pinned official SDK sources |
| `lsp-api-checks/` | Build-only official example and lint verification |
| `test-target/`, `test-secondary/` | Independent Android test applications |
| `samples/` | Script and native module examples |
| `scripts/` | Build adapters and device test runners |
| `third_party/` | Pinned upstream source, optional framework patches and licenses |

## Build

Use JDK 21 to run Gradle, a Java 17 toolchain, Node 22.13 or newer, and an Android SDK containing platforms 35 and 37, Build Tools 35.0.0, NDK 29.0.14206865 and CMake 3.22.1. Set `ANDROID_HOME` to the SDK directory.

```sh
git submodule update --init --recursive
./gradlew :app:assembleDebug
./gradlew lspApiCompatibilityCheck
```

Java formatting uses Spotless with Palantir Java Format, import ordering, unused import removal and annotation formatting. Run `./gradlew format` to apply Java/Kotlin formatting or `./gradlew spotlessCheck` to check it. Generated files and upstream submodules are excluded.

Device tests install fixture APKs and change their scope temporarily. Use a configured test device with a compatible API 102 framework:

```sh
./gradlew lspApiDeviceTest -PdeviceSerial=emulator-5554
./gradlew moduleLifecycleDeviceTest -PdeviceSerial=emulator-5554
```

Source dependencies are pinned submodules. DexKit, EzXHelper, ECJ, R8 and dexlib2 use published packages. See [dependency provenance](third_party/UPSTREAM.md) and [optional framework patches](third_party/patches/README.md).
