# APP_MAP.md — AI Company Codebase Map

Verified map of the existing Kotlin + Jetpack Compose + Room + WorkManager + OkHttp codebase (`com.example`).

## 1. Agent Turn Loop & Prompt Assembly
- **`domain/engine/AgentTurnLoop.kt`** (`executeTask`): Multi-step turn loop supporting native tool calling AND `StructuredToolCallParser` JSON fallback, budget caps (`KEY_PER_TASK_CAP_USD`, `KEY_PER_EMPLOYEE_CAP_USD`, `KEY_DAILY_SPEND_CAP_USD`), loop detection (`LOOP_REPEAT_THRESHOLD = 3`), history compaction (`compactHistoryInPlace`), and `UntrustedEnvelope` wrapping.
- **`domain/engine/PromptAssembler.kt`** (`PromptAssembler.assemble`, `UntrustedEnvelope.wrap`): Deterministic 8-section prompt builder (Handbook, Role Prompt, Top-5 Memories, Brief/Plan, Task/Criteria, Dependency Outputs, Allowed Tools, Mandatory 7-heading Output Template) with context-window-aware compaction.

## 2. Tool Layer
- **`domain/models/RolePromptTemplate.kt`** (`RoleToolCatalog`): Canonical tool IDs (`web.search`, `web.read`, `file.read`, `file.write`, `workspace.list`, `workspace.read`, `knowledge.search`, `calc.eval`, `calc.stats`, `media.video`, `org.propose_hire`, `project.change_request`).
- **`data/tools/RoleScopedToolExecutor.kt`** (`dispatchTool`): Enforces per-employee `allowedToolsJson`, executes real tools with 20s timeout and 15k char cap, delegates rich file generation (`PDF`, `DOCX`, `XLSX`, `PNG`, `ZIP`, `HTML`, `MD`, `CSV`) to `RichFileWriteHookImpl`.
- **`data/tools/WorkspaceManager.kt`, `FileReaders.kt`, `KnowledgeBaseManager.kt`, `WebAndCalcTools.kt`**: Versioned per-project file storage, binary/text parsers, Room FTS4 Knowledge Base search, resilient Web search + Jsoup reader, `exp4j` math.

## 3. Scheduler & Recovery
- **`domain/engine/DagScheduler.kt`** (`runProjectUntilSettled`): Resumable parallel DAG wave scheduler (`DEFAULT_CONCURRENT_TASKS = 4`) respecting `TaskDependencyEntity`, pause/stop flags, and 3-tier self-healing recovery (retry with feedback -> route/specialist failover -> dynamic sub-task split).
- **`domain/usecases/RiskBasedReviewEngine.kt` & `FinalDeliveryCoordinator.kt`**: Calibrated risk-based QA review and verified file delivery with SHA-256 checksums.

## 4. Learning System
- **`domain/engine/ContinuousLearningEngine.kt`**: Records `LearningTelemetryEventEntity` and derives `LearnedAdaptationRuleEntity` rules (`MODEL_ROUTE_BIAS`, `PROMPT_PATTERN`, `FAILURE_GUARDRAIL`, `USER_PREFERENCE`) after `MIN_OBSERVATION_THRESHOLD = 5` with 30-day exponential time decay (`DECAY_HALF_LIFE_DAYS`).

## 5. Providers & Routing
- **`domain/models/ProviderPresets.kt`**: 14 presets (`OpenRouter`, `Groq`, `DeepSeek`, `Mistral`, `Together`, `Ollama`, `LM Studio`, `Custom`, `OpenAI`, `Anthropic`, `Gemini`, `NVIDIA NIM Cloud`, `Self-Hosted NIM LAN`, `Video Endpoint`).
- **`domain/usecases/ProviderRouter.kt`, `FallbackLlmExecutor.kt`, `RoutingSlashCommandHandler.kt`**: Composite scoring router with `ProviderCircuitBreaker`, `ProviderRateLimiter`, routing profiles, instant live switching + undo, and `/model` / `/switch` slash commands.
- **`data/security/KeyVault.kt`**: Android Keystore AES/GCM + DataStore encrypted vault.

## 6. Background Execution & Activity
- **`service/ProjectExecutionWorker.kt` & `AiCompanyForegroundService.kt`**: `WorkManager` + Android 15 `dataSync` foreground service resumption.
- **`data/room/entity/StorageEntities.kt` (`AuditLogEntity`) & `ui/screens/AuditLogScreen.kt`**: Current audit log & token usage screen accessed via Settings (`AppDestination.AuditLog`).

## 7. Room Schema (Version 3 — `data/room/AppDatabase.kt`)
- 23 entities + 2 FTS4 virtual tables (`employee_memories_fts`, `knowledge_chunks_fts`), migrated via `MIGRATION_1_2` and `MIGRATION_2_3` (`AppDatabaseMigrations.kt`).
- Wired via Koin in `di/AppModules.kt`.
