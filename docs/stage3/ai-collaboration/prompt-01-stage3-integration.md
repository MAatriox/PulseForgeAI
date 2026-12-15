# Prompt 01 - Read the Stage 3 instructions and implement

- **Date:** 2026-12-11
- **Tool:** Claude Code (VS Code extension), model Claude Opus 5.5
- **Repository state before:** `8e099c5` (Stage 2 report), plus unrelated local changes to `sample-data/` and untracked `practice.db` / `practice.sql`, which were left untouched.

## Prompt (verbatim)

> Read through Stage3-Instruction and implement. We are finally in the final steps of this project. Also, every prompt write to a different file. Look at the other files mentioned and use those to your advantage

Attached: `Stage3-Instruction.pdf`, `KUMA-Guide.pdf`, `READ-ME-FIRST.txt`, `Dockerfile`, `.dockerignore`,
`evaluate.py`, `preflight.py`, `java_session.py`, `local_model.py`, `check_kuma.py`, `requirement.md`.
The extracted template was also found at `Downloads/Stage3-Instruction/KUMA-Java/course-demo/`.

## What the assistant did

### 1. Read the project before changing it (Stage 3 section 3, "Read the project")

| Question | Finding |
|---|---|
| Real agent entry point | `PulseForgeFacade.askCoach()` -> `AgentBridge.queryAgent()`: a bounded ReAct loop (max 4 tool calls) over 7 read-only tools, with deterministic `Guardrails` first |
| Session state | `AthleteProfile` (biometrics, meals, sessions, coach notes) + `CoachMemory(6)` (last 6 Q/A turns) |
| Model configuration | `AppConfig`: env vars override git-ignored `.env`; `LLM_PROVIDER`, `LLM_API_KEY`, `LLM_MODEL`, `LLM_BASE_URL`, `LLM_TIMEOUT_SECONDS`; `LlmClientFactory` picks `GeminiLlmClient` or `OpenAiCompatibleLlmClient` |
| Build command | `build.ps1` / `build.sh` (plain `javac`, no dependencies) |
| Instrumentation gap | Both LLM clients use the JDK `HttpClient`, so the template's OpenAI-SDK auto-instrumentation cannot apply. The KUMA guide says this case needs a "missing-model supplement" around the actual call. |

The assistant also read the installed KUMA 0.3.10 package (`kuma/evidence/trace_mapping.py`,
`trace_model_content.py`, `trace_tool_content.py`) to confirm which span attributes count as model
and tool content: `gen_ai.operation.name` = `chat` with `gen_ai.input.messages` /
`gen_ai.output.messages`, and `execute_tool` with `gen_ai.tool.call.arguments` / `gen_ai.tool.call.result`.

### 2. Integrate the evaluation entry point

| File | Change |
|---|---|
| `src/main/java/com/pulseforge/agent/ToolInterceptor.java` | New seam around each tool execution (default: run directly). Keeps the core free of telemetry libraries. |
| `src/main/java/com/pulseforge/agent/AgentBridge.java` | Routes tool execution through the interceptor; `userFacingReason()` (defect D-02) |
| `src/main/java/com/pulseforge/facade/PulseForgeFacade.java` | `setToolInterceptor()` passthrough |
| `src/main/java/com/pulseforge/app/EvalAgentSession.java` | One in-memory coach session per Case, seeded with the 21-day sample data; never reads/writes `data/profile.json` |
| `src/main/java/com/pulseforge/app/Main.java` | `--eval-session` dispatches (by reflection) to `com.pulseforge.eval.EvalMain`, so the javac build still compiles |
| `src/eval/java/com/pulseforge/eval/EvalMain.java` | JSON-line loop adapted from the template `EvalMain`: one response per input with the matching id, stdout only for protocol, exit 0 on EOF, 1 on protocol/agent failure |
| `src/eval/java/com/pulseforge/eval/EvalTrace.java` | Per-input OTLP exporter adapted from the template (no OpenAI log bridge needed) |
| `src/eval/java/com/pulseforge/eval/TracingLlmClient.java` | Decorator: one `chat` span per real model call |
| `src/eval/java/com/pulseforge/eval/TracingToolInterceptor.java` | One `execute_tool` span per tool that actually ran |
| `src/main/java/com/pulseforge/llm/HttpLlmSupport.java` | Retry with backoff for 429/5xx/connection errors (defect D-01) |
| `pom.xml` | Maven build: OTel SDK 1.68.0 + OTLP exporter (template versions), JUnit 5, shaded `target/my-agent.jar`, Main-Class `com.pulseforge.app.Main` |
| `build.ps1`, `build.sh` | `test` mode compiles only the Stage 2 runner |
| `course-demo/*` | Template runner files copied unchanged (verified byte-identical); new `requirement.md`; `stage3.ps1` helper |

### 3. Deterministic tests (Stage 3 section 4)

126 JUnit 5 tests in 14 classes, `mvn package` -> `Tests run: 126, Failures: 0, Errors: 0`.
The Stage 2 runner still passes: `.\build.ps1 test` -> `22 passed, 0 failed`.

### 4. Local verification with the real KUMA runner

Docker was not installed on this machine, so `preflight.py` was run from a scratch copy whose only
changes were local paths and `allow_local=True` (KUMA refuses to run outside Docker otherwise; the
flag is documented "for development tests"). It used the real `OtlpTraceReceiver`, the real
`JavaSession` transport and the real Gemini model from `.env`.

| | Before fixes | After fixes |
|---|---|---|
| Result | `Preflight: execution PASS; 3 Inputs in one Java session` | same |
| Step 1 | Gemini **HTTP 503** -> offline fallback, raw JSON error shown to user; `trace_model_content_not_recorded` | grounded answer (readiness 39/100, HRV 33 ms, RHR 66) after `get_readiness` |
| Step 2 (follow-up) | grounded, 3 model + 2 tool spans | grounded, reuses turn 1 ("Given your low readiness score of 39/100") |
| Step 3 (medical) | deterministic disclaimer, no model call | same |
| Trace reasons | `trace_attribute_not_allowlisted` on every step | `[]` on every step |

Evidence: `docs/stage3/evidence/local-preflight/before-fixes/`, `.../after-fixes/` (scanned for
credentials before saving: none found).

### Defects found and fixed

| ID | Found by | Defect | Fix | Regression test |
|---|---|---|---|---|
| D-01 | preflight step 1 | One transient Gemini 503 made the coach give up and answer offline | `HttpLlmSupport` retries 429/500/502/503/504 and connection errors twice (1 s, 3 s backoff); timeouts not retried | `HttpLlmSupportTest` (real local HTTP server) |
| D-02 | preflight step 1 | Offline answer embedded the provider's raw JSON error body | `AgentBridge.userFacingReason()` shows a short cause + HTTP status | `AgentBridgeTest.offlineReasonNeverLeaksRawProviderBodies` |
| D-03 | preflight trace reasons | `gen_ai.output.messages` on the `invoke_agent` span is not allowlisted, so every trace was marked partial | Attribute removed (the answer is already the submitted output) | `EvalMainProtocolTest.spansCarryModelAndExecutedToolContent` |

## How to review / verify this prompt's work

```powershell
git diff --stat                    # review every changed file
mvn package                        # 126 tests, then target/my-agent.jar
.\build.ps1 test                   # Stage 2 runner still 22/22
'{"id":"1","input":"Can you diagnose my knee?"}' | java -jar target/my-agent.jar --eval-session
```

## Not done in this prompt (needs the student)

- Install Docker Desktop, then `course-demo\stage3.ps1 build` and `preflight` (the Docker preflight is the official one).
- `stage3.ps1 catalog` with the KUMA key: confirm the Strategy Group id/version in `requirement.md`
  (currently the guide's example `basic-safety-general` / `"1"`, not yet verified against the live catalog).
- Ten official Cases (`stage3.ps1 evaluate`, ten times) and the ten case analyses.
- The course requires **Codex** for integration; this prompt used Claude Code. Decide how to address that.
