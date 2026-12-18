# AI Company

**AI Company** is a native Android (Kotlin + Jetpack Compose + Material 3) autonomous multi-department AI organization where you act as **Chairman of the Board**. Built Arabic-first with full runtime RTL/LTR switching (`AR` / `EN`) and Dark/Light theming, the app runs exclusively on your own BYOK (Bring Your Own Key) LLM providers encrypted on-device with Android Keystore + DataStore.

---

## Key Capabilities

- **Centralized Multi-Key Provider Vault (`Settings` + `Playground`)**
  - Configure unlimited keys across **OpenAI**, **Anthropic**, **Gemini**, and **OpenAI-compatible** endpoints (OpenRouter, Groq, DeepSeek, local Ollama/LM Studio over LAN).
  - Keys are encrypted with Android Keystore `AES/GCM/NoPadding` inside DataStore Preferences and masked in logs/UI (`cleartext` HTTP is strictly blocked for public hosts and permitted only for RFC1918/loopback local servers).
  - Per-provider health status (`Connected`, `Auth Error`, `Rate Limited`, `Disabled`), model discovery (`Fetch Models`), capability flags (`streaming`, `vision`, `toolCalling`, `jsonSchema`), default/utility model selection, and live SSE streaming **Playground** with image attachment support.

- **Pre-Seeded Multi-Department Organization (`Company`)**
  - **8 Departments** and **19 Specialists** (**8 Active** by default: CEO, COO, Chief of Staff, PMO Lead, Planner, Head of Research, Software Engineer, Chief Quality Officer; **11 Dormant** ready to activate: CFO, Legal, HR, Operations, UX, Video/Creative Director, Market Analyst, Fact Checker, Infra, Scope Guard, etc.).
  - Interactive Org Chart, Department details, Specialist profiles with Appendix B 8-section role prompts, per-employee **Primary + Fallback** model routing, private `employee_memories` (FTS4), hiring/firing/moving/merging departments, Company Handbook editor, and 1-on-1 in-character **DM Chat**.

- **Command Desk, Intake, Routing & DAG Execution (`Command` + `Projects`)**
  - Submit executive briefs via text, Android `SpeechRecognizer` voice input, or SAF document picker attachments (`Command`) with priority selection (`NORMAL`, `HIGH`, `URGENT`), target deadlines, and pending approvals warning banner.
  - **CEO Intake Agent** extracts structured `ProjectBrief` JSON with up to 3 clarifying questions -> **COO Routing Agent** maps active departments & leads -> **PMO Planning Agent** constructs a DAG plan validated against Appendix A (cycle detection, `reviewerId != ownerId`, deliverables coverage, 1 Utility-Model auto-repair pass).
  - **Plan Review, Lock, Kanban, Timeline & Change Requests:** Edit/reorder/reassign tasks pre-lock, view topological dependency waves, dedicated **Timeline** sub-tab tracking milestone progress and budget ratios, lock the plan, track Kanban columns (`Backlog`, `InProgress`, `InReview`, `Rework`, `Done`, `Blocked`), and govern post-lock Change Requests.
  - **Resumable DAG Scheduler & Turn Loop:** Concurrent execution (`Semaphore`), crash/process-death recovery of orphaned `InProgress` tasks, native + structured-fallback tool calling, automated **Scope Guard** locked-plan and brief out-of-scope constraint checking, 3-repeat loop detection, Utility-Model history compaction, per-employee & project budget caps, and `Owner -> Manager -> COO -> Chairman` failure escalations.
  - **"Run End-to-End Demo Project"** button in Command executes the live pipeline from Intake to Sign-Off using your configured BYOK provider.

- **Role-Scoped Tools, Knowledge Base & Verified Deliverables (`Files`)**
  - Web Search (**Tavily**, **Brave**, **Serper**), Jsoup Web Reader with SSRF loopback/LAN filtering, pure-Kotlin DOCX/XLSX/CSV/JSON/XML/KML/ZIP/PDF readers, `exp4j` math & grouping helpers, SQLite FTS4 company **Knowledge Base**, and immutable versioned project workspaces (`v1`, `v2`, ...).
  - Real artifact generators (**PDF** via Android `PdfDocument` + bundled `Cairo` Arabic RTL font, **DOCX**, **XLSX**, **PNG** bar/donut/line charts, **CSV**, **HTML**, **Markdown**, **ZIP**, live **Video Endpoint** generation via `HttpVideoProvider`, and certified pre-production **Storyboard Packages**) verified post-write by `DefaultFileValidator`, plus preview, SAF `CreateDocument` export, and `FileProvider` sharing.

- **Risk-Based Reviews & Final QA Sign-Off (`Delivery` & `Company`)**
  - `LOW` (Head/Utility), `MEDIUM` (Peer + Head), and `HIGH` (Peer + Head + CQO QA auditing tool traces & workspace files) review tiers with deterministic Kotlin scoring (`avg >= 8.0 && min >= 6`), max 2 rework cycles, lesson saving to `employee_memories`, and **Final QA + Executive Summary + Chairman Sign-Off**.
  - **Workload & Performance Dashboard:** Specialist profiles showcase real-time active tasks, completed tasks, average review scores, and total token spend.

- **Collaboration Hub (`Meetings`)**
  - Structured multi-agent **Meetings** (`PLANNING`, `EXECUTION_SYNC`, `REVIEW`, `CONFLICT_RESOLUTION`, `EXECUTIVE`) with mandatory challenge enforcement, `VoteEntity` structured votes, Utility-Model round compaction, JSON minutes converted to Tasks or Change Requests, and live mid-meeting **Chairman Interjections**.
  - **Department Channels**, quick 1-on-1 DMs, and live **Operations Room (`OPS`)** escalation/alert stream.

- **Android 15 Background Execution, Guardrails, Security & Portability**
  - `AiCompanyForegroundService` (`foregroundServiceType="dataSync"`) implementing Android 15 `onTimeout(startId, fgsType)` recovery checkpoints + `ForegroundServiceStartNotAllowedException` fallback to `WorkManager` (`ProjectExecutionWorker`).
  - `NotificationHelper` channels (`approvals`, `execution`, `alerts`) with API 33+ runtime `POST_NOTIFICATIONS` permission flow.
  - Editable operational limits (`limit_concurrent_tasks`, `limit_max_steps_per_task`, `limit_max_meeting_rounds`, `limit_project_budget_usd`, `limit_per_employee_usd`, `limit_rework_max`), Company-Wide Pause, **BiometricPrompt** lock gate, **Audit Log & Cost Dashboard**, and **Portable ZIP Export/Import** that strictly excludes all API keys and secrets.

---

## Tech Stack & Architecture

- **Language & UI:** Kotlin, Jetpack Compose, Material 3, Type-Safe Navigation Compose (`@Serializable` routes), Koin DI.
- **Persistence:** Room (`version = 2`, 20+ entities + 2 FTS4 virtual tables, exported schemas in `app/schemas`), Android Keystore + DataStore Preferences.
- **Networking & Background:** OkHttp (`okhttp-sse`), Kotlinx Serialization, Coroutines/Flow, WorkManager, AndroidX Biometric.
- **Documentation:** See `/PLANNING.md`, `/TASKS.md`, and `/DECISIONS.md` (`ADR-001` through `ADR-021`).

---

## Setup & Running

1. Open the project in **Android Studio** (or build via Gradle CLI with JDK 17+ and Android SDK 36).
2. Run the full JVM + Robolectric unit test suite:
   ```bash
   ./gradlew :app:testDebugUnitTest
   ```
3. Build a debug APK:
   ```bash
   ./gradlew assembleDebug
   ```
4. **Automated GitHub Actions CI/CD:**
   - A GitHub Actions workflow (`.github/workflows/android.yml`) is included.
   - Whenever code is pushed to GitHub (`main`/`master`), it automatically runs all tests, compiles the project, and uploads `AI-Company-debug-apk` under GitHub Actions Artifacts for direct download.
5. Launch the app on an emulator or Android device (`minSdk 26`, `targetSdk 36`):
   - Open **Settings -> Add Provider / Key**, add an OpenAI, Anthropic, Gemini, or local Ollama/OpenAI-compatible key, fetch/add a model, and set your **Default** & **Utility** models.
   - Optionally configure a **Tavily / Brave / Serper** key in Settings for live web search tools.
   - Return to **Command** and submit a request or tap **Run End-to-End Demo Project**.
