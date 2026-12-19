# Real-Device Acceptance Results — AI Company v6.0 (`AC1–AC10`)

> **Honest Status Notice:** This environment has **no physical Android device, no ADB/emulator access, and no live BYOK API keys / external Telegram / Hermes servers**. Therefore, **none** of the live-device acceptance scenarios below have been executed in CI. Every automated JVM/Robolectric unit and integration check lives in `COMPLIANCE_LEDGER.md`. Fill in this table on a real Android device before store/production release.

| ID | Acceptance Scenario | Device / OS | Provider / Model | Status | Notes / Evidence |
| :--- | :--- | :--- | :--- | :---: | :--- |
| AC1 | Real-device coding task with Termux & tests passing | TBD | TBD (BYOK) | NOT RUN | Requires physical Android device + Termux + live BYOK API key |
| AC2 | Real-device research task with cited verified URLs | TBD | TBD (BYOK) | NOT RUN | Requires physical Android device + internet + live BYOK API key |
| AC3 | Real-device multi-file project deliverable validated | TBD | TBD (BYOK) | NOT RUN | Requires physical Android device + live BYOK API key |
| AC4 | Arabic end-to-end prompt & RTL/LTR report | TBD | TBD (BYOK) | NOT RUN | Automated RTL diff check passes in Robolectric; live Arabic LLM run pending device |
| AC5 | Prompt caching hit rate visible on multi-step Anthropic run | TBD | Anthropic (BYOK) | NOT RUN | Automated `cache_control` verified in JVM; live Anthropic API hit rate pending key |
| AC6 | Mid-run provider failover without losing work | TBD | 2× Providers (BYOK) | NOT RUN | Automated fallback verified in JVM; live dual-provider failover pending keys |
| AC7 | Real skill extraction & reuse improving second run | TBD | TBD (BYOK) | NOT RUN | Automated `ReflectionService` + BM25 verified in JVM; live 2-run test pending device |
| AC8 | Real Hermes engine round-trip | TBD | Live Hermes Server | NOT RUN | Automated HTTP/SSE fixture tests pass; live external Hermes daemon pending server |
| AC9 | Continuous Telegram inbound task creation & inline approval | TBD | Live Telegram Bot | NOT RUN | Automated `HttpServer` integration test passes; live Telegram Bot token pending device |
| AC10 | Signed R8 release APK install & smoke test on device | TBD | N/A | NOT RUN | Automated R8 compilation & `ReleaseSmokeTest` pass; physical install smoke pending device |

## How to Record Results
1. Install the signed `app-release.apk` on a physical Android 12–15 device.
2. Follow `docs/RUNTIME_SETUP_AR.md` to configure BYOK keys, Termux/remote sidecar, and optional Hermes/Telegram.
3. Run each scenario, attach screenshots or sanitized `Debug Bundle` summaries, and update Status (`PASS` / `FAIL`).
