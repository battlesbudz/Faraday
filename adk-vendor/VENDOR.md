# Vendored ADK modules — provenance and update procedure

Faraday does not depend on ADK from Maven or from upstream Google. The ADK
code in this repository is a **vendored copy of our own fork**, so we can
change it as we choose and update it on our schedule.

| | |
|---|---|
| Fork | `battlesbudz/adk-kotlin` (fork of `google/adk-kotlin`, Apache-2.0) |
| Pinned fork commit | `93bad11cd090d4167a8fdbf8b65bb162fd1d2215` (fork `main` at vendoring time) |
| Fork working branch | `spike/faraday-integration` (created at the pinned commit; fork-side changes, if ever needed, land there and the pin moves to that branch's head) |
| Vendored by | ADK fork-adoption spike, Faraday branch `spike/adk-fork-adoption` |
| Upstream build system | Kotlin Multiplatform, Gradle 9.3.1 / AGP 9 (`com.android.kotlin.multiplatform.library`) |
| Faraday build system | Gradle 8.10.2 / AGP 8.7.3 — an included/composite build is impossible (an included build runs under the main build's Gradle), so the fork's Android-variant sources are compiled as plain Android library modules with Faraday's toolchain. Kotlin is 2.3.21 on both sides. |

## What is vendored, and from where

### `:adk-core` ← fork `core/`

| Fork source set | Files | Lands in |
|---|---|---|
| `core/src/commonMain/kotlin/` | 389 `.kt` | `adk-core/src/commonMain/kotlin/` |
| `core/src/commonJvmAndroidMain/kotlin/` | 56 `.kt` | `adk-core/src/commonJvmAndroidMain/kotlin/` |
| `core/src/androidMain/kotlin/` | 20 `.kt` | `adk-core/src/androidMain/kotlin/` |

The three source sets are one target's union upstream (Android consumes
commonMain + commonJvmAndroidMain + androidMain), and `adk-core` keeps the
fork's own layout and hierarchy (commonJvmAndroidMain between commonMain
and androidMain). The module is built with the classic
`org.jetbrains.kotlin.multiplatform` + `com.android.library` combination
and an `androidTarget` — not AGP 9's KMP library plugin, which Faraday's
AGP 8.7.3 cannot run, and not a plain Android library: the sources pair
27 `expect` declarations in commonMain with `actual`s in the platform
source sets, and Kotlin 2.x pairs expect/actual only across a real
multiplatform source-set hierarchy. (Two spike builds proved the
alternatives fail: merging the sets into one directory silently drops
the twelve expect/actual file pairs that share a relative path, and
compiling the union in one plain module — even with `-Xmulti-platform` —
leaves every actual "without a corresponding expected declaration".)
Dependency versions and scopes in `adk-core/build.gradle.kts` are the
fork's own, transcribed from its `core/build.gradle.kts` and
`gradle/libs.versions.toml` at the pinned commit. Deliberate divergences
from upstream's build:

- **No KSP.** Upstream processes Room and AppSearch annotations. Nothing
  in the spike instantiates `RoomSessionService` (its Room database needs
  the generated `AdkSessionsDatabase_Impl`) — see the spike analysis.
  `AppSearchMemoryService` uses programmatic schemas and GenericDocument,
  so it needs no codegen.
- **AppSearch is pinned to 1.1.0-beta01** (fork: 1.1.0). AppSearch
  1.1.0's AAR metadata requires compileSdk 36 and AGP 8.9.1; Faraday
  builds with compileSdk 35 / AGP 8.7.3, and
  `:app:checkReleaseAarMetadata` rejects the combination. beta01 is the
  newest release whose metadata this toolchain satisfies
  (minCompileSdk 35, no AGP floor — the stricter requirements landed in
  1.1.0-rc01; verified from the artifacts' own
  `aar-metadata.properties`). Revisit when Faraday's toolchain moves.
- **kxml2 is compileOnly** (fork: implementation). Its jar bundles the
  `org.xmlpull.v1` API classes that Android's framework also ships;
  packaged as program classes they make R8 fail the app build
  ("Library class … implements program class org.xmlpull…"). The only
  vendored user of kxml2 classes is a prompt-text tool-description
  utility with no callers in the vendored modules, so the spike compiles
  against kxml2 without packaging it; a production adoption should
  instead strip `org/xmlpull/**` from the jar via an artifact transform
  and keep the dependency whole.
- **compileOnly stays compileOnly** (ktor-http, MCP client, AppFunctions,
  ktor-client-okhttp), mirroring upstream.

### `:adk-litertlm` ← fork `litertlm/`

| Fork source set | Files | Lands in |
|---|---|---|
| `litertlm/src/commonJvmAndroidMain/kotlin/` | 4 `.kt` | `adk-litertlm/src/main/java/` |

(The module has no commonMain, androidMain or jvmMain sources upstream.)

**Deliberate divergence — the LiteRT-LM artifact.** Upstream depends on
stock Maven `com.google.ai.edge.litertlm:litertlm-android:0.16.1`.
Faraday's app runs on the reviewed, patched SDK AAR built by CI
(`com.google.ai.edge.litertlm` classes from `third_party/litert-lm-0.18.0`;
`app/build.gradle.kts` records that the stock Maven artifact is *not*
API-compatible), and two copies of the same classes cannot coexist in one
APK. `:adk-litertlm` therefore declares the reviewed AAR **compileOnly**
(via the same `litertLmBridgeAar` Gradle property the app uses) and the
app supplies the classes at runtime. The ADK sources compile unmodified:
the surface they use (`Engine`, `EngineConfig`, `Conversation`,
`ConversationConfig`, `Contents`, `Message`, `OpenApiTool`, `tool(...)`)
is the same surface Faraday's own engine code uses.

### Not vendored

- `mlkit/` — ADK's Gemini Nano backend. Its own docs state tool calls are
  dropped; Faraday does not use Nano. Out of scope by design.
- `a2a/`, `devtools/`, `examples/`, `sampleweatheragent/` — not needed by
  the spike. `examples/android`'s `litertlmchat` app was used as the
  reference implementation for the spike surface.
- Non-Android source sets (`jvmMain`, `appleMain`, `wasmJsMain`, …) and
  all test sources.

## Updating the vendored copy

1. In the fork (`battlesbudz/adk-kotlin`), merge upstream `google/adk-kotlin`
   changes into `spike/faraday-integration` (or a successor branch) and
   resolve conflicts there — the fork is ours, so ADK changes we need are
   made and reviewed in the fork, never by patching the vendored copy.
2. Note the new fork commit to pin.
3. Re-copy the source sets listed above from the fork at that commit into
   their `adk-core/src/<source-set>/kotlin/` directories (and
   `adk-litertlm/src/main/java/`), replacing the trees wholesale (no hand
   edits to vendored files; if a vendored file ever must change, the
   change goes to the fork first and is re-vendored).
4. Re-check the fork's `gradle/libs.versions.toml` and each module's
   `build.gradle.kts` for dependency changes; mirror them in the vendored
   modules' build files.
5. Update the pinned commit in this file, and build.
