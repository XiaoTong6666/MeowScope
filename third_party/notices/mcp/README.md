# MCP dependency notices

The app consumes published Maven packages, pinned in `gradle/libs.versions.toml`:

- [Kotlin MCP SDK 0.17.0](https://github.com/modelcontextprotocol/kotlin-sdk/tree/0.17.0), source commit `bebe80d99bb9fe12943af13e4a15ff54c78976bf`. Its license describes the transition from MIT to Apache-2.0, with previously un-relicensed contributions retaining MIT. The complete upstream text is preserved in [kotlin-sdk-LICENSE](kotlin-sdk-LICENSE).
- [Ktor 3.6.1](https://github.com/ktorio/ktor/tree/3.6.1), source commit `26cc0037c9f671bbd090633aa2880badb7045855`, under Apache-2.0. See [ktor-LICENSE](ktor-LICENSE).

MeowScope supplies Android service ownership, document/compiler handlers and fixture adapters. It does not modify or copy the protocol implementation from either project.
