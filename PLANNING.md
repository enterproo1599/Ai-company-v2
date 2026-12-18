# AI Company — Architecture & Planning Blueprint

## 1. Product Vision
**AI Company** is a native Android application (Kotlin + Jetpack Compose + Material 3) running a persistent, autonomous, multi-department AI organization powered strictly by the Chairman's (user's) own API keys (BYOK). It supports Arabic-first full RTL with runtime English switching, Dark/Light themes, and a Centralized Multi-Key Provider Dashboard supporting OpenAI, Anthropic, Google Gemini, and external OpenAI-compatible endpoints (OpenRouter, Groq, DeepSeek, Mistral, Together, Ollama, LM Studio, or any custom endpoint).

## 2. Package Layout (`com.example`)
- `ui`
  - `screens`: `CommandScreen`, `ProjectsScreen`, `CompanyScreen`, `MeetingsScreen`, `FilesScreen`, `SettingsScreen` (+ sub-screens / sheets in later phases)
  - `components`: reusable M3 cards, state wrappers (`Loading`, `Empty`, `Content`, `Error`), status badges
  - `theme`: `Color.kt`, `Type.kt` (Cairo + JetBrains Mono), `Theme.kt`
  - `navigation`: type-safe `@Serializable` destinations and adaptive `NavigationBar` / `NavigationRail`
- `domain`
  - `models`: domain models, enums, structured output contracts (Appendix A)
  - `usecases`: business use cases
  - `engine`: agent turn loop, context compaction, DAG scheduler, meeting engine
  - `statemachine`: deterministic Project and Task state machines
  - `repository`: domain repository interfaces
- `data`
  - `room`: `AppDatabase`, 20 entities, 2 FTS4 virtual tables, DAOs, type converters, migrations, `schemas/` export
  - `repositories`: Room + DataStore repository implementations
  - `providers`: `LlmProvider`, `OpenAiCompatProvider`, `OpenAiProvider`, `AnthropicProvider`, `GeminiProvider`, `VideoProvider`
  - `tools`: role-scoped tool registry, web search, URL reader, file readers, calculation helpers, workspace manager
  - `files`: PDF/DOCX/XLSX/CSV/MD/HTML/PNG/ZIP generators and post-generation validators
  - `security`: Android Keystore (`AES/GCM/NoPadding`) + DataStore key vault, HTTP redaction, cleartext policy
- `service`
  - `foregroundService`: `dataSync` foreground service (Android 15 `onTimeout` compliant)
  - `workers`: WorkManager resumption and background sync workers
  - `notifications`: channel setup and runtime permission helpers
- `di`: Koin modules (`databaseModule`, `securityModule`, `networkModule`, `repositoryModule`, `viewModelModule`)

## 3. Room Schema Summary (Version 1 -> 2 Migration Tested)
20 persistent entities + 2 FTS4 virtual tables with `exportSchema = true`, foreign keys, indexed FKs, and `(scope, scopeId, createdAt)` index on `messages`:
1. `providers` (`ProviderEntity`)
2. `model_infos` (`ModelInfoEntity`)
3. `departments` (`DepartmentEntity`)
4. `employees` (`EmployeeEntity`)
5. `employee_memories` (`EmployeeMemoryEntity`) + `employee_memories_fts` (`EmployeeMemoryFtsEntity`)
6. `projects` (`ProjectEntity`)
7. `tasks` (`TaskEntity`)
8. `task_dependencies` (`TaskDependencyEntity`)
9. `messages` (`MessageEntity`)
10. `meetings` (`MeetingEntity`)
11. `votes` (`VoteEntity`)
12. `reviews` (`ReviewEntity`)
13. `approvals` (`ApprovalEntity`)
14. `change_requests` (`ChangeRequestEntity`)
15. `attachments` (`AttachmentEntity`)
16. `file_records` (`FileRecordEntity`)
17. `knowledge_docs` (`KnowledgeDocEntity`) + `knowledge_chunks_fts` (`KnowledgeChunkFtsEntity`)
18. `audit_logs` (`AuditLogEntity`)
19. `usage_records` (`UsageRecordEntity`)
20. `settings` (`SettingEntity`)

## 4. Provider Contracts
- **Anthropic:** `POST {baseUrl}/v1/messages`, `x-api-key` + `anthropic-version`, `stream: true`, `GET /v1/models`
- **OpenAI:** `POST {baseUrl}/v1/chat/completions`, `Authorization: Bearer`, `stream: true`, `stream_options.include_usage = true`, `GET /v1/models`
- **Gemini:** `POST {baseUrl}/v1beta/models/{model}:streamGenerateContent?alt=sse`, `x-goog-api-key` header (never in URL), `GET /v1beta/models`
- **OpenAI-compatible:** OpenAI wire format with configurable `baseUrl`, missing-usage estimation (`estimated`), and structured-prompt fallback for non-tool-calling servers.

## 5. Non-Negotiable Constraints
- No mock LLM replies, simulated tool results, or dummy outputs in `src/main`.
- Honest verification reporting: anything not executed on a live device/key is marked `unverified`.
- API keys encrypted in Keystore + DataStore only; never logged, never stored in Room, never exported.
- Cleartext `http://` restricted strictly to loopback/private LAN hosts with visible UI warning.
- Untrusted `<tool_result>` envelope enforced across all external data.
