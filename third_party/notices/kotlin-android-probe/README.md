# Kotlin Android compiler experiment

The opt-in `kotlinAndroidProbe` task consumes Maven artifacts, including the published
`org.jetbrains.kotlin:kotlin-compiler-embeddable:2.5.0:sources` artifact. It does not
vendor a Kotlin source tree or add a compiler dependency to the application.
The reference Git tag is `v2.5.0`, commit
`9e595e8c8769c928d75875e38cf9daa27f10105e` in
<https://github.com/JetBrains/kotlin>.

`LICENSE.txt`, `NOTICE.txt`, and `COPYRIGHT.txt` are unchanged copies from that
commit's `license/` directory. Generated source files retain their copyright headers.
The local modifications, dated 2026-12-26, are maintained as reviewable patches in
`scripts/kotlin-probe/android/`:

- `PerformanceManager.kt`: remove unavailable JMX collectors, preserve wall-clock
  timing, and reject requests for unsupported detailed CPU/user metrics.
- `PsiTokenUtils.kt`: associate PSI node fields with the corresponding KMP constants
  by explicit names instead of relying on reflection enumeration order.
- The build relocates the latter file's IntelliJ import to the namespace used by the
  official embeddable compiler. All generated sources/classes stay under `build/`.

The compiler, source archive and Trove artifacts are checked against SHA-256 values
in `adapter.json`. Every run records hashes for dependencies, patches and output
artifacts. These are local experimental outputs, not a released compiler distribution.

Additional unmodified Maven packages:

| Package | Purpose | Upstream license information |
| --- | --- | --- |
| `org.jetbrains.intellij.deps:trove4j:1.0.20200330` | IntelliJ's old JAR filesystem fallback | LGPL-2.1, as declared in its [POM](https://repo.maven.apache.org/maven2/org/jetbrains/intellij/deps/trove4j/1.0.20200330/trove4j-1.0.20200330.pom); [source repository](https://github.com/JetBrains/intellij-deps-trove4j) |
| `com.android.tools:r8:9.6.3` | Experiment-only D8 with newer Kotlin metadata handling | BSD-3-Clause and bundled dependency notices; [R8 source](https://r8.googlesource.com/r8/) |

The existing application's R8 8.5.35 dependency is separate from this experiment.
Publishing an adapted compiler would also require preserving the complete
distribution's third-party notices and the source/relinking obligations of its
dependencies; this directory is the provenance record for the local source patches.
