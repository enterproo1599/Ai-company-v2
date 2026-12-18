# INTEGRATION_PLAN.md — AI Company v3 × Hermes Agent

**Status:** Approved by Chairman (`Proceed` + user requirements on Termux access, full Kotlin port, Live Operations tab, and Hermes as every employee's Brain)  
**Pinned Hermes Commit:** `e84079c39520fd83a678a41cbeaab2c01dc4c114`

## 1. One-Page Executive Summary
- **Chosen Architecture:** Full native Kotlin port inside **AI Company** (so every employee thinks, remembers, learns skills, searches past sessions, delegates parallel subtasks, calls MCP cloud tools, and runs scheduled automations directly on the phone with zero mandatory external server), combined with:
  1. **SAF Phone Folder Mounts (`OpenDocumentTree`):** Safe, Play-compliant access to user-authorized phone directories (`device.list_dir`, `device.read_file`, `device.write_file`).
  2. **Termux Integration (`RUN_COMMAND` + Loopback HTTP/ACP Bridge):** Connects to Termux on the same device (or remote Hermes server) to run commands and access Termux tools—controllable from Settings with explicit allowlist & Chairman approval gates.
  3. **Optional Telegram Gateway Bridge:** Delivers scheduled reports and accepts commands exclusively from paired/allowlisted Telegram user IDs with tokens stored in `KeyVault`.
  4. **Hermes Brain Integration:** Wired directly into `PromptAssembler`, `AgentTurnLoop`, `DagScheduler`, and `ContinuousLearningEngine` for **every employee**.
  5. **Dedicated Live Operations Tab (`Operations`):** Top-level NavigationBar / NavigationRail tab showing real-time Hermes-style activity: active agent turns, streaming thoughts/steps, tool calls, injected skills, memory updates, delegation waves, MCP/Termux calls, and inline approvals.

## 2. Exact Additions Required
- **Gradle / Dependencies:** No bloated native Python/Node runtimes needed; relies on existing `OkHttp`, `okhttp-sse`, `Room`, `WorkManager`, `Kotlinx Serialization`, `Koin`, `Jsoup`, `exp4j`, and `Compose Material3` (`libs.versions.toml` + `app/build.gradle.kts`). APK size impact stays under ~1–2 MB; `minSdk = 26` preserved.
- **Manifest & Permissions:** Add `<uses-permission android:name="com.termux.permission.RUN_COMMAND" />` + `<queries><package android:name="com.termux" /></queries>` so AI Company can detect Termux and dispatch `com.termux.RUN_COMMAND` when enabled by the user. Add `BootCompletedReceiver` (`RECEIVE_BOOT_COMPLETED`) to re-verify WorkManager automations after reboot. Keep zero broad storage permissions (use SAF `OpenDocumentTree`).
- **Room Migration (`v3 -> v4`):**
  - `skills` (`SkillEntity`): `id`, `name`, `description`, `category`, `tagsJson`, `version`, `markdownBody`, `originTaskId`, `usageCount`, `successCount`, `enabled`, `trusted`, `updatedAt`.
  - `automations` (`AutomationEntity`) & `automation_runs` (`AutomationRunEntity`): scheduled prompts, interval/cron-like cadence, delivery mode (`NOTIFICATION`, `FILE`, `TELEGRAM`, `BRIDGE`), budget cap, last/next run timestamps, run history.
  - `mcp_servers` (`McpServerEntity`): HTTP/SSE server URL, headers/auth alias in `KeyVault`, discovered tools JSON cache, enabled flag, status.
  - `session_messages_fts` (`SessionMessageFtsEntity`, FTS4 over `messages` + project summary index): fast full-text recall across prior projects and conversations.
  - `mounted_folders` (`MountedFolderEntity`): SAF persisted tree URIs & display labels for phone file access.
  - `operation_events` (`OperationEventEntity`): structured live telemetry feed backing the **Operations** tab (`TURN`, `TOOL`, `SKILL`, `MEMORY`, `DELEGATION`, `MCP`, `AUTOMATION`, `TERMUX`, `APPROVAL`) mirrored into `AuditLogEntity`.
- **Settings Keys & Screens:**
  - New Top-Level Tab: `AppDestination.Operations` (Live Operations Console).
  - New Sub-screens / Tabs: `AppDestination.Skills` (SKILL.md manager + import/export), `AppDestination.Automations` (scheduled tasks + run history).
  - Settings Sections: `Hermes Brain` toggles (Skills auto-create/use, Memory nudges, Session Search), `Cloud MCP Servers`, `Phone Folders (SAF)`, `Termux & Remote Bridge` (off-safe or approval-gated, allowlist, Termux command template), `Telegram Bridge` (bot token in `KeyVault`, paired chat allowlist).
- **Tests:** Unit & Robolectric tests covering Room v3->v4 migration, tool approvals & threat scanning, `SKILL.md` creation & reuse + Activity logging, FTS session search with summary, WorkManager automation persistence & reboot reschedule, parallel delegation timing test, Cloud MCP HTTP/SSE mock-server roundtrip, Termux/Bridge request & failure handling, and full `assembleDebug` + `assembleRelease`.

## 3. Excluded Scope
- Training/RL runners (`batch_runner.py`, `evals/`), Nix/Docker packaging (`nix/`, `docker/`), Desktop Electron/Web/TUI frontends (`apps/`, `web/`, `ui-tui/`), static translations (`locales/`), website, and contributor lists.

## 4. Risks & Controls
- **Prompt Injection via Skills / MCP / Web / Bridge:** Every external payload wrapped in `UntrustedEnvelope`; `ThreatScanner` (ported from `approval/threat_patterns.py`) rejects malicious skill/memory writes before prompt injection.
- **Uncontrolled Termux / Device File Modification:** Controlled by Settings master switch + command/path allowlist + mandatory Chairman `ApprovalEntity` gate + complete `OperationEventEntity` / `AuditLogEntity` logging.
- **Secrets Leakage:** All MCP auth tokens, Termux bridge keys, and Telegram bot tokens stored strictly in `KeyVault` (Android Keystore AES-GCM); redacted from logs and excluded from standard backups.
