# Android C/C++ compiler distribution

The optional MeowScope compiler plugin packages the published Termux Android builds
of LLVM/Clang/LLD 21.1.8 with their runtime dependencies, one ABI per APK.
The main application does not bundle these binaries. Exact package versions, URLs and SHA-256 values
are pinned in `scripts/native-compiler/packages.json`. No Termux application or
service is required at runtime.

The build adapter changes runtime SONAME/NEEDED names and RPATH to private,
APK-installed library names. It preserves 16 KiB ELF alignment. These changes,
and the small process-lifetime launcher, are reproducible from
`scripts/build-native-compiler.py`. The compiler executables run from Android's
installed native library directory, without executing writable app data.

Headers, system library stubs, static C++ runtime and compiler builtins come from
Android NDK 29.0.14206865. The NDK notices and license files contained in the
downloaded packages are included in each plugin APK’s assets under
`compiler/native-notices/`.

Upstream sources and licenses:

- LLVM, Clang, LLD and libc++: https://github.com/llvm/llvm-project/tree/llvmorg-21.1.8
  (Apache 2.0 with LLVM exceptions; package license included in assets).
- Termux package recipes: https://github.com/termux/termux-packages
- Android NDK: https://github.com/android/ndk/releases/tag/r29
- libffi: https://github.com/libffi/libffi (MIT; package notice included).
- libxml2: https://gitlab.gnome.org/GNOME/libxml2 (MIT; package notice included).
- zlib: https://zlib.net/ (zlib license; package notice included).
- Zstandard: https://github.com/facebook/zstd (BSD 3-clause license).
- GNU libiconv: https://www.gnu.org/software/libiconv/ (LGPL 2.1 or later for the
  library; full license included here). Corresponding release sources are at
  https://ftp.gnu.org/pub/gnu/libiconv/libiconv-1.19.1.tar.gz . The library remains
  dynamically linked; the build adapter can package a replacement build.

Generated binaries and downloaded archives stay in `build/native-compiler/`;
they are not vendored into the source tree.
