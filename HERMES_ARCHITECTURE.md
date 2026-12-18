# HERMES_ARCHITECTURE.md

**Pinned Commit:** `e84079c39520fd83a678a41cbeaab2c01dc4c114`

## 1. End-to-End Turn Loop (`run_agent.py`, `agent/prompt_builder.py`, `agent/context_compressor.py`)
```mermaid
flowchart LR
    U[User / Gateway Message] --> PB[agent/prompt_builder.py: System Prompt + Skills Index + MEMORY/USER]
    PB --> PC[Prompt Caching Boundary]
    PC --> LLM[Provider Transport via providers/base.py]
    LLM -->|tool_calls| TR[tools/registry.py & approval/threat_patterns.py]
    TR -->|Results| CC[agent/context_compressor.py]
    CC --> LLM
    LLM -->|Final Answer| M[agent/memory_manager.py Periodic Nudge & Persistence]
```

## 2. Tool Discovery, Permissioning & Execution (`tools/registry.py`, `tools/toolsets.py`, `approval/approval.py`)
- Each tool registers with name, OpenAI JSON schema, handler, toolset group, and availability `check_fn` (`tools/registry.py`).
- Toolsets filter allowed tools per session/surface (`tools/toolsets.py`).
- Dangerous operations (terminal writes/exec) pass through `approval/approval.py` (`approval/context.py`, `approval/threat_patterns.py`).

## 3. Memory, Session Search & User Modeling (`tools/memory_tool_store.py`, `tools/session_search_tool.py`, `hermes_state.py`)
```mermaid
flowchart TB
    Turn[Completed / Ongoing Turn] --> Nudge[Memory Nudge Check]
    Nudge --> Threat[_scan_memory_content via approval/threat_patterns.py]
    Threat -->|Clean| Store[MEMORY & USER stores delimited by §]
    Store -->|Next Session| PB[Re-injected into System Prompt]
    Turn --> DB[(SQLite FTS5 Messages & Sessions)]
    Search[session_search_tool.py] -->|DISCOVERY / SEARCH / READ| DB
    DB -->|Demote cron, hide subagent/tool chatter| Search
```
- **Honcho / User Modeling:** `agent/memory_provider.py` and `tools/memory_tool_store.py` (`USER.md` block) maintain a bounded user profile injected into the prompt; external Honcho service is optional, while local `USER` curation works standalone.

## 4. Skills System (`skills/*/SKILL.md`, `tools/skills_tool.py`, `tools/skill_manager_tool.py`)
- Format (`skills/apple/apple-notes/SKILL.md`): YAML frontmatter (`name`, `description`, `version`, `author`, `license`, `platforms`, `metadata.hermes.tags`, `related_skills`, `prerequisites`) + Markdown guidance (`When to Use`, `When NOT to Use`, `Quick Reference`).
- Skills can be browsed, selected by task match, injected into prompts (`agent/skill_commands.py`), audited for threats (`tools/skills_guard.py`), created after complex runs, and patched during use (`tools/skill_manager_tool.py`).

## 5. Subagent Delegation (`tools/delegate_task_tool.py`, `agent/subagents/spawn.py`)
- Spawns isolated parallel child agents with explicit `context` and restricted toolsets (cannot nest `clarify`, `memory`, `cronjob` unless depth allows).
- Results return joined or per-group; parent must treat child summaries as self-reports and verify concrete handles (`URL`, `ID`, file path).

## 6. Cron Scheduler (`cron/scheduler.py`, `cron/jobs.py`, `cron/scheduler_delivery.py`)
- `tick()` checks due jobs under `.tick.lock`, invokes isolated turns with optional `model_pin` and `toolsets` allowlist, and delivers output via `cron/scheduler_delivery.py`.

## 7. Gateway & API Server (`gateway/platforms/api_server.py`, `gateway/platforms/access_policy_mixin.py`)
- Multi-platform gateway + OpenAI-compatible HTTP server (`:8642/v1`: `/v1/chat/completions`, `/v1/models`, `/v1/capabilities`, `/api/sessions`, `/v1/runs`, `/api/jobs`).
- Pairing & sender allowlist (`access_policy_mixin.py`) prevents unauthorized senders from triggering agent turns.

## 8. Providers (`providers/base.py`, `plugins/model-providers/*`)
- Declarative `ProviderProfile` per vendor declaring `base_url`, auth type (`api_key`, `oauth_device_code`), headers, and model capabilities without duplicating transport logic.

## 9. MCP Client (`tools/mcp/transport.py`, `tools/mcp/handlers.py`, `tools/mcp/policy.py`)
- Supports `stdio` subprocesses (desktop/Termux) and `Streamable HTTP / SSE` (`_MCP_CONTENT_TYPES`, `_PROBE_INITIALIZE_BODY`), circuit breaker (`policy.py`), and `401` handling.

## 10. ACP Adapter (`acp_adapter/server.py`)
- Exposes Hermes sessions, permissions, model selection, and tool progress events over Agent Client Protocol.

## 11. Connection Map
- `run_agent.py` depends on `agent/prompt_builder.py`, `tools/registry.py`, `providers/base.py`, `persistence/`, `agent/memory_manager.py`.
- `gateway/platforms/api_server.py`, `acp_adapter/server.py`, and `cron/scheduler.py` all drive `AIAgent` (`run_agent.py`) as the single execution core.
