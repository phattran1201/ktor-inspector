# Ktor Inspector

[![CI](https://github.com/phattran1201/ktor-inspector/actions/workflows/ci.yml/badge.svg)](https://github.com/phattran1201/ktor-inspector/actions/workflows/ci.yml)
[![JitPack](https://jitpack.io/v/phattran1201/ktor-inspector.svg)](https://jitpack.io/#phattran1201/ktor-inspector)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

In-app HTTP inspector for Android apps on **Ktor** or **OkHttp**, with a **Jetpack Compose** UI.

- 📼 **Records every call** on the device: 24 h timeline, survives crashes and restarts
- 🔍 **DevTools-style screen**: Headers · Payload · Response (foldable JSON tree, search)
- 🪟 **Floating live log** over your app, with Issues and method filters, in-place clear, and bubble minimize
- 🔁 **Copy as cURL**, **send again**, share or upload to support
- 🔒 **Secrets masked before anything is written** (tokens, passwords, JWTs, auth headers)

> Using an AI coding agent? Point it at [`llms.txt`](llms.txt): setup, rules and API in one page.

## Install

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
  repositories { google(); mavenCentral(); maven("https://jitpack.io") }
}

// app/build.gradle.kts
dependencies { implementation("com.github.phattran1201:ktor-inspector:0.0.2") }
```

Requires minSdk 29, Kotlin 2.4, Compose BOM 2026.06+. Bring your own Ktor or OkHttp; the library pulls in neither.

## Quick start

**1. Create one instance** (app-wide singleton):

```kotlin
val inspector = KtorInspector.create(
  context,
  KtorInspectorConfig(
    clock = System::currentTimeMillis,
    credentialPaths = setOf("/auth/login", "/auth/refresh"), // their bodies hold tokens
  ),
)
```

**2. Hook your client:**

```kotlin
// Ktor: install last (after auth/retry plugins) so every real attempt is logged
httpClient.installKtorInspector(inspector, allowResend = { BuildConfig.DEBUG })

// OkHttp / Retrofit
OkHttpClient.Builder().addInterceptor(KtorInspectorInterceptor(inspector)).build()
```

**3. Show it** (last child of your root `Box`):

```kotlin
val requestLog = rememberKtorInspectorHostState()

Box(Modifier.fillMaxSize()) {
  AppContent(onOpenLog = { requestLog.open() })
  KtorInspectorHost(inspector, requestLog, enabled = BuildConfig.DEBUG)
}
```

`KtorInspectorHost` shows the full screen while open and the floating log after **Minimize**. Pass
`container = { onDismiss, content -> MyDialog(onDismiss) { content() } }` to wrap the screen in your own dialog.

## Configuration

| `KtorInspectorConfig` | Default | Use |
| --- | --- | --- |
| `clock` | — (required) | Epoch millis per call; pass a server-synced clock if device time is unreliable |
| `credentialPaths` | empty | URL parts of login/refresh calls; their bare `data` field is masked |
| `sensitiveHeaders` | `Authorization`, `Cookie`, `Set-Cookie`, `X-Api-Key` | Header values replaced by `***` |
| `sensitiveKeys` | built-in | Extra JSON keys to mask (pin, cvv…) |
| `retentionMillis` / `capacity` | 24 h / 10,000 calls | Timeline size |
| `maxBodyChars` / `maxStorageChars` | 200 K chars / 20 MB | Per body / all stored calls |
| `onError` | no-op | Storage failures (recording never fails the real call) |

## Security

| Masked before storage | Not masked |
| --- | --- |
| Sensitive headers · JSON keys containing `password`, `passcode`, `secret` or ending in `token`, `apikey` · JWTs anywhere · `token`/`password`/`secret` query params | Customer data (names, phones…): call `inspector.clear()` when the signed-in account changes |

- **Send again** repeats a real request (a POST can create data twice). It is off unless `allowResend` returns true,
  needs the Ktor adapter, and never resends a call with masked values.
- Show the UI only where it belongs (debug builds, support sessions): `enabled = …`.

## More

| Need | Use |
| --- | --- |
| Place screen and overlay yourself | `KtorInspectorScreen(inspector, focusId, onMinimize)` + `KtorInspectorFloatingOverlay(inspector, onOpen)` |
| Match your design system | `colors = KtorInspectorColors(…)`, `typography`, `formats = KtorInspectorFormats(time, dateTime)` |
| Upload to your log backend | `supportSender = KtorInspectorSupportSender { part -> … }`; mark the upload request with `attributes.put(KtorInspectorSkip, Unit)` |
| Keep every body for 30 min | `inspector.startDiagnostic()` / `stopDiagnostic()` |
| Another HTTP client | `inspector.record(HttpCapture(…))` |
| Tests and previews | `KtorInspector.inMemory()` |

## How it works

- **Storage:** plain files in `noBackupFilesDir/ktor-inspector`, no database and never in cloud backup.
- **What's kept:** every call's request; responses only for failures, the 3 calls before each failure, calls you open,
  and everything in diagnostic mode. Big JSON bodies are shrunk, not cut mid-structure.
- **Cost:** `record()` only queues; masking and writing happen off the main thread in batches.
- **R8:** no reflection; consumer rules included.

## Develop

```bash
./gradlew :ktor-inspector:testDebugUnitTest :ktor-inspector:lintDebug
```

See [AGENTS.md](AGENTS.md) for contribution rules and [CHANGELOG.md](CHANGELOG.md) for releases.

## License

[MIT](LICENSE) © 2026 phattran1201
