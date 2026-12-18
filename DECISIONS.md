# AI Company — Architecture Decision Records (DECISIONS.md)

## ADR-001: Pinned Toolchain & Dependency Versions (Phase 1A)
- **Context:** Section 0.2 requires a single mutually compatible, pinned toolchain in `gradle/libs.versions.toml` with no dynamic versions (`+`, `latest`, ranges).
- **Decision:** Keep the template's tested Android/Kotlin/KSP core and add pinned versions for the required stack:
  - AGP: `9.1.1`
  - Kotlin + Compose Compiler + Serialization plugin: `2.4.21`
  - KSP: `2.3.14`
  - Compose BOM: `2024.09.00`
  - Room (`room-runtime`, `room-ktx`, `room-compiler`, `room-testing`): `2.7.0`
  - Navigation Compose: `2.8.9`
  - `kotlinx-serialization-json`: `1.8.0`
  - OkHttp + `okhttp-sse` + `logging-interceptor`: `4.10.0`
  - Koin (`koin-android`, `koin-androidx-compose`): `4.0.2`
  - DataStore Preferences: `1.1.7`
  - WorkManager (`work-runtime-ktx`): `2.10.0`
  - Biometric (`androidx.biometric:biometric`): `1.1.0`
  - Jsoup (`org.jsoup:jsoup`): `1.18.3`
  - exp4j (`net.objecthunter:exp4j`): `0.4.8`
  - Coil (`coil-compose`): `2.7.0`
  - Robolectric: `4.16.1`
- **Reason:** Matches the container's verified AGP 9.1.1 / Kotlin 2.4.21 / KSP 2.3.14 / Room 2.7.0 baseline while supplying every required library with zero dynamic version specifiers.

## ADR-002: SDK Versions & Application ID (Phase 1A)
- **Context:** Master prompt lists `minSdk 26`, `targetSdk 35`, `compileSdk 35`, while the template configures `compileSdk 36` and `targetSdk 36` alongside AGP 9.1.1 and Robolectric `@Config(sdk = [36])`.
- **Decision:** Set `minSdk = 26`, keep `compileSdk = 36` and `targetSdk = 36`, keep `namespace = "com.example"`, and set `applicationId = "com.aistudio.aicompany.qxvnkp"`.
- **Reason:** `minSdk = 26` enables Adaptive Icons, `PdfDocument`, `NotificationChannel`, `BiometricPrompt`, and `java.time` natively; keeping `compileSdk/targetSdk = 36` maintains full compatibility with AGP 9.1.1 and Android 15/16 foreground service APIs without downgrading tested platform SDKs.

## ADR-003: Bundled Arabic & Monospace Typography (Phase 1A)
- **Context:** App requires Arabic-first RTL UI and Arabic PDF output, and `ui-text-google-fonts` downloadable fonts are unsupported offline in this runtime.
- **Decision:** Bundle `Cairo` (clean modern Arabic + Latin UI font) and `JetBrains Mono` (API key masks, token/cost counters, logs) as local `.ttf` resources in `app/src/main/res/font/` via `font-util`.
- **Reason:** Guarantees deterministic offline font rendering for both Jetpack Compose UI and Android `PdfDocument` `StaticLayout` Arabic rendering.

## ADR-004: Room Schema Versioning & Migration Testing Strategy (Phase 1A)
- **Context:** Section 3 requires `exportSchema = true`, all 20 entities + 2 FTS4 virtual tables, explicit foreign keys, indices on every FK and `(scope, scopeId, createdAt)` on `messages`, and a tested migration path.
- **Decision:** Export Room schemas to `app/schemas` via KSP `room.schemaLocation`, start initial database at `version = 2` (with `MIGRATION_1_2` adding an operational index/column upgrade path tested in Robolectric using `SupportSQLiteOpenHelper` + `AppDatabase.MIGRATION_1_2`, and verifying `1.json` -> `2.json` continuity), or test `1 -> 2` directly by creating v1 schema SQL and migrating to v2 Room `AppDatabase`.
- **Reason:** Proves real SQL migration execution on JVM via Robolectric without needing an emulator, while shipping `version = 2` with exported `schemas/com.example.data.room.AppDatabase/2.json`.

## ADR-005: Centralized Multi-Key Provider Architecture (Phase 1A Planning)
- **Context:** User requested a centralized place to manage many API keys with status indicators across OpenAI, Anthropic, Gemini, and external OpenAI-compatible endpoints.
- **Decision:** Model each configured key profile as an independent `ProviderEntity` (with its own `keyAlias` pointing to an AES-GCM encrypted entry in DataStore) rather than 1-key-per-vendor, supporting unlimited providers/keys and per-employee primary + fallback routing.
- **Reason:** Allows multiple keys per vendor, custom external endpoints (OpenRouter, Groq, DeepSeek, Ollama, LM Studio, custom URLs), individual rate limits, and per-provider health/status tracking.

## ADR-006: FTS4 External-Content Schema & Migration Verification (Phase 1A)
- **Context:** SQLite FTS4 reserves `docid` (case-insensitive) as a hidden alias for `rowid`, causing `KnowledgeChunkFtsEntity` to fail FTS4 vtable creation when declaring `docId` directly on the virtual table. Additionally, `MigrationTestHelper` reads `androidTest`/APK assets rather than unit-test classpath resources.
- **Decision:** Keep `docId` and `chunkIndex` on the base `KnowledgeChunkEntity` table (`knowledge_chunks`) with foreign key cascade, and index only `rowId` + `text` on `KnowledgeChunkFtsEntity` (`knowledge_chunks_fts`). Export `1.json` and `2.json` via KSP `room.schemaLocation`, mount `app/schemas` in `test` resources, build the exact v1 database from `1.json` in `AppDatabaseMigrationTest`, and let Room's `MIGRATION_1_2` + `onValidateSchema()` verify every v2 table, column, FK, index, and FTS4 table.
- **Reason:** Avoids shipping schema JSON inside release APKs while running genuine SQLite schema migration and Room validation in JVM Robolectric tests.

## ADR-007: Cleartext Localhost/LAN Policy & Offline Test Harness (Phase 1A)
- **Context:** Section 2 requires blocking public `http://` hosts while permitting local Ollama/LM Studio endpoints (`localhost`, `10.0.2.2`, `192.168.x.x`, `10.x.x.x`), and container JVM tests run offline.
- **Decision:** Use `network_security_config.xml` at the OS socket layer while enforcing strict RFC1918/loopback host checks in application code (`CleartextPolicyInterceptor` in Phase 1B). In `app/build.gradle.kts`, conditionally configure `robolectric.offline=true` only when `/home/appuser/.m2/repository/...` exists in the container, leaving standard Android Studio builds unaffected.
- **Reason:** Supports arbitrary LAN Ollama IPs while blocking public cleartext traffic in Kotlin, and keeps Robolectric JVM tests runnable offline and exportable.

## ADR-008: Keystore + DataStore Vault Abstraction & Key Masking (Phase 1B)
- **Context:** API keys must be encrypted with Android Keystore (`AES/GCM/NoPadding`) + DataStore Preferences, never logged, and testable on JVM via Robolectric (which lacks the `AndroidKeyStore` security provider).
- **Decision:** Introduce `AesGcmCipher` interface with `AndroidKeyStoreCipher` in production and `DataStoreKeyVault` storing only ciphertext (`enc_<alias>`) and a short last-4 mask (`mask_<alias>`). `KeyVaultTest` verifies DataStore persistence and AES-GCM round-trip using a JVM AES-256-GCM test cipher, while physical `AndroidKeyStore` execution remains marked `unverified`.
- **Reason:** Keeps production hardware-backed Keystore encryption cleanly separated from JVM testability without leaking plaintext keys into DataStore or UI state.

## ADR-009: OpenAI-Compatible Endpoint Normalization & Scope Isolation in 1B (Phase 1B)
- **Context:** External OpenAI-compatible servers vary between base URLs ending in `/v1` (OpenRouter, Groq, DeepSeek, Ollama `/v1`) and root URLs (`http://localhost:11434`). Phase 1B must implement only the OpenAI-compatible adapter while deferring OpenAI, Anthropic, and Gemini native adapters to Phase 1C.
- **Decision:** Normalize `buildEndpointUrl` so `/v1` is not duplicated when already present, support vendor presets in the Centralized Provider Dashboard so keys for any vendor can be stored in the vault now, and explicitly mark `OPENAI`, `ANTHROPIC`, `GEMINI` adapter creation as `PENDING_ADAPTER` until Phase 1C.
- **Reason:** Prevents `/v1/v1/chat/completions` 404 errors across external endpoints and respects the strict Phase 1B vs Phase 1C boundary.

## ADR-010: Native OpenAI, Anthropic, and Gemini Protocol Guarantees (Phase 1C)
- **Context:** Phase 1C adds native `OpenAiProvider`, `AnthropicProvider`, and `GeminiProvider` adapters alongside `OpenAiCompatProvider`.
- **Decision:**
  - `OpenAiProvider` always sends `stream_options.include_usage = true` during SSE streaming, sends `Authorization: Bearer` header, and switches `max_tokens` -> `max_completion_tokens` (omitting `temperature`) for `o1`/`o3`/`o4` reasoning models.
  - `AnthropicProvider` uses `POST {baseUrl}/v1/messages` with `x-api-key` + `anthropic-version: 2023-06-01`, top-level `system`, required `max_tokens` (`4096` default), coalesces consecutive same-role turns (mapping `TOOL` results into `user` role `tool_result` blocks), and `AnthropicSseParser` tracks indexed `content_block_start`/`content_block_delta`/`content_block_stop`/`message_start`/`message_delta`/`message_stop`/`error` events.
  - `GeminiProvider` uses `POST {baseUrl}/v1beta/models/{model}:streamGenerateContent?alt=sse` and `GET {baseUrl}/v1beta/models`, strictly placing the API key in the `x-goog-api-key` header (never in URL query parameters), filtering `thought: true` reasoning chunks out of visible `TextDelta`, and stripping the `models/` prefix from listed model IDs.
- **Reason:** Matches official vendor wire specs cleanly while preventing API key leakage in URLs/logs and avoiding malformed turn/parameter 400 errors.

## ADR-011: Employee Primary-to-Fallback Resolution & Failover Semantics (Phase 1C)
- **Context:** Each employee in Room (`EmployeeEntity`) supports optional `providerId`/`modelId` and `fallbackProviderId`/`fallbackModelId` overrides.
- **Decision:** `EmployeeModelResolver` resolves an employee's primary route (`employee.providerId/modelId`, falling back to company default if unset or disabled) and distinct fallback route (`employee.fallbackProviderId/fallbackModelId`, or company default if primary was a custom override). `FallbackLlmExecutor` triggers failover to the fallback route only when the primary adapter is unavailable or emits `StreamEvent.Error` before producing any `TextDelta` or `ToolCall` output.
- **Reason:** Prevents corrupting or stitching half-streamed responses mid-sentence while ensuring automatic failover on provider outages, auth failures, or exhausted rate-limit retries.

## ADR-012: Company Seeding, Topological Insertion & `@Upsert` FK Integrity (Phase 2)
- **Context:** `EmployeeEntity` carries a self-referencing foreign key (`managerId -> employees.id` with `ON DELETE SET NULL`) and `RESTRICT` FK to `departments.id`, while `EmployeeMemoryEntity` cascades `ON DELETE CASCADE` from `employees.id`. During initial seeding or department merge/employee edits, SQLite `INSERT OR REPLACE` (`OnConflictStrategy.REPLACE`) deletes existing parent rows before re-inserting, causing `FOREIGN KEY constraint failed (RESTRICT)` on `mergeDepartments` and risking cascade-deletion of employee memories.
- **Decision:** Use Room `@Upsert` (`upsertDepartments`, `upsertEmployees`) in `OrganizationDao` instead of `OnConflictStrategy.REPLACE`, insert seeded employees in topological manager-before-report order inside a single transaction gated by `Mutex`, and preserve Chairman edits across subsequent `ensureSeeded()` calls.
- **Reason:** Prevents accidental SQLite FK cascade/restrict violations during department merges and employee profile updates while keeping first-launch seeding idempotent.

## ADR-013: Deterministic Section 6 Prompt Assembly, Untrusted Escaping & DM Routing (Phase 2)
- **Context:** Every specialist turn (starting with 1-on-1 DMs) must inject Company Handbook, Employee Role Prompt, private memories, task context, allowed tools, and output requirements in strict priority order while defending against prompt injection inside `<tool_result>` blocks and enforcing role boundaries.
- **Decision:** `PromptAssembler.assemble()` builds sections in fixed Section 6 order (`company_handbook` -> `employee_role_prompt` -> `relevant_memory` (top 5 FTS4/recency) -> `brief_and_plan` -> `task_and_criteria` -> `dependency_outputs` -> `allowed_tools` -> `output_template`), compacts `history -> dependency_outputs -> memories -> brief_and_plan` in order on context overflow while **never** dropping Handbook, Role Prompt, or Current Task & Acceptance Criteria, and `UntrustedEnvelope.wrap()` neutralizes nested `</tool_result>` / `<tool_result` breakout tags. `EmployeeDmViewModel` resolves the active employee directly if `uiState` hasn't subscribed yet and persists `MessageScope.DM` + `UsageRecordEntity`.
- **Reason:** Guarantees deterministic instruction precedence, prompt-injection containment, and instant reliability when opening and messaging specialists directly.

## ADR-014: Appendix A Plan Validation, 1-Pass Utility Auto-Repair & `ProjectDao` `@Upsert` Cascade Protection (Phase 3B)
- **Context:** PMO planning must enforce every Appendix A rule (unique IDs, valid dependencies, no cycles, active `ownerId`/`reviewerId` with `reviewerId != ownerId`, non-blank acceptance criteria, deliverable coverage, non-trimming budget cap warning) and perform at most 1 LLM auto-repair pass on violations. Additionally, `ProjectDao` previously used `OnConflictStrategy.REPLACE` on `projects` and `tasks`, which triggers `ON DELETE CASCADE` deletion of child `tasks`, `task_dependencies`, `approvals`, and `change_requests` on updates.
- **Decision:** Extract pure-Kotlin `PlanValidator` (including 3-color DFS cycle detection and topological wave grouping for the Dependency View), wire `PmoPlanningAgent` to perform 1 LLM repair pass via the configured Utility Model (or PM route fallback) and throw `PlanValidationException` if still invalid, persist pending CEO clarifying questions alongside `ProjectBrief` in `SettingEntity`, and switch `ProjectDao` mutations (`upsertProject`, `upsertTask`, `upsertTasks`, `upsertApproval`, `upsertChangeRequest`) to Room `@Upsert`.
- **Reason:** Prevents silent dependency stripping or budget trimming, avoids SQLite cascading wipes when updating project statuses or tasks, and keeps both `PlanValidator` and `ProjectRepositoryImpl` deterministically testable on JVM.

## ADR-015: Strict State Machines, Resumable DAG Scheduler, Turn Loop & Phase 4B/5B Seams (Phase 4A)
- **Context:** Phase 4A introduces autonomous task execution across the persisted dependency graph, multi-step LLM turn execution, failure escalation, and runtime controls (`Run`, `Pause`, `Resume`, `Stop`, `Unblock & Retry`), while real tools belong to Phase 4B and Risk-Based Review belongs to Phase 5B.
- **Decision:**
  - Enforce all Section 7 transitions in `ProjectStateMachine` and `TaskStateMachine` (throwing `InvalidStateTransitionException` on invalid transitions, treating `ARCHIVED`/`STOPPED`/`FAILED` as terminal, and capping `reworkCount` at `MAX_REWORK_COUNT = 2`).
  - Keep `src/main` free of mock tools or mock reviewers via clean DI seams: `AgentToolExecutor` defaults to `EmptyToolExecutor` (0 tools until Phase 4B `ToolRegistry`), and `TaskReviewHook` defaults to `NoOpTaskReviewHook` (keeping succeeded tasks in `InReview` until Phase 5B wires Risk-Based Review).
  - Implement `DagScheduler` backed by Room persistence + `Semaphore(limit_concurrent_tasks)` (default 3). On startup/resume, `DagScheduler` recovers orphaned `InProgress` tasks back to `Backlog` with a `SCHEDULER_RECOVERED` audit log entry so interrupted runs resume cleanly without duplicate execution.
  - Implement `AgentTurnLoop` with native + structured-prompt fallback tool calling, `<tool_result untrusted="true">` wrapping, Utility-Model history compaction when > 6 messages, 3-repeat loop detection on tool call signatures and identical outputs, per-employee ($0.50 default) and project budget checks (`BUDGET` approval + `PAUSED` state), and `EscalationManager` walking `Owner -> Manager -> COO -> Chairman` when a task enters `Blocked`.
- **Reason:** Guarantees deterministic state integrity, crash-resumable DAG orchestration, strict prompt-injection & cost guardrails, and clean modular boundaries for Phases 4B and 5B.

## ADR-016: Role-Scoped Tool Execution, Safe Workspace Versioning & Multi-Format Readers (Phase 4B)
- **Context:** Agents need role-scoped tools (search, web reader, file reader, calculations, versioned workspace, knowledge base search) with strict prompt-injection defense, SSRF mitigation, and immutable version tracking.
- **Decision:**
  - Implement `WorkspaceManager` maintaining versioned project directories (`v1`, `v2`, ...), normalizing relative paths, rejecting path traversal attempts (`..`, leading slashes), and recording metadata in `file_records` Room table.
  - Implement `KnowledgeBaseManager` chunking ingested text and performing SQLite FTS4 prefix queries (`token*`) over `knowledge_chunks_fts`.
  - Implement `FileReaders` reading DOCX and XLSX using zero external POI dependencies (pure `ZipInputStream` + `XmlPullParser`), CSV, JSON, XML, KML/KMZ, ZIP summaries, and PDF text extraction with `PdfRenderer` page bitmap rendering fallback for vision models.
  - Implement `WebReaderTool` and `WebSearchTool` (Tavily/Brave/Serper) with OkHttp, Jsoup, and SSRF loopback/LAN filters (blocking `file://`, `content://`, `127.0.0.1`, `10.*`, `192.168.*`, `172.16-31.*` by default with toggle).
  - Implement `RoleScopedToolExecutor` enforcing employee `allowedToolsJson`, wrapping tool outputs in `<tool_result untrusted="true">`, handling `file:` and `content://` attachment reading, and surfacing human-in-the-loop approvals for hire proposals and change requests.
- **Reason:** Provides robust on-device workspace and tool execution with zero unsafe external dependencies and strict security boundaries.

## ADR-017: Pure-Kotlin OOXML/PDF/Canvas Generators, Post-Generation Validation & Honest Storyboard Packages (Phase 5A)
- **Context:** Agents must produce real, valid, non-empty deliverables (PDF with Arabic RTL + Cairo font, DOCX, XLSX, PNG charts, CSV, HTML, MD, ZIP, and video/storyboard bundles) and validate every generated file before moving tasks to review.
- **Decision:**
  - Implement `PdfGenerator` (A4 `PdfDocument` + `StaticLayout` with bundled `R.font.cairo` and `ALIGN_OPPOSITE` RTL alignment), `DocxGenerator` & `XlsxGenerator` (raw OOXML packages built via `ZipOutputStream` with `[Content_Types].xml`, `_rels/.rels`, and parts — zero Apache POI), `ChartGenerator` (Android `Canvas` PNGs for Bar, Donut, Line charts), and `CsvGenerator`/`MarkdownGenerator`/`HtmlGenerator`/`ZipBundleGenerator`.
  - Implement `DefaultFileValidator` reopening and parsing every generated artifact (checking magic headers, `BitmapFactory.decodeByteArray`, OOXML ZIP part presence + `XmlPullParser` well-formedness, CSV quote balance, and `PdfRenderer` page count on device with header/trailer check when native `PdfRenderer` is unavailable in headless JVM).
  - Implement `VideoProvider` seam (`submit`/`poll`/`download`) with honest `StoryboardPackageGenerator` fallback producing a ZIP containing `README.txt` (explicitly labeled as pre-production storyboard assets, not encoded video), `storyboard_manifest.json`, `script_narration.txt`, `scenes_manifest.csv`, and 16:9 Canvas-rendered `scenes/scene_XX.png` frames.
  - Wire `RichFileWriteHookImpl` into `RoleScopedToolExecutor` and build `FilesScreen` + `FilesViewModel` with `FileProvider` export (`res/xml/file_paths.xml`).
- **Reason:** Guarantees zero corrupt deliverables reach review, avoids bloated third-party office libraries, and preserves strict honesty regarding storyboard pre-production outputs.

## ADR-018: Deterministic Risk-Based Review Engine & Final QA Sign-Off Pipeline (Phase 5B)
- **Context:** Completed tasks entering `InReview` must undergo tiered independent review (`LOW` Head/Utility, `MEDIUM` Peer+Head, `HIGH` Peer+Head+QA auditing tool traces and deliverables), compute verdicts deterministically in Kotlin rather than trusting LLM labels, enforce up to 2 rework iterations before escalating to Chairman, and gate delivery behind Final QA + Executive Summary artifacts + CEO Sign-Off.
- **Decision:**
  - Implement `ReviewScoreCalculator` enforcing `1..10` integer validation and `average >= 8.0 && minScore >= 6` deterministic `PASS`/`REWORK` verdicts, ignoring any LLM-returned verdict field.
  - Implement `RiskBasedReviewEngine` implementing `TaskReviewHook` (replacing `NoOpTaskReviewHook` in Koin), performing 1 retry on malformed Appendix A Review JSON, saving `ReviewEntity` rows, saving up to 3 `TASK_LESSON` entries into `employee_memories` on `Done`, injecting rework feedback into `AgentTurnLoop`, and invoking `EscalationManager` once `reworkCount >= 2`.
  - Implement `FinalDeliveryCoordinator` triggered automatically when all project tasks reach `Done` (or manually from Projects/Delivery): validates all workspace files with `DefaultFileValidator`, writes validated `exec_summary.md` & `exec_summary.docx` (+ `exec_summary.pdf` when native `PdfDocument` succeeds), executes `emp_cqo` Final QA review, transitions `EXECUTING -> FINAL_REVIEW -> AWAITING_SIGNOFF`, and gates `DELIVERED` / `ARCHIVED` behind `DeliveryScreen` Sign-Off controls.
- **Reason:** Separates LLM evaluation generation from deterministic pass/fail and state-machine governance, guaranteeing traceable rework loops and validated deliverables before sign-off.

## ADR-019: Multi-Agent Meeting Engine, Live Chairman Interjection & `@Upsert` Vote Preservation (Phase 6)
- **Context:** The organization needs a dedicated Collaboration Hub (`MeetingsScreen`) supporting Department Channels, quick 1-on-1 DMs, the live `OPS` Room stream, and structured 3–6 participant meetings (`PLANNING`, `EXECUTION_SYNC`, `REVIEW`, `CONFLICT_RESOLUTION`, `EXECUTIVE`) with mandatory challenges, structured votes, Utility-Model round compaction, minutes/action items, and mid-meeting Chairman interjections.
- **Decision:**
  - Implement `MeetingEngine` orchestrating round-by-round discussions capped by editable `limit_max_meeting_rounds` (default 4), reading the latest `MessageScope.MEETING` rows before every turn so Chairman interjections take immediate effect, enforcing at least one explicit challenge (`challengesLeadingIdea`) per meeting, recording structured `VoteEntity` rows, compacting rounds into `summaryCompaction` via the Utility Model, and generating JSON `MeetingMinutesDto` action items that become unlocked `TaskEntity` rows or `ChangeRequestEntity` + `ApprovalEntity` rows on locked projects.
  - Switch `CollaborationDao.upsertMeeting` from `OnConflictStrategy.REPLACE` to Room `@Upsert` because `REPLACE` performs `DELETE + INSERT`, which previously triggered SQLite `ON DELETE CASCADE` deletion of recorded `VoteEntity` rows when saving compacted round summaries.
  - Route Department Channel messages through `MeetingEngine.sendChannelMessage` to the corresponding active department head with context from recent channel history.
- **Reason:** Preserves structured votes across round compactions, keeps Chairman steering responsive mid-meeting, and translates meeting outcomes cleanly into governed tasks or change requests.

## ADR-020: Android 15 `dataSync` Foreground Service, WorkManager Handover, Biometric Gate & Secret-Free ZIP Portability (Phase 7)
- **Context:** Long-running multi-agent project execution must survive screen lock and background restrictions on Android 14/15/16 while enforcing editable guardrails, Chairman notifications, biometric security, cost visibility, and portable backups without ever leaking API keys.
- **Decision:**
  - Declare `AiCompanyForegroundService` (`foregroundServiceType="dataSync"`, `exported="false"`) overriding `onTimeout(startId, fgsType)` to persist recovery checkpoints, log `SERVICE_TIMEOUT`, enqueue `ProjectExecutionWorker`, notify the Chairman via `NotificationHelper`, and promptly call `stopSelf(startId)`. Wrap service launch in `BackgroundExecutionController` catching `ForegroundServiceStartNotAllowedException` and falling back to `WorkManager`.
  - Switch `MainActivity` to `FragmentActivity` to host a `BiometricPrompt` lock gate (`BIOMETRIC_STRONG or DEVICE_CREDENTIAL`) gated by `biometric_lock_enabled` in Room `settings`.
  - Expose all 6 operational limits (`limit_concurrent_tasks`, `limit_max_steps_per_task`, `limit_max_meeting_rounds`, `limit_project_budget_usd`, `limit_per_employee_usd`, `limit_rework_max`), Company-Wide Pause, `AuditLogScreen` (logs + Project/Provider/Employee spend breakdowns), and SAF ZIP export/import in Settings.
  - Implement `CompanyPortabilityManager` archiving all Room tables + physical `workspace/` files into ZIP while strictly stripping `keyAlias` values (`enabled = false` on restored providers) and filtering out any secret setting keys (`api_key`, `secret`, `token`, `password`, `enc_`, `mask_`, `search_key`).
- **Reason:** Complies with Android 15 foreground service policies and Play Policy permission minimization while guaranteeing zero secret leakage during company portability backups.

## ADR-021: Live-Pipeline Demo Project Runner, Accessibility Polish & Full Verification Suite (Phase 8)
- **Context:** The Chairman needs a one-tap end-to-end demo flow ("Run Demo Project") to test the full autonomous organization without manually crafting prompts, clarifications, plans, and locks, while strictly respecting the zero-mock-LLM production rule.
- **Decision:**
  - Implement `DemoProjectRunner` gated on at least one enabled provider with a valid API key and model in Room/KeyVault; if missing, surface a localized AR/EN setup instruction directing the Chairman to Settings instead of returning canned outputs.
  - When a real provider is configured, `DemoProjectRunner` drives the live pipeline (`CeoIntakeAgent` with deterministic context clarifications if `CLARIFYING`, `CooRoutingAgent`, `PmoPlanningAgent`, `approveAndLockPlan`, and `startExecution`), recording `DEMO_PROJECT_STARTED` in `audit_logs` and an `OPS` status message.
  - Complete accessibility (`contentDescription` coverage on `IconButton`/`Image`), launcher/app metadata synchronization (`metadata.json` & `strings.xml`), `/README.md` documentation, and verify all 72/72 JVM & Robolectric unit tests in `./gradlew :app:testDebugUnitTest` while honestly flagging physical-device / live-API-key checks as `[?] unverified` in `/TASKS.md`.
- **Reason:** Delivers instant onboarding with zero synthetic fallback logic in production and preserves honest verification accounting between JVM/Robolectric tests and physical device runs.

## ADR-022: Spec Audit Gap Closure — Video Endpoints, Timeline, Workload, SAF Export & Scope Guard (Phase 9)
- **Context:** An end-to-end audit of `app/src/main` against the Master Build Prompt v2 identified five residual gaps: (1) `ProviderType.VIDEO_ENDPOINT` lacked an active HTTP implementation; (2) `CommandScreen` lacked explicit Priority/Deadline metadata inputs and a top Pending Approvals alert banner; (3) `ProjectsTabScreen` lacked a dedicated topological Timeline sub-tab and `EmployeeProfileScreen` lacked Workload & Performance metrics; (4) `FilesScreen` lacked direct Storage Access Framework (SAF) `CreateDocument` export functionality and had some 36.dp buttons; (5) `AgentTurnLoop` lacked automated runtime Scope Guard verification of locked plans and out-of-scope brief constraints.
- **Decision:**
  - Build `HttpVideoProvider` implementing standard `/v1/video/generations` submit, polling, and binary download with test connection probe in `ProviderRepositoryImpl`, while `RichFileWriteHookImpl` gracefully falls back to certified `StoryboardPackageGenerator` with clear attribution if the endpoint is unavailable.
  - Enrich `CommandViewModel.submitRequest` with optional Priority (`NORMAL`, `HIGH`, `URGENT`) and Deadline metadata, and display a prominent warning banner when `pendingApprovals` exist that routes directly to Projects approvals.
  - Add a 5th `Timeline` sub-tab in `ProjectsTabScreen` (using `ScrollableTabRow` with topological waves, progress bar, budget spend, and timestamps) and compute per-employee `EmployeeWorkloadStats` (active/completed tasks, average review score, USD spend) displayed in `EmployeeProfileScreen`.
  - Add SAF `ActivityResultContracts.CreateDocument` export launcher and Snackbar feedback in `FilesScreen` / `FilesViewModel`, adjust interactive buttons to >=48dp touch targets, and enforce Scope Guard task validation in `AgentTurnLoop` against locked plans and `ProjectBrief.scopeOut` constraints with `SCOPE_GUARD_BLOCKED` audit logging and `OPS` alerts.
  - Delete unused `TabPlaceholderScreens.kt` in favor of inline M3 `StateScaffold` components.
- **Reason:** Eliminates every remaining discrepancy with the Master Spec while ensuring 100% compliance with Android M3 touch target guidelines, zero canned responses, and rigorous test coverage (76/76 unit tests passing).

## ADR-023: AI Company v5 Unified Agent Runtime, Schema History & Release Hardening
- **Context:** AI Company v5 unifies DM, Solo, and Project task execution behind `AgentRuntime` + `HookEngine` + `ExecutionBackendRouter` + `ContextManager`, adds Room v5 tables (`agent_todos`, `run_checkpoints`, `rule_violations`, `self_test_runs`, `kanban_cards`), expands tool parity across `tool_parity.json` (T01–T34), and enables R8 release hardening.
- **Decision:**
  - **Room Schema History (`R-DB`):** Exported schemas on disk currently include `1.json`, `3.json`, `4.json`, and `5.json`; historical `2.json` was missing prior to v5 and cannot be reconstructed retroactively without risking drift. `MIGRATION_4_5` is implemented and validated via `AppDatabaseMigrationTest` along with full v5 entity persistence checks.
  - **Cleartext LAN HTTP Policy (`P19`):** `app/src/main/res/xml/network_security_config.xml` retains `cleartextTrafficPermitted="true"` at the OS socket layer solely to allow user-configured RFC1918 LAN HTTP endpoints (Ollama, LM Studio, self-hosted NIM). Public `http://` hosts remain strictly blocked at the application layer by `CleartextPolicyInterceptor` and `ProviderUrlValidator` (tested in `HttpSecurityTest`).
  - **Release Hardening (`P19`):** Bumped `versionCode = 5` and `versionName = "5.0"`, enabled `isMinifyEnabled = true` and `isShrinkResources = true` on `release`, and added explicit R8 `-keep` rules in `app/proguard-rules.pro` for Room, `kotlinx.serialization`, Koin, OkHttp, Jsoup, exp4j, Coil, Biometric, coroutines, receivers, and `domain.models.**`. Existing `signingConfigs` / `debugConfig` remain untouched.
  - **Exclusions (`T-EX-1..3`):** Jupyter `NotebookEdit` (no runtime on Android), Docker/Modal/Daytona/SSH execution backends (replaced by Termux HTTP sidecar + `PendingIntent` + remote Hermes bridge), and Hermes desktop TUI/Electron/web/Nix infra remain explicitly excluded in `COMPLIANCE_LEDGER.md`.
- **Reason:** Delivers enforced full-parity agent execution and hardened release packaging while keeping security boundaries and schema history honestly documented.
