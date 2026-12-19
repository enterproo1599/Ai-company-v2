# AI Company v6.0 (Android / Kotlin / Jetpack Compose)

A bilingual (**Arabic RTL / English LTR**) autonomous AI organization and agent cockpit running directly on Android with **BYOK** (Bring Your Own Key) providers, **KeyVault** encryption, **Room v6** persistence, optional **Termux / remote Docker** execution sidecars, **Hermes API Server** integration, **MCP** tools, and an optional **Telegram** inbound gateway.

## What's Inside (5-Tab Agent Cockpit)

1. **Agent (`الوكيل`)** — Chat-first workspace with `Solo` / `DM` / `Project` modes, `NATIVE` vs `HERMES` engine toggle, grouped `StepCard`s, LTR-forced `DiffViewer` inside RTL Arabic UI, live `TodoPanel`, 4-outcome `ApprovalSheet`, editable `PlanCard`, `ClarifyCard`, `ContextMeter`, `CostChip`, `RunTray`, `/slash` palette, and `@file` mentions.
2. **Work (`العمل`)** — Segmented view for **Projects**, **Meetings**, and **Files** with DAG scheduling, topological timeline, Kanban, approvals, and workspace file exports.
3. **Team (`الفريق`)** — Organization chart, department details, hiring, capability profiles, success metrics, and per-employee **"Trusted for Hermes"** switch.
4. **Library (`المكتبة`)** — Segmented view for **Knowledge** (RAG), **Learning Inbox** (LLM reflection proposals, diffs, rollback, "Forget X"), **Skills** (BM25 progressive disclosure, version history, curator), and **Files**.
5. **Runtime (`التشغيل`)** — Interactive **Termux Setup Wizard**, **Remote Runner** (HTTPS/LAN), **Hermes Servers**, **MCP Servers** (HTTP/SSE & stdio via sidecar), **Automations** (including natural-language cron preview), **Telegram Gateway**, **Terminal**, **Quality Lab** (24 eval scenarios), **Run Inspector**, and **Activity & Audit Log**.

Tap the top-right **Settings gear** on any tab to configure BYOK providers, API keys (stored in `KeyVault`), routing profiles, operational limits, biometric lock, language, and theme.

## Key Capabilities (v6.0)
- **ContextEngine v2:** Compacts at 55% of the model's context window (85% hard stop), preserves tool-call/result pairs, uses structured LLM summarization with `HeuristicCompactor` fallback.
- **PromptKernel & Prefix Caching:** Static-first 7-section prompt layout with Anthropic `cache_control` markers and token tracking.
- **Tool Reliability:** `ToolsetResolver` cap (<=24 tools/request + `tool.search`), strict-before-repair `ToolCallRepair`, independent `VerifierGate` (JSON/CSV/PDF/PNG/JPEG/URL/test command).
- **Execution & Safety:** `termux_agent_server.py` v6 (path-jailed `/fs/*`, `/exec`, `/jobs`, `/logs`, `/mcp/spawn` with `shell=False`), `RemoteSidecarBackend` HTTPS guard, workspace rewind (`git` or `.checkpoints/` snapshot fallback), trace redaction & rotation (keeps last 50 runs).
- **Inbound Gateways & Share-In:** Foreground-service Telegram long-polling (`getUpdates`, `timeout=25`, offset persisted in Room `telegram_state`, allowlist hard-deny, inline Approve/Deny buttons, 4,096-char splitting), MCP stdio bridge, Android `ACTION_SEND` / `ACTION_SEND_MULTIPLE` share-in, and natural-language schedule creation.

## Setup
- See **[docs/RUNTIME_SETUP_AR.md](docs/RUNTIME_SETUP_AR.md)** for the Arabic step-by-step setup guide (Termux, Remote Runner, Hermes Server, Telegram Bot).
- See **[docs/HOW_IT_WORKS.md](docs/HOW_IT_WORKS.md)** for the architectural breakdown.
- See **[docs/ACCEPTANCE_RESULTS.md](docs/ACCEPTANCE_RESULTS.md)** for the real-device acceptance checklist (`AC1–AC10`).

## Verification Commands
```bash
./gradlew :app:testDebugUnitTest --no-daemon
./gradlew :app:verifyCompliance -PrequireNoTodos=true --no-daemon
./gradlew :app:assembleRelease --no-daemon
```
