# Kotlin compiler for Android

MeowScope packages the official `org.jetbrains.kotlin:kotlin-compiler-embeddable:2.5.0`
Maven distribution as an isolated DEX resource for its private compiler process.
It uses the published `:sources` archive for the source adaptations below; no
Kotlin source checkout is vendored. The reference Git tag is `v2.5.0`, commit
`9e595e8c8769c928d75875e38cf9daa27f10105e` in <https://github.com/JetBrains/kotlin>.

`LICENSE.txt`, `NOTICE.txt`, `COPYRIGHT.txt` and `third_party/` contain unchanged
upstream license texts from that commit's `license/` directory. Generated source
files retain their copyright headers. This directory is included in the compiler
resource under `META-INF/dependency-notices/`, alongside notices found in its JAR
inputs. The compiler resource contains no test probes.

Local adaptations, updated 2026-12-28:

- `scripts/kotlin-compiler/android-metrics.patch`: remove unavailable JMX collectors
  from `PerformanceManager.kt`, preserve wall-clock timing, and reject unsupported
  detailed CPU/user metrics.
- `scripts/kotlin-compiler/android-token-map.patch`: map PSI token fields to KMP
  constants by explicit names instead of reflection enumeration order. The build
  relocates the IntelliJ import to the official embeddable namespace.
- `script-compiler/src/kotlinAdapter/`: a host-only ASM adapter replaces IntelliJ's
  `getAndAddInt` MethodHandle with an equivalent volatile-read/CAS loop. Ordinary
  Android App UIDs cannot resolve that method at the current target SDK. The
  adapter checks the pinned bytecode shape; it does not change Android policy.
- `script-compiler/src/kotlin/`: a small bridge calls K2 with bounded diagnostics
  and performance collection disabled. Only platform types cross its loader boundary.

`scripts/build-kotlin-compiler.py` checks the compiler, source and Trove SHA-256
values in `adapter.json`, applies the adaptations, and converts the distribution
with D8. Inputs and output hashes are recorded in `build/kotlin-compiler/distribution.json`.
The controller and user scripts use the published Kotlin 2.5.0 standard library;
the compiler's own dependencies stay in its isolated loader.

Additional Maven packages used by the compiler distribution:

| Package | Purpose | License and sources |
| --- | --- | --- |
| Kotlin stdlib/build-tools-api/daemon 2.5.0; kotlin-reflect 1.6.10 | Upstream compiler dependencies | Apache-2.0; [Kotlin](https://github.com/JetBrains/kotlin) and matching Maven source artifacts |
| kotlinx-coroutines-core-jvm 1.8.0 | Upstream compiler dependency | Apache-2.0; [source tag](https://github.com/Kotlin/kotlinx.coroutines/tree/1.8.0) |
| org.jetbrains:annotations:13.0 | JetBrains annotations | Apache-2.0; [sources](https://repo.maven.apache.org/maven2/org/jetbrains/annotations/13.0/annotations-13.0-sources.jar) |
| org.jetbrains.intellij.deps:trove4j:1.0.20200330 | IntelliJ's JAR filesystem fallback | LGPL-2.1 with CERN notices in `trove4j/`; [exact source artifact](https://repo.maven.apache.org/maven2/org/jetbrains/intellij/deps/trove4j/1.0.20200330/trove4j-1.0.20200330-sources.jar) |
| com.android.tools:r8:9.6.3 | D8 with Kotlin 2.5 metadata support | BSD-3-Clause and bundled dependency notices; [source](https://r8.googlesource.com/r8/) |

Trove is unmodified before D8 conversion. Its notice files were copied verbatim
from `JetBrains/intellij-deps-trove4j` commit
`29150c19710ef1581c790d0502cf299583db7322`. To rebuild or relink the compiler resource,
initialize this repository's dependencies and run `./gradlew prepareKotlinCompiler`,
then `python3 scripts/build-kotlin-compiler.py "$PWD" "$ANDROID_HOME"`. The unmodified
Trove JAR is a separate build input at `build/kotlin-compiler/inputs/`; supplying a
modified version requires replacing the `kotlinCompilerTools` Trove dependency
in the root Gradle build with that JAR and updating its recorded checksum. Rebuild the APK with
`./gradlew :app:assembleDebug` to package the replacement resource.
