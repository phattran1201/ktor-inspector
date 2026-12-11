# Changelog

## 0.0.2

- `KtorInspectorFloatingOverlay`: added a Clear button with in-place confirmation in the floating header and settings.
- Bubble minimize (`KtorInspectorFloating.docked`): collapse the floating list into a round red bug bubble (tap to
  restore the list, drag anywhere); updated `KtorInspectorFloatingStyle.Bubble` to the same red bug icon with
  contrasting badge borders.
- Polished `FloatingSettings` (close icon button in header, `Hide` moved to quick actions).

## 0.0.1

First public release.

- `KtorInspectorHost` + `rememberKtorInspectorHostState()`: the screen and the floating log wired together in one call.

- `KtorInspector` recorder: one timeline row per call, full request kept, responses kept for failures and the calls
  just before them; files survive a crash.
- Ktor plugin (`installKtorInspector`) and OkHttp interceptor (`KtorInspectorInterceptor`).
- Credentials, JWTs and sensitive headers masked before anything is written.
- `KtorInspectorScreen`: DevTools-style list and detail (Headers, Payload, Preview, Response with a JSON tree), search,
  Issues and method filters, cURL, share, support report, send again.
- `KtorInspectorFloatingOverlay`: a floating live log (List or Bubble) with Issues and method filters, send again,
  resizable width and row count.
- `llms.txt` for AI coding agents (setup, rules, API) and `AGENTS.md` for contributors.
