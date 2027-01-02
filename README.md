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

After changing scope in your framework manager, use **Run → Target process → Refresh connection and targets**. Target discovery establishes provider visibility for the current scope, including apps approved while the controller was already running. Injected targets register on their next retry; refresh again to see them in the list.

If an injected app never appears in the target list, open **Run → Target process → Connection diagnostics** to inspect the controller's last 64 connection records. They include framework binding, visibility grants and authenticated registration results. On Android 13 and later, grant records also report whether Android says the target can query the controller package. Unchanged successful visibility snapshots are coalesced, with a refresh counter and duration summary at most every 30 seconds, so polling does not erase the connection history. These records remain in memory until the controller process exits. For both sides of registration, start `adb logcat -v threadtime -s meowscope-connect:I '*:S'` before opening MeowScope and restarting the authorized target. Target records distinguish provider acquisition, provider calls and Binder lease setup, and include package, UID, PID and process-instance identifiers. Module-load records include the framework-supplied module UID, APK and native-library paths; rejected registration also identifies the matching framework injection state, or `not_reported` when no exact UID/PID/process entry exists. Repeated identical target failures are logged at most once every 30 seconds while registration continues to retry every two seconds. Connected ordinary app targets confirm their exact registration over a one-way lease channel every 30 seconds; if the controller has lost that record, they register again through the original authorization checks. A confirmation expires after 10 seconds without treating the connection as lost. Retries back off from 30 seconds to five minutes; late replies to expired checks are ignored. Retries are rate limited, but a persistently frozen controller can still accumulate queued one-way confirmations until it runs or dies. Duplicate delivery of the same framework connection preserves existing registrations. Endpoint setup retries eligible runtime failures up to five attempts with backoff; failed candidates release their transport resources without closing the script runtime. A terminal setup failure is logged with its reason; after the retry limit, restart the target to try again. Package visibility probes are diagnostic snapshots and do not establish authorization or completed registration.

Managed hooks belong to a script session. Direct LSP handles and native resources remain the responsibility of the script or library. Native callbacks remain resident until process exit: update the startup profile, end the selected injected process and reopen the target to load a replacement. After updating MeowScope itself, also restart existing targets before their first Native or DexKit use: an old Java runtime can retain a library path removed by Android during the update. A `NATIVE_RESTART_REQUIRED` diagnostic identifies this condition; the runtime does not mix the old Java code with a new installation's native libraries. Process self-exit affects one process and does not put the package into Android's force-stopped state. Java framework reload is available for eligible sessions.

Scripts execute with the target process's privileges; they are not sandboxed. Optional observation and process extensions depend on the running framework.

The Compose interface uses Miuix navigation, glass bars, preferences and dialogs. **Home** shows the framework status and recent documents. **Configuration** opens scripts, native modules, connections and deployment management. **Settings** contains appearance and HTTP MCP. Swipe horizontally or tap the navigation bar to switch pages. Wide windows use a navigation rail. Theme, smooth corners and blur are saved independently. Glass falls back to solid surfaces on Android 8.1–12L.

MeowScope follows the system language and supports English and Chinese. On Android 13 and later, you can also choose a language just for MeowScope in Android’s app language settings. Switching languages preserves existing document names and source code.

Create a Java or Kotlin document from **Home → New script** or **Configuration → Script library**, save and compile it, then select a target for deployment. Kotlin scripts implement `DynamicScript` in a class with a public no-argument constructor and share the module's Kotlin standard library. Compilation accepts one source document and the bundled Android/script APIs; external compiler plugins and arbitrary Maven dependencies are not editor inputs. Canceling or losing the compiler process leaves the previously published artifact intact. Saved Java documents remain compatible.

Each document has a **Delete** action in the library and **Delete script** in its editor. The confirmation names the document; deletion cancels its compilation and removes local source, build output and native attachments. If deployment records exist, the dialog provides **Manage deployments** and the library retains a **Deployments with deleted sources** entry. That entry remains available after restarting the app to query or stop deployed sessions and disable startup profiles, without consuming a source-document slot or allowing new deployments. Local deletion does not stop a target process or alter its startup configuration.

Open **Configuration → C/C++ native modules** to create a C17 or C++17 document. For compilation, install the ARM64, ARM32, x86-64 or x86 compiler plugin APK matching the device from [Releases](https://github.com/XiaoTong6666/MeowScope/releases) using the Android system installer. MeowScope detects the installed plugin automatically; no in-app import or shared UID is needed. **Compiler plugin** shows its status and offers optional download and local APK installation shortcuts. The optional plugin contains Clang/LLD 21.1.8, NDK 29 headers, JNI headers and `lsp_native_api.h`; no Termux installation is needed. The main APK contains no Clang/LLVM binaries. Java, Kotlin and precompiled native libraries work without the plugin. App and plugin must use the same signing certificate; compatibility is checked by plugin API version, not identical app version numbers.

Export `native_init` using the supplied template. Compilation builds a shared library for the current device's ARM64, ARM32, x86-64 or x86 ABI, verifies the export without loading user code, and packages it with an automatically generated loading entry. Each document retains its own library name, so separate modules can coexist in a process. C++ uses a statically linked standard library.

Native compilation requires Android 10 or newer and targets API 29. It accepts one source file with the bundled headers and libraries, rather than a CMake project or arbitrary compiler flags. Compilation has a 60-second deadline for Java, 120 seconds for Kotlin and 180 seconds for C/C++; complex inputs can reach this limit on a phone. Canceling a native compilation or losing its owning process also terminates Clang/LLD.

**Precompiled .so / DartPlant** is a secondary entry inside the C/C++ page. It opens a Kotlin loading script or the `.dexs` importer. The editor's native attachment section imports prebuilt `.so` files, detects their ABI, and lets you mark libraries exporting the LSP `native_init` entry; dependencies can remain unmarked. Saving and compiling packages these files with the document. Copy the loading snippet and supply the library's matching native or JNI calls. DartPlant uses this workflow with its own LSP adapter and compatible VM build; the editor does not generate DartPlant bindings.

C/C++ documents and documents with native attachments default to deployment on the next target start. To replace an already loaded native module, publish the startup configuration and end the selected process, then reopen the target. Prebuilt `.dexs` modules remain available through the connection/import page.

## HTTP MCP

Open **Settings → HTTP MCP**, enable the service and copy its connection configuration into an MCP client. The service listens on `0.0.0.0:8765` by default. Clients on the same phone use `http://127.0.0.1:8765/mcp`; clients on another device replace `127.0.0.1` with the phone's reachable IPv4 address. Every request requires the supplied `Authorization: Bearer` header. It runs as a foreground service; stopping it revokes the token, and starting it again generates a new one. A computer, Python and ADB are not required for normal use. The device's network policy must allow MeowScope to receive connections.

Host validation permits localhost and the phone's IPv4 addresses when the service starts. Restart the service after its network addresses change and update the client's token. For Codex, use the copied token in its MCP configuration:

```toml
[mcp_servers.meowscope]
url = "http://PHONE_IP:8765/mcp"
http_headers = { Authorization = "Bearer TOKEN_FROM_APP" }
```

The endpoint uses the official Kotlin MCP SDK 0.17.0 and Ktor CIO 3.6.1. It implements stateless Streamable HTTP with JSON responses; GET and DELETE return 405. `tools/list` and `meowscope_status` describe the operations actually registered in the running build.

| App operation | MCP tools |
| --- | --- |
| Service information | `meowscope_status` |
| Script library and editor | `documents_list`, `document_read`, `document_create`, `document_save`, `document_delete` |
| Compilation and cancellation | `compilation_start`, `compilation_status`, `compilation_cancel` |
| Native attachments and loading snippets | `native_attachments_list`, `native_attachment_entry`, `native_attachment_remove` |
| Import `.so` attachments or precompiled `.dexs` | `artifact_upload_begin`, `artifact_upload_chunk`, `artifact_upload_status`, `artifact_upload_finish`, `artifact_upload_cancel`, `imported_bundle` |
| Export a compiled `.dexs` | `compiled_artifact_read` |
| Deployments with deleted sources | `deleted_deployments` |

`meowscope://status` and `meowscope://documents` are also available as resources. Source offsets count Unicode code points. Continue a source or diagnostic read with the returned content `revision` and `nextOffset`; a changed revision requires restarting the read. List cursors order by document ID and are not snapshots across edits.

Create documents with a client-generated UUID and a language (`JAVA`, `KOTLIN`, `C` or `CPP`). Retrying creation while that document exists returns it without resetting its contents. Saves, deletion and attachment changes require the latest `editRevision`. This protects both source and title from concurrent UI or client edits. Compiler publication does not invalidate this editing identity. The editor preserves unsaved input on conflicts and offers an explicit reload action.

Start compilation with the document's compilation `revision`; poll the returned `jobId` until `complete` is true. Cancel by that exact job ID. Jobs belong to the controller process and continue across HTTP disconnects and MCP listener restarts; the last 16 completed snapshots remain queryable until the controller process exits. A cancellation cannot stop a newer job on the same document. `PUBLISHING` is too late to cancel, and `SUPERSEDED` means source or attachments changed before publication. Diagnostics are available through `document_read`.

Uploads accept at most 8 MiB, in base64 chunks containing at most 64 KiB of decoded bytes. `format=native` requires a document ID and editing revision; `format=bundle` selects a `.dexs` on the app's import page without deploying it. The listener retains one upload for at most five minutes. Identical chunk retries are accepted; gaps, conflicting bytes and incorrect final length or SHA-256 are rejected. Finishing releases the upload even on validation failure. Once finishing starts it cannot be canceled; query the document or imported selection after an uncertain reply. Stopping MCP discards incomplete uploads and immediately revokes admission; already accepted imports may still finish. Export uses bounded base64 pages tied to the expected artifact SHA-256.

Both Debug and Release builds expose `target_*` tools for installed apps authorized in the module's LSP scope. Targets do not need to be debuggable or signed with the controller's certificate. Process operations use the controller's authenticated inventory and check the exact target instance, UID/owner UID and package process identity.

| Target operation | MCP tools |
| --- | --- |
| Framework connection, authorized scope and process inventory | `target_list` |
| Dynamic scope approval and removal | `target_scope_request`, `target_scope_result`, `target_scope_remove` |
| Process capabilities and current session | `target_describe`, `target_current` |
| Deploy local documents or imported bundles | `target_deploy`, `target_bundle_deploy`, `target_result` |
| Stop and inspect sessions | `target_stop`, `target_session_status` |
| Logs and managed observation timeline | `target_logs`, `target_events` |
| Startup profiles | `target_startup_list`, `target_startup_publish`, `target_bundle_startup_publish`, `target_startup_disable` |
| Injected process self-exit and death confirmation | `target_terminate`, `target_exit_result` |
| App launch, package stop and Android stopped state | `target_launch`, `target_stop_package`, `target_package_status` |
| Java framework reload | `target_framework_reload`, `target_framework_reload_result` |
| Optional isolated-child extension | `target_debug_capabilities`, `target_debug_processes` |
| Optional root syscall collector | `target_trace_start`, `target_trace_read`, `target_trace_mark`, `target_trace_stop` |
| Independent secondary-app behavior checks | `fixture_probe` |

For an app outside the scope, call `target_scope_request` with its package name and poll `target_scope_result` with the returned `requestId`. This reuses the app's dynamic scope flow and the framework's user authorization; a pending request does not authorize deployment. After approval, restart the app if needed and select its current `instance` from `target_list`. Scope removal and cleanup queries remain available after revocation. The independent `fixture_probe` oracle remains restricted to the signed, debuggable secondary test app.

These tools reuse the app's existing controller and authenticated Binder IPC. Runtime responses retain the controller's `code`, request, instance, session and generation fields; rejected or unsupported operations also set MCP `isError`. A queued request or unconfirmed exit is not a completed operation. Session tools accept exactly one local document `id` or imported `scriptId`. Deployments require a new request UUID, a generation above the current high-water mark and a deadline within 30 seconds of the controller uptime returned by `target_list`. Query the original request after an uncertain reply instead of issuing a second deployment. Imported deployments also require the expected bundle SHA-256 so another import cannot silently change the selected artifact.

Startup publication accepts `PACKAGE_READY` (before Application creation) or `PACKAGE_LOADED` (earlier factory stage). Supplying `endInstance` publishes first and then requests self-exit through the captured injected endpoint. Native updates use this restart path; stopping a script does not unload native libraries. Scope approval still uses the framework's user approval flow. Isolated-process and root tracing tools retain their framework, kernel and authorization requirements; their presence in the catalog does not imply device support. Read paginated logs/events and save the returned data in the client to export a timeline.

For interactive debugging, prefer the client's connected MCP tools directly. Sending source, compiling, deploying and reading results require no host-side Python script, custom HTTP wrapper or ADB command. The server also supplies this guidance in its MCP initialization instructions. Check `meowscope_status` and `target_list` before choosing operations; compilation alone does not execute a document.

For UI or runtime inspection of an application you develop or are authorized to test, send a bounded Java/Kotlin diagnostic document through `document_create` and `document_save`. Inspect compilation results before deploying it to the selected process. A diagnostic script can read Android Views; Compose screens may require their semantics tree or accessibility node provider because the View tree alone can omit text and controls. Read UI objects on the main thread, keep observations read-only, bound traversal and output, and return results through script logs or managed observations. Read these with `target_logs` or `target_events`, respecting cursors and loss indicators. Stop the exact diagnostic session afterward and confirm cleanup with `target_session_status`.

`target_logs` returns `nextCursor`. `target_events` accepts at most 16 events per page; decode its event strings and continue from the last event's `sequence`. Its `latest` field describes the end of the retained history, so using it as a page cursor can skip unread events. Check `gap`, `dropped` and `errors`, and preserve each value's truncation flag when interpreting observations.

Use `target_launch` with a scoped package name to open its default launcher activity in the controller's Android user. With authorized `su`, the tool returns Android's activity-start result. Without it, the tool requests an ordinary Android launch and returns `LAUNCH_REQUESTED`; background-start restrictions can still prevent the activity from opening. Refresh `target_list` to select the new injected instance. Packages without an enabled launcher return `NO_LAUNCHER`.

`target_stop_package` uses authorized `su` to invoke Android's package force-stop and verify the stopped flag. If `su` is missing or refuses access, it falls back to the existing LSP channel and requests self-exit from the captured registered processes. Check `backend` (`ROOT` or `LSP`), `stopped` and the individual process receipts: the fallback cannot stop uninjected processes or set Android's stopped flag, and Android may restart a process. `target_exit_result` confirms each original instance's death. `target_package_status` reads the stopped flag, launcher and registered processes; an empty inventory alone does not establish force-stop. The controller's own UID and non-application UIDs are excluded from these package operations.

The root helper accepts only these package operations, checks the selected installation and controller process identity, and expires after eight seconds. An uncertain root operation returns `ACTION_UNCONFIRMED` without dispatching a second fallback. Inspect package state before retrying. Package operations preserve startup profiles: complete the stop, call `target_launch`, and select the new instance for a restart. Scope approval does not inject an already running process. `target_terminate` remains available for self-exit of one exact injected instance. There are currently no dedicated UI-tree or click tools.

For device acceptance, build the Debug app and test APK, install the Python test dependencies in a virtual environment, and run the client against an unlocked device. The runner creates its own documents, exercises the real HTTP endpoint and cleans up its service and artifacts. It uses an ADB forward by default; `--host PHONE_IP` tests a direct IPv4 connection. The default suite does not require LSP scope. Build the compiler plugin matching the device before running the suite; the runner installs it with the controller APK.

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :native-compiler-plugin:assembleX64Debug
# Use assembleArm64Debug, assembleArm32Debug or assembleX86Debug for that ABI.
python3 -m venv build/mcp-test-venv
build/mcp-test-venv/bin/pip install -r scripts/mcp/requirements.txt
build/mcp-test-venv/bin/python scripts/mcp/device.py --serial emulator-5554
```

Add `--fixtures` on a configured API 102 LSP device to verify Java, Kotlin, C and C++ compilation, actual fixture behavior, managed cleanup, startup loading, imported bundles and process death through MCP. Build `:test-target:assembleDebug :test-secondary:assembleDebug` first. This mode temporarily configures the two fixture scopes, restores the original scope and imported-bundle selection, and removes only its own uploads and deployment records. Root collector and optional process-extension acceptance depend on a separately configured environment.

On rooted test devices where `run-as` is disabled, `--root-receipts` uses already authorized `su` access for the test's private coordination files. The HTTP server itself runs under the app UID and does not require root.

## Repository layout

| Directory | Responsibility |
| --- | --- |
| `app/` | Controller UI, script storage, injected module and process transport |
| `script-api/` | Script entry points and public contracts |
| `script-runtime/` | Sessions, managed hooks, resource ownership and lifecycle |
| `script-bundle/` | Bundle verification, metadata and DEX compatibility |
| `script-compiler/` | Java/Kotlin/C/C++ compilation, D8 conversion and diagnostics |
| `native-compiler-plugin/` | Optional ABI-specific Clang/LLD and NDK toolchain APKs |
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

On a Linux x86-64 host, use JDK 21 to run Gradle, a Java 17 toolchain, Node 22.13 or newer, Python 3.9 or newer, `patch`, `patchelf`, `dpkg-deb`, and an Android SDK containing platforms 35, 36 and 37.2, Build Tools 35.0.0 and 36.0.0, NDK 29.0.14206865 and CMake 3.22.1. Set `ANDROID_HOME` to the SDK directory. The main app build prepares the pinned Kotlin compiler. Native compiler plugins are built separately for each ABI and reuse checksum-verified downloads. Their executables run from Android-installed library directories; the first native compilation extracts plugin headers and libraries into private app storage. Install platforms 37.0 and 37.2 and Build Tools 37.0.0 for all modules and release verification.

```sh
git submodule update --init --recursive
./gradlew :app:assembleDebug
# Optional native compiler, choose the device ABI:
./gradlew :native-compiler-plugin:assembleArm64Debug
./gradlew :native-compiler-plugin:assembleArm32Debug
./gradlew :native-compiler-plugin:assembleX64Debug
./gradlew :native-compiler-plugin:assembleX86Debug
./gradlew lspApiCompatibilityCheck
```

Version codes are the full Git commit count and version names are `1.<count>`. Use a full clone. Debug and Release APKs use the Android debug signing configuration. CI restores the project key from the base64 `ANDROID_DEBUG_KEYSTORE` secret; published builds fail if it is missing. Every main-branch push publishes a `v<count>` nightly release with one universal main APK and four optional ABI-specific compiler APKs, plus `SHA256SUMS`. Release notes include the latest commit's full message. Pull requests build and check artifacts without publishing or accessing the signing secret.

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
checks C/C++ diagnostics, packaging and native child process cleanup. Native and library device tasks build and install only the selected device ABI plugin (override detection with `-PnativeCompilerAbi=arm64-v8a`, `armeabi-v7a`, `x86_64` or `x86`). Editor UI
tests need an unlocked device.

Source dependencies are pinned submodules. DexKit, EzXHelper, ECJ, Kotlin, R8 and dexlib2 use published packages. The Android Clang/LLD distribution uses pinned Termux binary packages and NDK assets. See [dependency provenance](third_party/UPSTREAM.md) and [optional framework patches](third_party/patches/README.md).

## License

Copyright 2026-2027 XiaoTong6666.

MeowScope's original source code is licensed under the [Apache License, Version 2.0](LICENSE). Third-party components retain their respective copyrights and licenses. See [dependency provenance](third_party/UPSTREAM.md) and the license files under [third_party/notices](third_party/notices).
