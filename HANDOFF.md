# HANDOFF.md — AI Company v6.0 (Final Release Handoff)

## Status
**All AI Company v6 roadmap phases (A through J) are complete and verified on JVM/Robolectric.**
- Version: `versionCode = 6`, `versionName = "6.0"` (`app/build.gradle.kts`, `signingConfigs` untouched)
- Test Suite: `./gradlew :app:testDebugUnitTest --no-daemon` → **72 suites, 224 tests, 0 failures, 0 errors, 0 skipped**
- Compliance Gate: `./gradlew :app:verifyCompliance -PrequireNoTodos=true --no-daemon` (run at end of Session 6)

## What Was Delivered in Session 6 (Phases I & J)
- **I1 (Telegram Inbound Gateway):** `TelegramGatewayClient` (long-poll `timeout=25`, offset persisted in Room `telegram_state`, 4,096-char message splitting, `sendDocument`, inline `Approve`/`Deny` keyboard callbacks), `TelegramInboundCoordinator` (`/status`, `/stop`, `/projects`, free text → Solo run, 1 active run per chat, allowlist hard-deny, approval callback wired to `HookEngine`), foreground-service loop in `AiCompanyForegroundService`.
- **I2 (MCP Stdio Bridge):** `POST /mcp/spawn`, `GET /mcp`, `POST /mcp/<id>/rpc`, `DELETE /mcp/<id>` in `termux_agent_server.py` (`shell=False`, per-process RPC lock, process-group cleanup); `McpToolRegistryAdapter` (`STDIO_SIDECAR`, per-server tool allowlist, tier-1 default, first-use approval gating); `app/src/test/resources/mcp_echo_server.py` test fixture.
- **I3 (Android Share-In):** `ACTION_SEND` & `ACTION_SEND_MULTIPLE` intent filters in `AndroidManifest.xml`, `ShareIntentParser` (`ContentResolver` only, zero broad storage perms, sanitized filenames, 20 MB cap), wired in `MainActivity.onCreate` / `onNewIntent`.
- **I4 (Natural-Language Schedules):** `NlScheduleParser` (utility/triage LLM JSON + 5-field cron validator + deterministic offline fallback), preview/confirm UI in `AutomationsScreen` / `AutomationsViewModel`, explicit `IN_APP` target in `AutomationScheduler`.
- **J1–J4 (Hardening, Performance, Tests & Docs):**
  - Security Review Checklist recorded in `DECISIONS.md` (`ADR-029`).
  - `TraceRecorder.rotateTraces(keepLast = 50)`.
  - `RuntimeSetupViewModel.rotateSidecarToken()` & `AuditLogViewModel.exportAuditLogText()`.
  - `SecretCanaryTest`, `UrlGuardTest`, `ReleaseSmokeTest`, `TelegramInboundGatewayTest`, `McpStdioSidecarTest`, `ShareIntentAndNlScheduleTest`.
  - Updated `README.md`, `docs/HOW_IT_WORKS.md` (Sections 10–11), `docs/RUNTIME_SETUP_AR.md`, `docs/ACCEPTANCE_RESULTS.md`, `PROGRESS.md`, `COMPLIANCE_LEDGER.md`, `DECISIONS.md`.

## Remaining Manual Verification (Physical Device Only)
Because this environment has no physical Android device/ADB or live BYOK API keys, complete `docs/ACCEPTANCE_RESULTS.md` (`AC1–AC10`) on a real device following `docs/RUNTIME_SETUP_AR.md` before public distribution.
