# How It Works — AI Company v6 (Phases A–G)

Concise architectural overview of the subsystems verified across Sessions 1 through 4.

## 1. Verification & Measurement (Phase A)
- **`verifyCompliance` v2 (`app/build.gradle.kts`):** Depends on `testDebugUnitTest`, parses `app/build/test-results/testDebugUnitTest/TEST-*.xml`, requires every `DONE` row in `COMPLIANCE_LEDGER.md` to cite exact passing `Class#method` names and command `→` result evidence, rejects `@Ignore`/`Assume.assume` skips in `app/src/test`, and cross-checks `tool_parity.json` active tools against `app/src/main/java`. Supports `-PledgerFile=...` and `-PrequireNoTodos=true`.
- **`@Covers` & `ToolCoverageTest`:** Validates active parity tools in `src/main/java`, registered schemas, and `@Covers` test annotations.
- **`TraceRecorder` (`domain/engine/TraceRecorder.kt`):** Appends secret-redacted (`HookEngine.redactSecrets`) JSONL step records (including `role="aux"` for compaction/reflection LLM calls) and exports sanitized debug bundles.
- **`EvalRunner` & `ModelReliabilityStore` (`domain/eval/`):** Runs 24 deterministic JSON scenarios (`assets/evals/01..24.json`) through `AgentRuntime`, tracks tool reliability & structured-fallback preference, and persists to Room v6 (`eval_runs`, `model_reliability`) alongside JSONL backup.
- **`RunInspectorScreen` & `QualityLabScreen`:** Standalone Compose M3 inspection & evaluation screens (navigation routing wired in Phase H).

## 2. PromptKernel & Prefix Caching (Phase B1–B2)
- **`PromptKernel` (`domain/engine/PromptKernel.kt`):** 7-section static-first layout (`POLICY`, `ROLE`, `RULES`, `SKILL INDEX`, `MEMORY SNAPSHOT`, `RUNTIME FACTS`, `TASK` plus optional `RECALL`). Static sections contain zero timestamps.
- **Anthropic Prompt Caching (`AnthropicProvider.kt`, `AnthropicSseParser.kt`):** Sets `cache_control: {"type":"ephemeral"}` when the static prefix or combined tool schema length reaches `4,096` chars and records `cacheReadTokens`/`cacheWriteTokens`.

## 3. Toolsets, Repair, Loop Guards & Verifier Gate (Phase B3–B6)
- **`ToolsetResolver`:** 11 tool groups, `<=18` core tools, `<=24` max tools per request, deterministic alphabetical order, and `tool.search` dynamic unlock.
- **`ToolCallRepair` & `StructuredToolCallParser`:** Strict-before-repair JSON fixer, scalar coercion, alias normalization, unknown-tool hints, and `ERROR:/HINT:` error formatting.
- **`HookEngine` & `VerifierGate`:** Soft loop (3x) and stall (6-step) `WARN` nudges; independent file/JSON/CSV/PDF/OOXML/URL/test-command verification inside the Stop gate.

## 4. ContextEngine v2 (Phase C)
- **`ContextManager` (`domain/engine/ContextManager.kt`) & `HeuristicCompactor`:**
  - Triggers at **55%** of the model's real context window (`85%` hard-stop threshold; unknown windows fall back to `32,000` with a UI warning flag).
  - Order of compaction: (1) prunes tool results older than the last 8 messages to `[tool_name args → status, N lines, saved to <path>]` + first/last 10 lines; (2) summarizes the middle region iteratively using the utility/main model (`maxTokens = 1,500`, `temperature = 0.0`, 6 required structured headings, `20s` timeout); (3) preserves system prompt + pinned context + last 8 messages verbatim; (4) `safeSplitIndex` guarantees a `ToolCall` is never separated from its `ToolResult`; (5) appends `"Context was compacted. Re-read any file you need before editing it."`.
  - Failures/timeouts or Low-cost mode fall back cleanly to `HeuristicCompactor` and insert a `compaction_fallback` `WARN` violation.
- **User Controls & Cutoff Recovery:** `/compress` and `/usage` in `UnifiedSlashCommandRegistry`, `ContextMeterRing` composable (`<55%` green, `55–85%` amber, `>85%` red), and partial tool-call discard on `finish_reason=length` prompting chunked `file.write(append=true)`.

## 5. Room v6 & Hermes Learning Loop (Phase D)
- **Single Atomic Room v6 Migration (`MIGRATION_5_6` + `6.json`):** Adds `learning_events`, `skill_versions`, `skill_stats`, `nudge_state`, `session_fts` (`@Fts4`), `eval_runs`, `model_reliability`, `runtime_facts`, `hermes_servers`, `telegram_state`, plus `engine`/`engineRef`/`hermesTrusted` on `employees` and `engine`/`tracePath`/`cacheReadTokens`/`cacheWriteTokens`/`compactions` on `run_checkpoints`.
- **`ReflectionService` (`domain/learning/`):** Triggers post-run (never blocking the user response) on `>=5` tool calls, error recovery, Chairman corrections (`CorrectionDetector`, AR/EN), explicit remember phrases, `>=2` compactions, or every 8th run via persisted `nudge_state`. Strictly validates returned JSON (`ThreatScanner`, secret regex, Jaccard `>=0.8` dedupe, `>=3` steps + verification line, no absolute workspace paths) and obeys `REVIEW` vs `AUTO_LOW_RISK` (daily cap `10`) plus Low-cost mode.
- **Progressive Disclosure Skills (`SkillManager` & `SkillCuratorWorker`):** BM25 index over name/description/tags + recency + success rate, strictly capped at `<=40` lines and `<=1,200` tokens. Adds `skill.view`, `skill.patch` (recording reversible `skill_versions` snapshots), `skill.create`, consecutive-failure warnings (`needsReview`), and weekly `SkillCuratorWorker` suggestions surfaced as `CURATOR` items in the Inbox.
- **Cross-Session Recall & Inbox (`HermesMemoryEngine`, `LearningInboxViewModel`, `LearningInboxScreen`):** Populates `session_fts`, caches focused `<=150`-word recall summaries, optionally injects a `RECALL` block at run start, and provides a full M3 Learning Inbox UI with diff previews, edit/accept/reject/rollback, mode toggles, and "Forget everything about X".

## 6. Runtime & Execution Reliability (Phase E)
- **Sidecar v6 (`assets/termux_agent_server.py`) & Remote Runner (`runner/Dockerfile`):**
  - Exposes `/health` (`os`, `node`, `git`, `pip`, `disk_free_mb`), Bearer-authenticated `/exec`, `/jobs` background jobs, `/logs?lines=N`, and path-jailed `/fs/ls`, `/fs/get`, `/fs/put` (canonical `realpath` confinement inside `WORKSPACE_ROOT`, rejecting symlink/traversal escapes and oversized transfers).
  - `RemoteSidecarBackend` enforces HTTPS on all public hosts via `ProviderUrlValidator`, allows `http://` only for loopback/RFC1918 LAN, supports optional resolved IP pinning, and uses `KeyVault` bearer tokens (`KEY_SIDECAR_TOKEN_ALIAS` / `KEY_REMOTE_TOKEN_ALIAS`).
- **Capability Probe & Tool Gating (`RuntimeManager`, `PromptKernel`, `ToolsetResolver`):**
  - `RuntimeManager.probe` executes a single environment probe (`uname`, `python3`, `node`, `git`, `pip`, `df`, DNS check), caches `RuntimeFacts` for 10 minutes, and persists them to Room (`runtime_facts`).
  - `ToolsetResolver` hides `code.run` when Python & Node are unavailable and hides `shell.start/read/kill` when background jobs are unsupported.
- **Interactive Setup Wizard (`TermuxSetupHelper`, `RuntimeSetupViewModel`, `RuntimeSetupScreen`):**
  - Inspects Termux / Termux:Boot / `RUN_COMMAND` / battery-optimization state, generates random `SecureRandom` tokens persisted in `KeyVault`, builds a single clipboard command installing `~/start_sidecar.sh` supervisor loop + `termux-wake-lock`, polls `/health` with live `/logs` tail, runs a 3-command smoke test, and displays honest capability disclosure when running on `internal_sandbox`.
- **Keepalive, Long-Run Survival & Rewind (`AgentRuntime`, `ResumeCoordinator`, `WorkspaceCheckpointManager`):**
  - Checks sidecar health before execution and every 60s mid-run; attempts 1 automatic `TermuxPendingIntentBackend` restart, then checkpoints & emits `AgentEvent.Paused(runtimeOffline = true)` + `notifyRuntimeOffline` notification, allowing Retry or `Continue without runtime`.
  - `AiCompanyForegroundService` attaches an ongoing `Stop` `PendingIntent` (`ACTION_STOP_COMPANY`). `ResumeCoordinator` marks stale `RUNNING` checkpoints as `INTERRUPTED` and surfaces them for one-tap resume alongside a one-time battery exemption prompt.
  - `WorkspaceCheckpointManager` creates git auto-commits when `git` exists or copy-on-write `.checkpoints/` snapshots otherwise, powers `workspace.rewind` (`T35`), and computes diffs/rollbacks on completed todo items and risky tool steps.

## 7. Real Hermes Connection (Phase F)
- **`HermesClient` & `HermesHttpClient` (`data/hermes/`):** Communicates with a Hermes Agent API server over `/v1/capabilities`, `/v1/runs`, SSE `/v1/runs/{id}/events` (with `Last-Event-ID` reconnection and EOF vs heartbeat-timeout differentiation), `/v1/runs/{id}/stop`, `/v1/runs/{id}/approval`, `/v1/jobs`, and OpenAI-compatible `/v1/chat/completions` streaming. Public URLs require HTTPS (`ProviderUrlValidator`), and bearer tokens are held strictly in `KeyVault`.
- **`HermesServerRegistry`, `HermesServersViewModel` & `HermesServersScreen`:** Stores configured Hermes servers in Room (`hermes_servers`), validates TLS, probes `/v1/capabilities` + smoke chat, flags servers outside the tested `0.2.0–1.99.99` range, and exposes masked token previews.
- **`AgentEngine`, `NativeEngine`, `HermesEngine` & `EngineCoordinator` (`domain/engine/`):** `NativeEngine` wraps `AgentRuntime` while `HermesEngine` translates Hermes REST/SSE streams via `HermesEventMapper` into identical `AgentEvent` updates (`ToolStarted`, `ToolFinished`, `NeedsApproval`, `Completed`, `Failed`), enforcing `employee.hermesTrusted == true` and stripping Android KeyVault secrets from outbound context.

## 8. Router v2, Sub-Agents, Workflows & Binary Verification (Phase G)
- **Router v2 (`RunRouter.routeV2`, `RoleCapabilityProfiles`):** Bypasses auxiliary LLM calls for slash commands and clear project keywords, invokes a cheap utility-model JSON classifier (`RouterTriageLlm`) only for ambiguous inputs (with normalized cache and Low-cost bypass), and selects employees via capability-profile matching (`EXECUTIVE`, `ANALYST`, `READ_ONLY_RESEARCH`, `ENGINEER`, `WRITER`).
- **Typed Isolated Sub-Agents (`SubAgentExecutor` & `DelegationToolExtension`):** Spawns child `AgentRuntime` instances with empty `initialHistory`, strict type toolset intersections (`Explore` read-only + 400-word limit, `Plan` read-only + `plan.propose`, `General` non-delegating), and clean final report aggregation.
- **Plan, Clarify, Step Budget & Steering (`AgentRuntime`, `RunSteeringController`):**
  - **Plan mode:** Strips mutating tools until Chairman approval, captures `plan.propose` into `AgentEvent.PlanProposed` + checkpoint, and resumes on the same `runId` with seeded `plan_1..plan_N` todos.
  - **Clarify policy (`ask_user`):** Caps clarifying questions at 1 per run with 2–4 options + a `default_option` (60s foreground patience; automatic default selection in background runs).
  - **Adaptive step budget & Steering:** Auto-extends the step limit by `+20` (from `40` up to hard cap `100`) when todos progressed within the last 10 steps; pauses cleanly when stalled. `RunSteeringController` queues live mid-run Chairman instructions (`steer`) injected before the next LLM step and handles cooperative `safeStop` checkpointing.
- **Binary Artifact Verification (`VerifierGate`):** Validates structural headers and payload integrity for PNG (`\u0089PNG` + positive IHDR dimensions), JPEG (`FFD8FF`…`FFD9`), and PDF (`%PDF-` + xref/trailer) alongside JSON, CSV, OOXML, URL, and test-command gates.

## 9. Agent Cockpit 5-Tab UI (Phase H)
- **Navigation Shell (`AiCompanyShell.kt`, `CockpitExtras`, `AppDestination.kt`):**
  - 5 primary tabs: **Agent** (`الوكيل`), **Work** (`العمل` — segmented Projects/Meetings/Files), **Team** (`الفريق`), **Library** (`المكتبة` — segmented Knowledge/Inbox/Files + quick curated memory), and **Runtime** (`التشغيل` — ordered cards for Execution, Hermes servers, MCP servers, Automations, Telegram, Terminal, Quality Lab, Activity & Audit Log).
  - Persistent Settings gear icon (`topbar_settings_button`) in the top bar on every top-level tab; `SettingsScreen` adds a grouped Agent Cockpit Controls summary card and navigates back cleanly.
  - Legacy routes (`Command`, `Projects`, `Meetings`, `Company`, `Files`, `Operations`) remain valid and redirect cleanly to their Cockpit hubs.
  - `CockpitExtras` bundles Phase H states and callbacks (`LearningInboxViewModel`, `RuntimeSetupViewModel`, `HermesServersViewModel`, `EmployeeDmViewModel` Cockpit actions, `CompanyViewModel.setHermesTrusted`) to keep `MainActivity.onCreate` compact and cleanly below JVM bytecode limits.
- **Chat-First Components (`ui/components/agent/`):**
  - `DiffAndCode.kt`: `LtrCodeBlock` and `DiffViewer` strictly forced to `LayoutDirection.Ltr` inside Arabic RTL UI, with horizontal scroll and line numbers.
  - `StepCards.kt`: `StepCard` (`THOUGHT`, `TOOL`, `READ_GROUP`) with expand/collapse, args, output capping (40/200 lines + offload reader), copy, diff toggle, Open in Terminal, and `groupConsecutiveReadOnlySteps`.
  - `WorkflowCards.kt`: `TodoPanel`, 4-outcome `ApprovalSheet` (`Once` / `This run` / `Always` / `Deny with reason` wired into `HookEngine`), editable `PlanCard`, `ClarifyCard`, `RuntimeOfflineCard`, and `ResumeCard`.
  - `MetersAndOverlays.kt`: `ContextMeter`, `CostChip` + `UsageDetailSheet`, `RunTray`, `SlashPalette`, `MentionPicker`, and `CockpitOnboardingCard`.
- **Profile & Cockpit Wiring:** `EmployeeProfileScreen` adds the Capability Profile card with `NATIVE`/`HERMES` engine badge, completion rate, allowed tool count, and persisted "Trusted for Hermes" switch (`CompanyViewModel.setHermesTrusted`). `RunInspectorScreen`, `QualityLabScreen`, `LearningInboxScreen`, `RuntimeSetupScreen`, `HermesServersScreen`, and the Activity bottom sheet are all wired into `AiCompanyShell`.

## 10. Inbound Gateways, Share-In & Natural-Language Schedules (Phase I)
- **Telegram Inbound Gateway (`TelegramGatewayClient`, `TelegramInboundCoordinator`, `AiCompanyForegroundService`):**
  - Runs foreground-service long-polling (`getUpdates`, `timeout = 25s`) when enabled, persisting offsets in Room `telegram_state` (`V6Dao.upsertTelegramState`).
  - Enforces strict paired-chat allowlist (unpaired senders & callbacks are hard-denied and logged).
  - Routes `/status`, `/stop`, `/projects`, and free text → Solo runs (rate-limited to 1 active run per chat), splits outbound replies at **4,096 chars**, sends generated workspace files via `sendDocument`, and sends inline `Approve` / `Deny` keyboard buttons wired directly to `HookEngine.approveForRun` / `HookEngine.recordUserDenial`.
- **MCP Stdio Bridge (`termux_agent_server.py`, `McpHttpClient`, `McpToolRegistryAdapter`):**
  - Sidecar exposes Bearer-authenticated `POST /mcp/spawn` (`subprocess.Popen(..., shell=False)`), `GET /mcp`, `POST /mcp/<id>/rpc`, and `DELETE /mcp/<id>` with process-group cleanup.
  - Registers tools as `mcp.<server>.<tool>` with per-server tool allowlist, per-tool risk tier (default tier `1`), and first-use approval gating (enabled by default for `STDIO_SIDECAR`).
- **Share-In (`ShareIntentParser`, `AndroidManifest.xml`, `MainActivity`):**
  - Declares `ACTION_SEND` (`text/*`, `image/*`, `application/pdf`, `*/*`) and `ACTION_SEND_MULTIPLE` filters on `MainActivity`.
  - Copies shared streams via `ContentResolver` (zero broad storage permissions, 20 MB cap, sanitized filenames) into `<workspace>/shared_in/` and opens a Solo run in `EmployeeDmViewModel`.
- **Natural-Language Schedules (`NlScheduleParser`, `AutomationsViewModel`, `AutomationsScreen`, `AutomationScheduler`):**
  - Converts natural-language requests into strictly validated 5-field cron JSON proposals (via the utility/triage LLM with deterministic offline fallback), shown for confirmation before scheduling with `IN_APP`, `NOTIFICATION`, or `TELEGRAM` delivery targets.

## 11. Security Hardening, Performance & Release Packaging (Phase J)
- **Security Controls:** Unified `ProviderUrlValidator` HTTPS/LAN guard enforced across `HermesHttpClient`, `RemoteSidecarBackend`, `McpHttpClient`, and `TelegramGatewayClient`; KeyVault token storage & `RuntimeSetupViewModel.rotateSidecarToken()`; secret-redacted `AuditLogViewModel.exportAuditLogText()`; `SecretCanaryTest` + `UrlGuardTest` automated regression guards.
- **Trace Rotation & DB Indices:** `TraceRecorder.rotateTraces(keepLast = 50)` deletes oldest `.runs/<runId>` directories beyond 50. Key Room indices are already present (`learning_events(status)`, `agent_todos(scopeKey)`, `session_fts` FTS4).
- **Release Config:** `versionCode = 6`, `versionName = "6.0"`, R8 `isMinifyEnabled = true` and `isShrinkResources = true` with explicit keep rules in `app/proguard-rules.pro` (`signingConfigs` untouched).

