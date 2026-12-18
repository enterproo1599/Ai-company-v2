# AI Company — Sub-Phase Task Checklist

Legend: `[ ]` pending | `[~]` in progress | `[x]` verified | `[?]` unverified

## PHASE 1A — Skeleton
- [x] Create `PLANNING.md`, `TASKS.md`, `DECISIONS.md`
- [x] Configure pinned toolchain in `gradle/libs.versions.toml` and `app/build.gradle.kts`
- [x] Set unique `applicationId`, app name, custom adaptive launcher icon, and bundled Cairo + JetBrains Mono fonts
- [x] Build Material 3 Dark/Light themes, AR/EN RTL runtime switching, and 6-tab navigation shell with Loading/Empty/Content/Error states (verified via `NavigationShellTest`)
- [x] Implement Room database with all 20 entities, 2 FTS4 tables, DAOs, schema export (`exportSchema = true`, `1.json` & `2.json`), and migration test (`AppDatabaseMigrationTest` passed)
- [?] Verify on physical/streaming emulator: live visual rendering, theme & language persistence across process kill/relaunch, and all tabs on device (`unverified` — no ADB/emulator access from agent container)

## PHASE 1B — Key Vault + First Provider
- [x] Keystore + DataStore encrypted key vault + DataStore/AES-GCM round-trip unit test (`KeyVaultTest` passed; hardware `AndroidKeyStore` on physical device marked `unverified` on JVM)
- [x] `LlmProvider` interface, unified models, OkHttp client with key redaction, retries, per-provider rate limiter (`HttpSecurityTest`, `OpenAiCompatProviderTest` passed)
- [x] OpenAI-compatible adapter + recorded-fixture SSE parser unit tests (`OpenAiCompatSseParserTest`, `OpenAiCompatProviderTest` passed)
- [x] Centralized Multi-Key Provider Dashboard (status indicators, add/edit/delete, test connection, model list + manual ID, capability flags, default & utility model)
- [x] Playground chat UI + ViewModel (streaming, stop button, token/cost counter, image attach, Room persistence)
- [?] Verify live streaming, mid-stream stop, real key connection, and no-key-in-logcat on real device/key (`unverified` — no live API key or ADB/emulator in container)

## PHASE 1C — Remaining Adapters
- [x] OpenAI, Anthropic, Gemini adapters + recorded-fixture SSE parser tests (`OpenAiProviderTest`, `AnthropicSseParserTest`, `AnthropicProviderTest`, `GeminiSseParserTest`, `GeminiProviderTest` passed)
- [x] Fallback model per employee configuration wiring (`OrganizationDao`, `EmployeeModelResolver`, `FallbackLlmExecutor`, `FallbackModelWiringTest` passed)
- [?] Verify live streaming, Fetch Models, and real fallback switch against live OpenAI/Anthropic/Gemini keys on device (`unverified` — no live API keys or ADB/emulator in container)

## PHASE 2 — Company Structure
- [x] Seed 8 departments & 19 specialists (8 ACTIVE, 11 DORMANT) with Appendix B 8-section role prompts + 10-section default Handbook (`CompanySeedAndOrgRepositoryTest` passed)
- [x] Org chart, department page, employee profile, full editor, hire/fire/move/merge, handbook editor (`CompanySeedAndOrgRepositoryTest`, `CompanyAndDmFlowTest` passed)
- [x] Prompt assembly engine (Section 6 order, token-budget compaction, no-tool fallback, `<tool_result untrusted="true">` escaping) + unit tests (`PromptAssemblerTest` passed)
- [x] 1-on-1 DM chat in character using updated employee model, Handbook + Role Prompt + Boundaries (`CompanyAndDmFlowTest` passed with mock OkHttp interceptor)
- [?] Verify live Department/Employee/OrgChart/Handbook dialogs and live LLM 1-on-1 DM streaming & boundary enforcement on streaming emulator/physical device (`unverified` — no live API key or ADB/emulator in container)

## PHASE 3A — Command, Brief, Routing
- [x] Command screen (text, voice `SpeechRecognizer`, attachments via File Picker) (`CommandScreen`, `CommandViewModel` wired & tested)
- [x] CEO intake agent (Brief schema + max 3 clarifying questions + automated readiness check) (`CeoIntakeAgent`, `IntakeAndRoutingAgentTest` passed)
- [x] COO routing agent (Routing schema against ACTIVE departments and specialists) (`CooRoutingAgent`, `IntakeAndRoutingAgentTest` passed)
- [?] Verify live voice recognition intent and document picker attachment on streaming emulator/physical device (`unverified` — no live hardware/ADB access in container)

## PHASE 3B — Plan, Approval, Board
- [x] PMO planning agent (Plan schema + Appendix A validation via `PlanValidator` + 1 LLM auto-repair pass using Utility Model/PM route) + cycle/validation unit tests (`PmoPlanningAgentTest` passed)
- [x] Plan review screen (`ProjectsTabScreen`, `PlanReviewViewModel`: edit, reorder, reassign, approve/reject, auto-approve toggle, cost estimate & budget overrun warning) (`PlanReviewAndBoardTest`, `PmoPlanningAgentTest` passed)
- [x] Lock plan, Kanban board (`Backlog`/`InProgress`/`InReview`/`Rework`/`Done`/`Blocked`), topological dependency view, Change Request flow + `@Upsert` FK cascade protection (`ProjectDao`, `ProjectRepositoryImpl`, `PlanReviewAndBoardTest`, `PmoPlanningAgentTest` passed)
- [?] Verify live PMO plan generation, auto-repair with real API keys, and interactive Plan Review / Kanban / Change Request gestures on streaming emulator/physical device (`unverified` — no live API keys or ADB/emulator in container)

## PHASE 4A — Scheduler & Turn Loop
- [x] Persisted, resumable DAG scheduler + concurrency limits + orphan recovery + unit tests (`StateMachineTest`, `DagSchedulerAndTurnLoopTest` passed)
- [x] Agent turn loop (native + structured-fallback tool calls, step limit, Utility-Model history compaction, 3-repeat loop detection, budget caps, untrusted tool envelopes) (`DagSchedulerAndTurnLoopTest` passed)
- [x] Failure handling & escalation (`Blocked` with reason, `Owner -> Manager -> COO -> Chairman` escalation chain, `OPS` feed + `ApprovalEntity`, UI `Unblock & Retry` + Run/Pause/Resume/Stop controls) (`DagSchedulerAndTurnLoopTest`, `PlanReviewAndBoardTest` passed)
- [?] Verify live multi-step DAG execution, pause/resume/stop, and unblock retry with real API keys on streaming emulator/physical device (`unverified` — no live API keys or ADB/emulator in container)

## PHASE 4B — Tools
- [x] Role-based registry (`RoleToolCatalog`), web search (`WebSearchTool` with Tavily/Brave/Serper), URL reader (`WebReaderTool` with Jsoup + SSRF loopback/LAN filters), file readers (`FileReaders`: DOCX/XLSX/CSV/JSON/XML/KML/ZIP/PDF), calculation helpers (`CalcTools`: exp4j/stats/groupSum/unit conversion), versioned workspace (`WorkspaceManager`), knowledge base FTS4 (`KnowledgeBaseManager` + `knowledge_chunks_fts`) (`ToolRegistryAndReadersTest` passed)
- [x] Task result screen (`TaskResultScreen`: output template, structured findings, verified source URLs, step-by-step tool trace, review verdicts, workspace file links)
- [?] Verify live Tavily/Brave/Serper API search, live external URL scraping, and live PDF rendering on physical device (`unverified` — requires live external network, keys, and display)

## PHASE 5A — Files & Media
- [x] Real generators (`PdfGenerator`, `DocxGenerator`, `XlsxGenerator`, `ChartGenerator`, `CsvGenerator`, `MarkdownGenerator`, `HtmlGenerator`, `ZipBundleGenerator`) + post-generation `DefaultFileValidator` + `RichFileWriteHookImpl` wired to `RoleScopedToolExecutor` (`FilesAndMediaGeneratorsTest` passed for DOCX, XLSX, PNG charts, CSV, HTML, MD, ZIP, and corrupted-file rejection)
- [x] Files screen (`FilesScreen`, `FilesViewModel`: project switcher, search, category chips, version history selector, preview dialog, `FileProvider` share intent)
- [x] `VideoProvider` interface & certified `StoryboardPackageGenerator` pre-production asset bundle (`FilesAndMediaGeneratorsTest` passed)
- [?] Verify `PdfGenerator` RTL Arabic `PdfDocument` rendering and opening generated files in external Android apps via Share Intent on physical device/streaming emulator (`unverified` — native `PdfDocument` handle is stubbed in headless Robolectric JVM and no ADB/emulator access in container)

## PHASE 5B — Review Chain & Delivery
- [x] Risk-based review chain (`LOW` Head/Utility, `MEDIUM` Peer+Head, `HIGH` Peer+Head+QA), deterministic Appendix A verdict (`avg >= 8 && min >= 6`), 1-retry JSON validation, rework loop (max 2), Chairman escalation, and lesson saving (`RiskBasedReviewEngine`, `ReviewChainAndDeliveryTest` passed)
- [x] Final QA review (`FinalDeliveryCoordinator`), Executive Summary generation (`exec_summary.md` & `exec_summary.docx`), CEO sign-off, budget overrun approval resume, and `DeliveryScreen` (`ReviewChainAndDeliveryTest` passed)
- [?] Verify live multi-tier LLM reviews, `PdfGenerator` Executive Summary rendering, and external Share Intent on physical device/streaming emulator (`unverified` — no live API keys or ADB/emulator in container)

## PHASE 6 — Collaboration & Meetings
- [x] Channels, DMs, Operations Room feed (`MeetingsScreen`, `MeetingsViewModel`, `CollaborationDao` `@Upsert` fix, `MeetingEngine.sendChannelMessage`)
- [x] Meeting engine (`MeetingEngine`: 5 meeting types, Utility-Model round compaction, mandatory challenge enforcement, `VoteEntity` structured votes, JSON minutes)
- [x] Action items to tasks/change requests, Chairman interjection, escalation notifications (`MeetingEngineTest` passed)
- [?] Verify live multi-agent meetings, channel responses, and Chairman interjections against live API keys on streaming emulator/physical device (`unverified` — no live API keys or ADB/emulator in container)

## PHASE 7 — Background Work, Limits & Portability
- [x] `dataSync` Foreground Service (`AiCompanyForegroundService` with Android 15 `onTimeout(startId, fgsType)` recovery) + `BackgroundExecutionController` `ForegroundServiceStartNotAllowedException` -> `ProjectExecutionWorker` WorkManager handover (`BackgroundLimitsAndPortabilityTest` passed)
- [x] Notifications (`NotificationHelper` `approvals`/`execution`/`alerts` channels wired to escalations, budget caps, Final QA, FGS timeout) + API 33+ runtime `POST_NOTIFICATIONS` permission flow in `SettingsSectionsPart2`
- [x] Limits enforcement (`CompanyLimitsConfig`: 6 editable thresholds), Company-Wide Pause/Resume (`AgentTurnLoop.KEY_COMPANY_PAUSED`), `AuditLogScreen` + Usage/Cost breakdown dashboards, and `BiometricPrompt` lock gate in `MainActivity` (`FragmentActivity`)
- [x] Portable ZIP export/import (`CompanyPortabilityManager`: Room state + `workspace/` files, strictly stripping API keys & secret settings; `BackgroundLimitsAndPortabilityTest` passed)
- [?] Verify live Android 15 `dataSync` OS timeout, live `POST_NOTIFICATIONS` shade, hardware `BiometricPrompt` UI, and SAF ZIP CreateDocument/OpenDocument pickers on physical device/streaming emulator (`unverified` — no ADB/emulator access in container)

## PHASE 8 — Hardening & Demo
- [x] "Run Demo Project" end-to-end flow (`DemoProjectRunner`, Command UI trigger `run_demo_project_btn`, zero mock responses, `DemoProjectRunnerTest` passed)
- [x] Error-handling, performance, memory, accessibility, RTL polish (`contentDescription` & `metadata.json`/`strings.xml` sync audit, error states across ViewModels)
- [x] Complete unit test suite (76/76 unit & Robolectric tests passing across Phases 1A–8 + Gaps via `./gradlew :app:testDebugUnitTest`)
- [x] `README.md`
- [?] Verify full live "Run Demo Project", hardware biometrics, notifications, native `PdfDocument` RTL rendering, and live external API keys on physical device / streaming emulator (`unverified` — no live API keys or ADB/emulator access in container)

## PHASE 9 — Spec Audit & Gap Closure
- [x] Wire `HttpVideoProvider` for `ProviderType.VIDEO_ENDPOINT` (submit, poll, download, test connection) + `RichFileWriteHookImpl` live video download or certified storyboard fallback (`GapCompletionTest` passed)
- [x] Add Command Desk priority selector chips (`NORMAL`, `HIGH`, `URGENT`), target deadline field, and pending approvals banner card routing directly to Projects approvals (`GapCompletionTest` passed)
- [x] Add Projects Timeline 5th sub-tab (`ScrollableTabRow` with topological waves, progress bar, budget usage, task timestamps) and Specialist Workload & Performance metrics (`activeTasks`, `completedTasks`, `avgReviewScore`, `totalSpendUsd`) (`GapCompletionTest` passed)
- [x] Add Files SAF `CreateDocument` export launcher + >=48dp touch targets on `FileCard` / preview dialog, and enforce Scope Guard locked-plan & out-of-scope brief constraint auditing in `AgentTurnLoop` (`GapCompletionTest` passed)
- [x] Remove unused `TabPlaceholderScreens.kt` fallback artifacts in favor of inline M3 scaffolds
- [?] Verify external video endpoint network latency, SAF document export file writing in Android Files app, and streaming video playback on physical device (`unverified` — requires live external video API key and hardware display)
