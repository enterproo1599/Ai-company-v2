# HERMES_INVENTORY.md

**Upstream Repository:** `https://github.com/NousResearch/hermes-agent`  
**Local Clone Path (Outside App Source Tree):** `/tmp/hermes-agent`  
**Pinned Commit:** `e84079c39520fd83a678a41cbeaab2c01dc4c114`

## 1. Line Counts by Language (Measured via `os.walk` across `/tmp/hermes-agent`)
- Python (`.py`): 3,382,212 lines (14,049 files)
- TypeScript (`.ts` / `.tsx`): 1,732,134 lines (7,644 files)
- Markdown (`.md`): 449,236 lines (1,559 files)
- YAML (`.yaml` / `.yml`): 207,399 lines (3,400+ files)
- JSON (`.json`): 163,607 lines (434 files)
- JavaScript (`.js`): 15,448 lines
- Shell / PowerShell (`.sh`, `.ps1`): 27,767 lines
- Nix (`.nix`): 6,247 lines
- TOML (`.toml`): 1,463 lines

## 2. Top-Level Directory & Key Module Inventory

| Folder / Module | Classification | Files | Lines (Text) | Entry Points & Key Symbols | External Deps / OS / Ports / Env |
| :--- | :--- | :---: | :---: | :--- | :--- |
| `(root)` (`run_agent.py`, `cli.py`, `hermes_state.py`, `hermes_constants.py`, `trajectory_compressor.py`) | Core Agent Loop & State | 79 | 34,507 | `AIAgent` (`run_agent.py`), `HermesCLI` (`cli.py`), SQLite FTS5 state (`hermes_state.py`), `get_hermes_home()` (`hermes_constants.py`) | Python >=3.11, `HERMES_HOME` (`~/.hermes`), `.env`, `config.yaml` |
| `agent/` | Core Agent Loop & Memory | 547 | 188,285 | `prompt_builder.py`, `memory_manager.py`, `memory_provider.py`, `context_compressor.py`, `skill_commands.py`, `subagents/spawn.py`, `activity_tracking.py` | In-process LLM adapters, prompt caching lifecycle, Honcho external optional |
| `tools/` | Tools & MCP | 291 | 90,549 | `registry.py` (`registry`), `toolsets.py`, `memory_tool_store.py`, `session_search_tool.py`, `skills_tool.py`, `skill_manager_tool.py`, `delegate_task_tool.py`, `terminal_tool.py`, `mcp/transport.py`, `mcp/handlers.py` | OkHttp equivalent: `httpx`, stdio subprocesses, Playwright/Chromium (`browser`), FFmpeg (`tts`/`vision`), `MCP` HTTP/SSE & stdio |
| `approval/` | Tools & Security | 43 | 11,087 | `approval.py`, `context.py`, `threat_patterns.py` (`first_threat_message`) | Prompt-injection & exfiltration regex scanning, command allowlists |
| `terminal_backends/` | Tools / Sandbox | 51 | 19,145 | `backends.py`, local/Docker/SSH/Modal/Daytona/Vercel Sandbox backends | Local shell, Docker daemon, SSH, cloud sandbox APIs (`TERMINAL_ENV`) |
| `skills/` | Skills (`agentskills.io`) | 308 | 63,147 | `skills/AGENTS.md`, `SKILL.md` manifests across `apple`, `devops`, `research`, `software-development`, `web`, etc. | YAML frontmatter + Markdown; optional CLI binaries per skill |
| `optional-skills/` | Skills (Extended) | 829 | 189,190 | Optional installable skill bundles | External tools depending on skill |
| `persistence/` | Memory & State | 183 | 58,066 | `persistence/conversation/search.py`, `sessions.py`, `messages.py`, `sqlite/` | SQLite + FTS5 (`state.db`), retention policies |
| `cron/` | Cron / Automations | 71 | 24,451 | `cron/scheduler.py` (`tick`), `cron/jobs.py`, `cron/scheduler_delivery.py` | File lock (`~/.hermes/cron/.tick.lock`), runs due prompts and delivers to gateway/target |
| `gateway/` | Messaging Gateway & API Server | 463 | 159,289 | `gateway/run.py`, `gateway/platforms/api_server.py` (`:8642/v1`), `access_policy_mixin.py`, `stream_consumer.py` | `aiohttp` (`localhost:8642`), Telegram/Discord/Slack/WhatsApp/Signal/Email platform tokens, `API_SERVER_KEY` |
| `acp_adapter/` | Bridge / Protocol | 22 | 6,959 | `acp_adapter/server.py`, `entry.py`, `permissions.py`, `tools.py` | `acp` Agent Client Protocol JSON-RPC over stdio/HTTP bridge |
| `providers/` & `plugins/model-providers/` | Providers | 4 + model-providers | 2,340 + plugins | `providers/base.py` (`ProviderProfile`), 35+ vendor dirs (`nous`, `xai`, `fireworks`, `deepinfra`, `novita`, `huggingface`, `minimax`, `kimi-coding`, `zai`, `nvidia`, `openrouter`, `anthropic`, etc.) | HTTPS inference endpoints, API keys / OAuth PKCE |
| `plugins/` | Plugins | 483 | 98,636 | `plugin_loader.py`, `kanban`, `memory`, `model-providers`, `platforms`, `context_engine` | Python entrypoints & plugin storage |
| `ui-tui/` & `tui_gateway/` & `web/` & `apps/` | UI (Desktop/Web/TUI) | 9,217 | 2,103,039 | Terminal UI, Electron desktop app, web dashboard, Fumadocs docs | Node.js / pnpm / React / TypeScript (excluded from Android APK) |
| `hermes_cli/` & `hermes_platform/` & `hermes_agent/` & `hermes_secret_port/` & `bots/` & `browser/` & `speech/` & `session_rules/` & `pm/` & `utils/` | CLI & Platform Runtime | 1,210 | 455,213 | CLI mixins, onboarding wizard, TTS/STT, browser supervisor | Python CLI, Termux APT support notes |
| `evals/`, `tests/`, `tests-js/`, `scripts/`, `docker/`, `nix/`, `locales/`, `website/`, `contributors/`, `assets/`, `plugin-catalog/` | Research, Tests, Packaging, Docs | 18,378 | 2,499,367 | `batch_runner.py`, `evals/`, `Dockerfile`, `flake.nix`, `locales/` | Excluded from mobile app runtime per integration rules |
