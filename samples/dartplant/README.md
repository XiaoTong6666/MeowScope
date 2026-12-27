# DartPlant interoperability example

This script integrates a separately built DartPlant native library through the original LSP API. meowscope does not implement the Dart ABI or bundle DartPlant. The example expects DartPlant's fixture callback ABI version 2 and its matching external Flutter fixture.

Build the native library, base APK, optional deferred split and matching sidecar using the DartPlant project's instructions. The sidecar must describe the exact Flutter `libapp.so`; release and profile artifacts are not interchangeable.

From the meowscope root:

```sh
python3 scripts/build-dartplant-fixture.py /path/to/libdartplant.so
python3 scripts/prepare-flutter-fixture.py /path/to/app-release.apk \
  --deferred-apk /path/to/deferred_probe-release.apk
MEOWSCOPE_FLUTTER_APK="$PWD/build/flutter-interop/external-flutter-isolated.apk" \
MEOWSCOPE_FLUTTER_DEFERRED_APK="$PWD/build/flutter-interop/deferred-flutter-isolated.apk" \
MEOWSCOPE_DARTPLANT_BUNDLE="$PWD/build/dartplant-fixture/dartplant-interop.dexs" \
./gradlew flutterInteropDeviceTest -PdeviceSerial=ARM64_SERIAL
```

The preparation helper uses a separate fixture package, preserves DEX/ELF bytes and verifies split resources. It requires apktool, Android build tools and a local debug signing key. The test runner restores the fixture's original scope.

The native test requires ARM64 Native API v2. It checks the external-module subset, including hook/original/unhook, callback values, object roots, deferred loading and multiple engines. Results from this fixture do not establish all Dart versions or internal DartPlant modes, and do not imply native module hot unload support.
