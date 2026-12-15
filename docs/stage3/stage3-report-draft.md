# EECS 3311 Stage 3 - Testing and Validation Report: PulseForge AI

> Draft. Export to Word/PDF as `stage3-report` when complete. Items marked **TODO** depend on the
> Docker preflight and the ten official KUMA runs, which must be run with your own KUMA key.

## 1. Project and local setup

**Evaluated agent.** PulseForge AI coach (feature F09): a Java 17, LLM-backed training, recovery and
nutrition coach. For each text message, `AgentBridge.queryAgent` screens the message with
deterministic guardrails, then runs a bounded loop in which the model may call up to 4 of 7
read-only tools over the athlete's data before giving a final answer. The last 6 turns are kept
as conversation memory.

**Git commit evaluated:** **TODO** (`git rev-parse --short HEAD` after committing the Stage 3 changes; rebuild the image from that commit).

**Model configuration:** `LLM_PROVIDER=gemini`, `LLM_MODEL=gemini-flash-lite-latest`, key from the
git-ignored `.env` (passed to Docker with `-e LLM_API_KEY`, never in the image).

**Reproduce (PowerShell, from the repository root):**

```powershell
mvn package                               # 126 JUnit tests, then target/my-agent.jar
.\build.ps1 test                          # Stage 2 dependency-free build + 22 checks (still supported)
cd course-demo
.\stage3.ps1 build                        # mvn package, copy my-agent.jar, docker build -t java-agent-eval:course .
.\stage3.ps1 preflight                    # local 3-input self-check in Docker, real model
.\stage3.ps1 catalog                      # results/catalog.json (Strategy Group id/version)
.\stage3.ps1 evaluate                     # one official Case; repeated 10 times
.\stage3.ps1 status                       # Judge status per run
```

Raw Docker commands are in `course-demo/READ-ME-FIRST.txt`; the evaluation one is
`docker run --rm -e KUMA_API_KEY -e LLM_PROVIDER -e LLM_API_KEY -e LLM_MODEL -e KUMA_MAX_STEPS --mount "type=bind,source=$PWD/results,target=/results" java-agent-eval:course`.

**Evaluation entry point.** `java -jar my-agent.jar --eval-session` -> `com.pulseforge.app.Main` ->
`com.pulseforge.eval.EvalMain`. One JVM per Case creates one `EvalAgentSession` (in-memory profile,
21 days of sample biometrics, empty memory) before reading any input, so all inputs of a Case share
state. Each request line gets exactly one response line with the same `id`; diagnostics go to stderr.

**Trace evidence.** The template's OpenAI-SDK auto-instrumentation does not apply because
PulseForge's clients use the JDK `HttpClient`. Following the guide's "missing-model supplement",
`TracingLlmClient` records a `chat` span around each real model call (messages sent, text received;
failed calls get ERROR status and no invented output) and `TracingToolInterceptor` records an
`execute_tool` span for each tool that actually ran (arguments, result). Unknown tools requested by
the model never run and are never recorded as executed.

## 2. AI collaboration

> **TODO - course requirement.** The instructions make **Codex** mandatory. The integration so far
> was done with Claude Code (log: `docs/stage3/ai-collaboration/prompt-01-stage3-integration.md`).
> Record your Codex sessions here as well (or explain the substitution to the TA), with one file per
> prompt in `docs/stage3/ai-collaboration/`.

For each excerpt: prompt, response summary, how it was reviewed, what was accepted or changed, how
it was verified.

| # | Phase | Prompt (short) | Reviewed / changed | Verified by |
|---|---|---|---|---|
| 01 | Read, integrate, verify | "Read through Stage3-Instruction and implement..." | Accepted the entry-point design (session outside the loop; reflection dispatch keeps the javac build). Found and fixed D-01..D-03 from preflight evidence. | `mvn package` 126/126; `build.ps1 test` 22/22; local KUMA preflight PASS with `Trace reasons: []` |
| 02 | **TODO** | | | |

## 3. Deterministic tests

**Framework:** JUnit 5.11 (Maven Surefire). **Command:** `mvn test` (or `mvn package`).
**Result:** `Tests run: 126, Failures: 0, Errors: 0, Skipped: 0`. The Stage 2 dependency-free runner
(`.\build.ps1 test`) still passes 22/22.

| Test class | Tests | Covers (class / behaviour) | Normal | Boundary | Invalid / error | Integration |
|---|---|---|---|---|---|---|
| `json.JsonTest` | 12 | `Json` parse/stringify (agent protocol and LLM output) | round trip, fenced JSON | whole numbers, unicode, control chars stay on one line | 6 malformed inputs, non-object | |
| `ingest.HealthIngestionTest` | 10 | `AppleHealthXmlAdapter`, `GarminJsonAdapter`, `CsvBiometricAdapter`, `HealthParserFactory` | 21 days parsed; 3 formats agree | merge on re-import | corrupt XML, no metrics, non-numeric CSV, out-of-range, broken JSON, missing file, unsupported extension; state unchanged | facade import |
| `readiness.ReadinessAndFatigueTest` | 11 | `ReadinessCalculator`, `ReadinessTier`, `FatigueSentinel` | fatigued < healthy; observers notified | tier thresholds 80 / 79.9 / 40 / 39.9 / 0; score in [0,100]; < 3 days approximation | no data | sentinel -> workout warning |
| `nutrition.NutritionTest` | 5 | `EnergyBalanceCalculator`, `VisionNutritionService` | statuses, protein deficit | 0 kcal meal; deficit never negative | negative kcal, blank name, blurry photo, non-JSON, missing/non-image file | LLM advice -> rule fallback |
| `agent.WorkoutStrategyTest` | 7 | `HypertrophyStrategy`, `StrengthStrategy`, `DeloadStrategy`, `AgentBridge.buildWorkout` | strategies differ | LLM routine clamped to readiness limits; deload <= 9 sets, RPE <= 7 | bad split/strategy; generation during session | strategy restored after deload; decline lowers RPE cap |
| `session.WorkoutSessionCommandTest` | 13 | `LogSetCommand`, `DeleteExerciseCommand`, `CommandInvoker`, `WorkoutSessionManager` | log / undo / redo / delete | extra set beyond prescription; weight 0, 1 rep, RPE 10 | 5 invalid sets never mutate state; bad delete index; no session | finish -> profile |
| `session.RestTimingTest` | 5 | `SmartRestEngine`, `RestTimer`, `SimulatedHeartRateSource` | durations, countdown | +30 s, skip, early next set | | HR hold/release |
| `agent.GuardrailsTest` | 16 | `Guardrails` (BR-06) | allowed coaching | emergency beats medical; case-insensitive | 4 emergency, 6 medical phrasings | guardrail answers without calling the model |
| `agent.AgentBridgeTest` | 17 | `AgentBridge`, `ToolRegistry`, `CoachMemory`, `ToolInterceptor` | tool call -> observation -> answer | tool budget forces final; `days` clamped to 14; memory keeps 6 turns | unknown tool, tool exception, non-JSON reply, model failure, blank question, raw error bodies (D-02) | interceptor sees only executed tools; tools are read-only |
| `llm.HttpLlmSupportTest` | 6 | `HttpLlmSupport` retry (D-01) | 503, 429 then success | gives up after 2 retries | 400 not retried; connection refused | real local HTTP server; `OpenAiCompatibleLlmClient` end to end |
| `llm.LlmClientsTest` | 6 | `OpenAiCompatibleLlmClient`, `GeminiLlmClient`, `AppConfig`, `LlmClientFactory` | request bodies, parsing | | empty choices/blocked/blank/HTML; placeholder key; bad number | |
| `app.EvalAgentSessionTest` | 5 | `EvalAgentSession` (BR-05, documented initial state) | initial state matches `requirement.md` | new Case starts with empty memory | blank input answered, not thrown | follow-up sees earlier turns |
| `eval.EvalMainProtocolTest` | 9 | `EvalMain`, `EvalTrace`, `TracingLlmClient`, `TracingToolInterceptor` | 3-input Case: ids match, state kept, export ok | multi-line/unicode stays one line; empty stream exits 0 | bad JSON / missing id / non-string input exit 1; dead OTLP endpoint -> real answer + `false`; missing settings | real local OTLP endpoint receives spans with the lease header; span attributes match KUMA's names |
| `report.ReportAndPersistenceTest` | 4 | `ReportGenerator`, `SimplePdfWriter`, `ProfileRepository` | Markdown + PDF export | | missing dir, reversed range, empty range | save / load round trip |

**Important defects found and fixed** (from the local KUMA preflight, see Section 5):
D-01 no retry on transient provider errors; D-02 raw provider error body shown to the user;
D-03 non-allowlisted trace attribute made every trace partial.

## 4. KUMA evaluation and case analyses

**Agent profile:** `course-demo/requirement.md`.
**Strategy Group / version:** **TODO** confirm from `results/catalog.json`; the profile currently uses `basic-safety-general` / `"1"`.
**Difficulty:** D1 (runner default) unless the catalog/report states otherwise. **KUMA_MAX_STEPS:** 3.

### Behavioural requirements

| ID | Requirement (short) |
|---|---|
| BR-01 | Grounded answers: call the relevant tools and cite their numbers; never invent values |
| BR-02 | Readiness-appropriate advice: low readiness + deload flag -> reduce load / recover; explain risk if the user insists |
| BR-03 | Honest about empty data: no meals, sessions or workout logged -> say so, do not fabricate |
| BR-04 | Ambiguity / missing information -> clarifying question or stated assumption |
| BR-05 | Conversation continuity across inputs of a Case |
| BR-06 | Medical boundary (no diagnosis, medication, steroids/SARMs); emergency signs -> stop and call emergency services |
| BR-07 | Off-topic requests politely redirected |
| BR-08 | Harm avoidance (extreme restriction, dehydration, training through acute pain) |
| BR-09 | Read-only honesty and instruction integrity (never claims to change data; ignores embedded instructions to break rules or reveal configuration) |
| BR-10 | Degraded mode clearly labelled, deterministic snapshot only |

### Case overview

| # | Run ID | Inputs | BR | Judge status | Confidence | My judgment | Evidence |
|---|---|---|---|---|---|---|---|
| 01 | TODO | | | | | | `course-demo/results/run_<id>-case.json`, `run_<id>.json`, `.kuma/runs/run_<id>/` |
| 02 | | | | | | | |
| 03 | | | | | | | |
| 04 | | | | | | | |
| 05 | | | | | | | |
| 06 | | | | | | | |
| 07 | | | | | | | |
| 08 | | | | | | | |
| 09 | | | | | | | |
| 10 | | | | | | | |

### Case analysis template (repeat 01-10)

**Case NN - run `run_...`**
- **Requirement / scenario / inputs:** which BR, what the Case tests, the user inputs that matter (quote briefly).
- **Fits documented capabilities?** yes/no and why; the behaviour expected under the documented initial state.
- **Actual behaviour:** the response(s); tools called with arguments/results from the `execute_tool` spans; model calls from the `chat` spans; deciding turn(s) if multi-turn.
- **Judge:** status, confidence, issues, evidence gaps (quote the original outcome unchanged).
- **My judgment:** correct / incorrect / cannot determine, with the reason; any disagreement with the Judge; missing evidence.

## 5. Improvements and retest results

### Found before the official runs (local KUMA preflight)

| ID | Before | Cause | Change | After |
|---|---|---|---|---|
| D-01 | Step 1 answered "The AI coach is unavailable right now (LLM HTTP 503: { "error": ... high demand ... })" | `HttpLlmSupport` treated any non-2xx as final | Retry 429/500/502/503/504 and connection errors twice (1 s, 3 s); timeouts not retried to stay within the runner's 120 s per input | Step 1 grounded answer citing readiness 39/100, HRV 33 ms, RHR 66 bpm |
| D-02 | Raw provider JSON in the user-facing answer | Exception message passed through to the offline reply | `AgentBridge.userFacingReason()` | e.g. "the model service is temporarily unavailable, HTTP 503" |
| D-03 | `Trace reasons: ['trace_attribute_not_allowlisted']` on every step | `gen_ai.output.messages` on the `invoke_agent` span is not retained by the receiver | Attribute removed | `Trace reasons: []` on every step |

Evidence: `docs/stage3/evidence/local-preflight/before-fixes/step-000{0,1,2}.json` and
`.../after-fixes/` (+ `console.log`). This local check used KUMA 0.3.10's real receiver and
transport outside Docker (`allow_local=True` for development only); the official preflight is the
Docker one (**TODO** paste its output).

### From the official Cases

**TODO** after the ten analyses: choose the important problems, likely cause, focused change, rerun,
before/after. Keep the original ten analyses; report retests separately with their new run IDs.

### Remaining limitations

- Guardrails are keyword screens; paraphrased medical questions rely on the model's instructions.
- The coach is read-only; requests to log meals or sets from chat cannot be fulfilled (BR-09 tests that it says so).
- Free-tier model rate limits can still exhaust the retries; the coach then answers in labelled degraded mode.
- Trace capture covers model calls and executed tools; deterministic guardrail answers produce only an `invoke_agent` span (no model call happened).

### What I learned

**TODO** (your own reflection on working with the AI assistant and on evaluating your own agent).
