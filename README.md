# MeowScope

An Android controller and LSP module for editing, compiling and running dynamic DEX scripts in authorized application processes.

## Features

- A private script library with Java, Kotlin, C and C++ editing, diagnostics and on-device compilation.
- ECJ or the official Kotlin compiler → D8 → `.dexs`, in a private compiler process with cancellation and crash recovery.
- Android Clang/LLD → native `.so` plus a generated loading entry → `.dexs`, using the same compiler process and deployment flow.
- Import and deploy precompiled `.dexs` bundles, replace script generations and stop managed sessions.
- Access the original libxposed Java API through `context.lsp()`.
- Load standard LSP C/C++ modules from verified native attachments through `System.loadLibrary`, `JNI_OnLoad` and `native_init`.
- Optional method lookup with DexKit and EzXHelper, bounded logs and method observations.
- Run the same script immediately or from a startup profile before Application creation.

The target must already be injected by a compatible LSP framework. The controller uses the standard service SDK for scope, process inventory, remote preferences and files. Commands and replies use an authenticated one-way Binder channel.

Managed hooks belong to a script session. Direct LSP handles and native resources remain the responsibility of the script or library. Native callbacks remain resident until process exit: update the startup profile, end the selected injected process and reopen the target to load a replacement. Process self-exit affects one process and does not put the package into Android's force-stopped state. Java framework reload is available for eligible sessions.

Scripts execute with the target process's privileges; they are not sandboxed. Optional observation and process extensions depend on the running framework.

Create a Java or Kotlin document in the script library, save and compile it, then select a target for deployment. Kotlin scripts implement `DynamicScript` in a class with a public no-argument constructor and share the module's Kotlin standard library. Compilation accepts one source document and the bundled Android/script APIs; external compiler plugins and arbitrary Maven dependencies are not editor inputs. Canceling or losing the compiler process leaves the previously published artifact intact. Saved Java documents remain compatible.

Each document has a **Delete** action in the library and **Delete script** in its editor. The confirmation names the document; deletion cancels its compilation and removes local source, build output and native attachments. If deployment records exist, the dialog provides **Manage deployments** and the library retains a **Deployments with deleted sources** entry. That entry remains available after restarting the app to query or stop deployed sessions and disable startup profiles, without consuming a source-document slot or allowing new deployments. Local deletion does not stop a target process or alter its startup configuration.

Open **C/C++ native modules** from the script library to create a C17 or C++17 document. The app bundles Clang/LLD 21.1.8, NDK 29 headers, JNI headers and `lsp_native_api.h`; no Termux installation or runtime download is needed. Export `native_init` using the supplied template. Compilation builds a shared library for the current device's ARM64 or x86-64 ABI, verifies the export without loading user code, and packages it with an automatically generated loading entry. Each document retains its own library name, so separate modules can coexist in a process. C++ uses a statically linked standard library.

Native compilation requires Android 10 or newer and targets API 29. It accepts one source file with the bundled headers and libraries, rather than a CMake project or arbitrary compiler flags. Compilation has a 60-second deadline for Java, 120 seconds for Kotlin and 180 seconds for C/C++; complex inputs can reach this limit on a phone. Canceling a native compilation or losing its owning process also terminates Clang/LLD.

**Precompiled .so / DartPlant** is a secondary entry inside the C/C++ page. It opens a Kotlin loading script or the `.dexs` importer. The editor's native attachment section imports prebuilt `.so` files, detects their ABI, and lets you mark libraries exporting the LSP `native_init` entry; dependencies can remain unmarked. Saving and compiling packages these files with the document. Copy the loading snippet and supply the library's matching native or JNI calls. DartPlant uses this workflow with its own LSP adapter and compatible VM build; the editor does not generate DartPlant bindings.

C/C++ documents and documents with native attachments default to deployment on the next target start. To replace an already loaded native module, publish the startup configuration and end the selected process, then reopen the target. Prebuilt `.dexs` modules remain available through the connection/import page.

## Repository layout

| Directory | Responsibility |
| --- | --- |
| `app/` | Controller UI, script storage, injected module and process transport |
| `script-api/` | Script entry points and public contracts |
| `script-runtime/` | Sessions, managed hooks, resource ownership and lifecycle |
| `script-bundle/` | Bundle verification, metadata and DEX compatibility |
| `script-compiler/` | Java/Kotlin/C/C++ compilation, D8 conversion and diagnostics |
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

On a Linux x86-64 host, use JDK 21 to run Gradle, a Java 17 toolchain, Node 22.13 or newer, Python 3.9 or newer, `patch`, `patchelf`, `dpkg-deb`, and an Android SDK containing platforms 35 and 37, Build Tools 35.0.0, NDK 29.0.14206865 and CMake 3.22.1. Set `ANDROID_HOME` to the SDK directory. The first build prepares the pinned Kotlin and native compiler packages; later builds reuse their checksum-verified downloads. Both native compiler ABIs are bundled, so the universal Debug APK is approximately 233 MiB and the first native compilation extracts the bundled headers and libraries into private app storage.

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
./gradlew editorDeviceTest -PdeviceSerial=emulator-5554
./gradlew kotlinEditorDeviceTest -PdeviceSerial=emulator-5554
./gradlew nativeEditorDeviceTest -PdeviceSerial=emulator-5554
./gradlew nativeSourceEditorDeviceTest -PdeviceSerial=emulator-5554
./gradlew scriptLibraryDeviceTest -PdeviceSerial=emulator-5554
```

`./gradlew compilerDeviceTest -PdeviceSerial=SERIAL` checks compiler isolation,
cancellation, timeout and controller/compiler death recovery without an enabled
LSP module. `./gradlew nativeCompilerDeviceTest -PdeviceSerial=SERIAL` additionally
checks C/C++ diagnostics, packaging and native child process cleanup. Editor UI
tests need an unlocked device.

Source dependencies are pinned submodules. DexKit, EzXHelper, ECJ, Kotlin, R8 and dexlib2 use published packages. The Android Clang/LLD distribution uses pinned Termux binary packages and NDK assets. See [dependency provenance](third_party/UPSTREAM.md) and [optional framework patches](third_party/patches/README.md).
