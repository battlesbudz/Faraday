# Lint burndown

Evidence: first evidence-mode release lint run 46906428431, artifact
`jarvis-lint-reports`, reported 82 findings (12 errors, 57 warnings and 13
information findings). Fourteen findings are fixed in code. The other 68 are
in `app/lint-baseline.xml`: 54 triaged noise / dependency-internal entries
generated from the report, plus 14 individually justified exceptions
documented below. No error-severity finding is baselined.

## Disposition by lint ID

| Lint ID | Count | Disposition |
| --- | ---: | --- |
| NewApi | 5 | Fixed: API 31 communication routing is guarded; API 30 uses legacy routing. |
| StateFlowValueCalledInComposition | 4 | Fixed: flow mutation/read callbacks are hoisted outside the composition lambda. Four more sites of the same check surfaced later in the round-2 test sources (three in ReleaseJourneyConversationUiTest, one in the restored test27) and were fixed the same way (collectAsState at the composition root); the final gate's lint report is the authority. |
| SuspiciousIndentation | 1 | Fixed: indentation corrected; the existing rejection recovery nesting was right. |
| ProduceStateDoesNotAssignValue | 1 | Fixed: the thumbnail decode now runs in a `remember` + `LaunchedEffect(attachment.uri)` pair with the same initial value, restart-on-uri-change and cancellation semantics. (The lint checker kept flagging the producer through three assignment forms — conditional statement, if-expression, and block statement — although the producer did assign `value`; the restructured form is the standard idiom and removes the flagged call.) |
| PermissionImpliesUnsupportedChromeOsHardware | 1 | Fixed: optional camera feature declaration added. |
| Recycle | 7 | Baseline: justified exception — false positive; every site already closes its stream/cursor with `use {}` (verified by reading each site); evidence below. |
| StaticFieldLeak | 3 | Baseline: justified exceptions; evidence below. |
| ClickableViewAccessibility | 2 | Fixed: touch-up calls `performClick()` and retains the existing takeover notification and event propagation. |
| ExportedService | 1 | Baseline: justified exception; evidence below. |
| PrivateApi | 1 | Baseline: justified exception; evidence below. |
| QueryPermissionsNeeded | 1 | Baseline: justified exception; evidence below. |
| UnsafeDynamicallyLoadedCode | 1 | Baseline: justified exception; evidence below. |
| ApplySharedPref | 1 | Baseline: justified exception; evidence below. |
| InlinedApi | 3 | Baseline. |
| OldTargetApi | 1 | Baseline. |
| GradleDependency | 17 | Baseline. |
| ModifierParameter | 1 | Baseline. |
| ChromeOsAbiSupport | 1 | Baseline. |
| TrustAllX509TrustManager | 3 | Baseline: dependency-internal noise; evidence below. |
| ObsoleteSdkInt | 6 | Baseline. |
| AutoboxingStateCreation | 13 | Baseline. |
| UnusedResources | 2 | Baseline. |
| UsableSpace | 1 | Baseline suggestion. |
| IconLauncherShape | 5 | Baseline. |
| **Total** | **82** | **14 fixed; 68 baselined (54 generated + 14 justified exceptions).** |

The baseline retains the 54 generated entries and adds only the fourteen
justified exceptions documented below. Its per-ID counts are:

| Baseline ID | Count |
| --- | ---: |
| ApplySharedPref | 1 |
| AutoboxingStateCreation | 13 |
| ChromeOsAbiSupport | 1 |
| ExportedService | 1 |
| GradleDependency | 17 |
| IconLauncherShape | 5 |
| InlinedApi | 3 |
| ModifierParameter | 1 |
| ObsoleteSdkInt | 6 |
| OldTargetApi | 1 |
| PrivateApi | 1 |
| QueryPermissionsNeeded | 1 |
| StaticFieldLeak | 3 |
| TrustAllX509TrustManager | 3 |
| UnsafeDynamicallyLoadedCode | 1 |
| UnusedResources | 2 |
| UsableSpace | 1 |
| Recycle | 7 |
| **Total** | **68** |

The baseline contains no instances of the fixed IDs. The first table gives their
original report counts and dispositions.

## Justified exceptions and evidence

- `Recycle` (seven sites: `DiagnosticsDownloadsSave.kt`,
  `DownloadedModelLookup.kt` x2, `MemoryVectorStore.kt` x2,
  `SQLiteMemoryStore.kt` x2): false positives. Each flagged stream/cursor
  is already closed via `use {}` at the site (for example
  `resolver.openOutputStream(uri)... stream.use { it.write(payload) }`,
  `contentResolver.query(...)?.use { cursor -> ... }`,
  `db.rawQuery(...).use { ... }`); the detector does not track these
  shapes. Verified by reading every site; no code change was needed or
  made.
- `StaticFieldLeak` (`AndroidMemoryDream.kt`, `AndroidMemoryEmbeddings.kt`):
  each process-wide `Services` stores `context.applicationContext` in its `app`
  field. Neither retains an Activity or other shorter-lived Context.
- `StaticFieldLeak` (`BrowserWebView.kt`): the static holder points to the
  foreground `BrowserActivity`; `onStop()` clears it when it is the current
  instance, and `onStart()` installs the active instance.
- `ExportedService` (`ExternalAgentService`): exported intentionally for the
  `com.battlesbudz.jarvis.v2.actions.EXTERNAL_AGENT` bind route used by other
  on-device agents. Its Binder derives caller identity from
  `Binder.getCallingUid()` and each call is denied unless the caller has the
  app's explicit persisted grant. An Android manifest permission cannot encode
  this per-caller revocable grant contract without blocking the intended route.
- `PrivateApi` (`AppFunctionPlatform.kt`): API 35 has no public
  `AppFunctionManager` type available to compile against. The probe only uses
  `Class.forName` to report whether the framework class exists; it does not
  invoke hidden methods or use that class to grant capability.
- `QueryPermissionsNeeded` (`AppFunctionPlatform.kt`): the probe heuristically
  counts any installed service whose metadata key contains `appfunction`; it
  does not match a declared intent action. An intent query would narrow/change
  that heuristic, while complete package enumeration would require broad
  package visibility. The result is explicitly reported as heuristic and does
  not authorize AppFunction calls.
- `UnsafeDynamicallyLoadedCode` (`WhisperQnnRuntime.kt`): the four libraries
  are app-packaged vendor binaries extracted into `context.filesDir`, checked
  by fixed size and SHA-256 before loading. They are not downloaded or writable
  by another app. `System.loadLibrary` searches the APK native library path and
  cannot load these private extracted files, so replacing the absolute path
  would change the loaded library set.
- `TrustAllX509TrustManager` (three dependency locations): `rg -n
  "X509TrustManager|checkServerTrusted|checkClientTrusted" app/src` finds no
  app source usage. All three baseline locations point into the Gradle cache's
  `org.bouncycastle:bcpkix-jdk15to18:1.72` jar, so the findings are dependency
  internals rather than app trust code.
- `ApplySharedPref` (`ModelStore.kt:336`): the `commit()` result is checked with
  `.also { check(it) { ... } }`. Verification state must be durable before the
  install proceeds; switching to asynchronous `apply()` would weaken that
  persistence boundary.

## Baseline rule

**The baseline may only shrink.** Remove an entry when its finding is fixed.
Fix new findings; never add them to the baseline without a triage note in this
file. Lint now uses this baseline with `abortOnError = true` and retains the
existing release checks and report outputs.
