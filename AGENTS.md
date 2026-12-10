# AGENTS.md — working on Ktor Inspector

Using the library in an app? Read [llms.txt](llms.txt) instead. This file is for changing the library itself.

## Layout

```text
ktor-inspector/src/main/kotlin/io/github/phattran1201/ktorinspector/
  *.kt          public core: KtorInspector, KtorInspectorConfig, HttpCapture, support upload
  internal/     storage, masking (Redactor), JSON shrinking — not public API
  ktor/         Ktor plugin (installKtorInspector, KtorInspectorSkip)
  okhttp/       OkHttp interceptor
  ui/           Compose UI: Screen, FloatingOverlay, Host, theme
```

## Verify

```bash
./gradlew :ktor-inspector:testDebugUnitTest :ktor-inspector:lintDebug
```

## Rules

- `explicitApi()` is on: every public symbol needs an explicit visibility; keep new helpers `internal`.
- Ktor and OkHttp are `compileOnly`; never make the core depend on either. Adapter code stays in `ktor/` and `okhttp/`.
- Recording must never fail or slow the real HTTP call: catch storage errors and report them through `config.onError`.
- Mask before storage. A new place that stores request/response data goes through `Redactor`.
- No token-shaped literals (JWTs, API keys) in source or tests; build test tokens at run time (see `KtorInspectorTest`).
- UI opens no Android window (`Dialog`, `Popup`); draw inside the caller's composition.
- Colors come from `KtorInspectorColors` (`inspectorColors`), never hard-coded in UI code.
- Public API or behavior change: update `README.md`, `llms.txt` and `CHANGELOG.md` together, and bump `version` in
  `ktor-inspector/build.gradle.kts`.
- Comments explain why, in 1–3 lines.
