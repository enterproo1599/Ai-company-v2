# PROGRESS.md — AI Company v6.0 (Final — Regenerated from COMPLIANCE_LEDGER.md)

- **Milestone:** v6.0 Release Complete — **Phases A–J Implemented & JVM/Robolectric Verified** (`versionCode = 6`, `versionName = "6.0"`)
- **Verified Test Run:** `./gradlew :app:testDebugUnitTest --no-daemon` → **72 suites, 224 tests, 0 failures, 0 errors, 0 skipped**
- **Compliance Gate:** `./gradlew :app:verifyCompliance -PrequireNoTodos=true --no-daemon` (zero `TODO` rows, zero prose `DONE` rows, zero skips, zero missing `tool_parity.json` tools)
- **Ledger Summary (v6.0):**
  - **Root Causes (`RC1–RC15`):** 14 `DONE` (`RC1–RC8`, `RC10–RC15`), 1 `PARTIAL` (`RC9` — live BYOK eval baseline pending device/API key).
  - **Phase A (`A1, A1b, A2, A3, A4`):** 3 `DONE` (`A1`, `A3`, `A4`), 2 `PARTIAL` (`A1b` hardware tools, `A2` live BYOK baseline pending key).
  - **Phase B (`B1–B6`):** 6/6 `DONE`.
  - **Phase C (`C1–C5`):** 5/5 `DONE`.
  - **Phase D (`D1–D6`):** 6/6 `DONE`.
  - **Phase E (`E1–E6`):** 6/6 `DONE`.
  - **Phase F (`F0–F4`):** 5/5 `DONE`.
  - **Phase G (`G1–G6`):** 6/6 `DONE`.
  - **Phase H (`H1–H3`):** 3/3 `DONE`.
  - **Phase I (`I1–I4`):** 4/4 `DONE` (Telegram long-poll + `telegram_state` offset + inline approvals + 4,096-char splitting, MCP stdio sidecar bridge w/ `shell=False` + allowlist + tier-1 first-use gate, Android `ACTION_SEND`/`ACTION_SEND_MULTIPLE` share-in, NL cron schedule parser & confirmation UI).
  - **Phase J (`J1–J4`):** 4/4 `DONE` (Security Review Checklist `ADR-029`, `TraceRecorder` 50-run rotation, `SecretCanaryTest`/`UrlGuardTest`/`ReleaseSmokeTest`, `versionCode=6`/`6.0`, R8 keep rules, `README.md`, `docs/RUNTIME_SETUP_AR.md`, `docs/ACCEPTANCE_RESULTS.md`).
  - **Real-Device Acceptance (`AC1–AC10`):** Honestly tracked as `PARTIAL` in `COMPLIANCE_LEDGER.md` and `NOT RUN` in `docs/ACCEPTANCE_RESULTS.md` (requires physical Android device + live BYOK keys/servers).
  - **Exclusions:** `EX-NOTEBOOK`, `EX-CONTAINERS`, `EX-DESKTOP` remain `EXCLUDED`.
