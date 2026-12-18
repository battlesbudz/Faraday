# Vendored droid-mcp modules

Upstream: https://github.com/stixez/droid-mcp (Apache-2.0, see LICENSE/NOTICE)
Vendored commit: 68ce8b88a914a0689d56988c08ebc9b7fd6c98f7 (main, version 0.19.0)
Vendored 2026-12-17 at Battles's direction: droid-mcp SDK modules as Faraday
recipe executor primitives, main/forefront screen first.

Modules vendored (src/main only; upstream tests/api baselines not vendored):
- droid-mcp-core — STRIPPED to tool types (McpTool, ToolResult, ToolImage,
  ToolParameter, OutputSchema, PermissionHelper, PermissionStatus, Version,
  support/ModuleSupport). Upstream protocol/transport (MCP over Ktor/Netty
  HTTP), registry, prompts/resources, audit and confirmer layers are NOT
  vendored: Faraday's local door is recipe-shaped (named recipe + typed
  inputs -> verified JSON), and generic tool exposure would bypass the
  recipe registry fences and class A/B/C gates.
- droid-mcp-accessibility, droid-mcp-flashlight, droid-mcp-settings,
  droid-mcp-playback, droid-mcp-clipboard, droid-mcp-alarms, droid-mcp-apps,
  droid-mcp-intent, droid-mcp-notification-listener — full src/main.

Adaptations (toolchain + permission trims only; tool logic unchanged):
- build.gradle.kts rewritten per module: AGP 8.7.3/Kotlin 2.3.21 (Faraday
  pins) instead of upstream AGP 9.5.3/Kotlin 2.5, compileSdk 35 instead of
  36, minSdk 30 instead of 28, Java 17, lint non-blocking, no Dokka/apiCheck/
  maven-publish. Dependencies pinned to versions Faraday already uses
  (coroutines 1.9.0, androidx.core 1.15.0).
- Manifest trims: alarms drops READ/WRITE_CALENDAR, settings drops
  wifi/bluetooth permissions, apps drops PACKAGE_USAGE_STATS, core drops
  INTERNET (no transport). Unexposed capabilities must not add permissions.
- Generic droid-mcp tools are never exposed to Gemma or the local door.
  Only Faraday's recipe executor calls these primitives, behind the
  registry schema/fences/classes/class-C approval gate.
- ToolParameter @Serializable annotation removed (no serialization runtime).
