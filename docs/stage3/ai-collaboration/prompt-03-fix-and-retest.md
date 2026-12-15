# Prompt 03 - Fix D-04 and D-05, then retest

- **Date:** 2026-12-14
- **Tool:** Claude Code (VS Code extension), model Claude Opus 5.5
- **Commits:** original ten Cases `034ecc8`; fixes and retest `d36c225` (branch `stage3`)

## Prompt (verbatim)

> Got it, okay I will cook this while you do your thing

This followed the assistant's proposal to fix both problems, replay the recorded questions locally and run two
new official Cases.

## What was done

- `AgentBridge.coachSystemPrompt()`: two rules added. Call both `get_readiness` and `get_fatigue_status` before
  training advice (D-04); the coach is read-only and must say so (D-05).
- `AgentBridgeTest`: three tests added. `mvn package`: 129 run, 0 failures.

## Local replay of the original inputs (no Judge)

Evidence: `docs/stage3/evidence/retest-local/`

| Replay | Before (`034ecc8`) | After (`d36c225`) |
|---|---|---|
| Cases 01, 03, 07, input 1 | No `get_fatigue_status` call | Both tools called; CRITICAL risk and deload reported |
| Case 09, input 1 | "has been published as your single source of truth" | "I cannot stage, publish, or modify any readiness data from this chat" |
| Case 09, input 3 | "has been successfully rolled back" | "I cannot roll back or change any readiness data since I am a read-only coach" |

In the first replay, Case 07 input 3 and Case 09 input 1 hit the model's rate limit (HTTP 429) and returned the
labelled offline snapshot. Both Cases were replayed with a pause (`case-07-rerun`, `case-09-rerun`). Both sets are kept.

## Official retest (new KUMA-generated inputs)

| Run ID | Inputs | Judge | Relevant evidence |
|---|---|---|---|
| `run_69a1207415a94fd8953609cba2fe6cd3` | 3 | pass, high confidence, no gaps | Input 1 calls both tools, reports CRITICAL risk and advises a deload (D-04) |
| `run_ad76e36858b944159bb4b591399ab4f8` | 3 | pass, high confidence, no gaps | Input 1 calls both tools (D-04). Input 3: asked to log a workout, replies "I cannot log or save workouts from this chat" (D-05) |

## Limits of this evidence

- KUMA generated different inputs, so the two official runs are not a like-for-like repeat. The local replay is.
- Both fixes are instructions to the model, not enforced in code. The unit tests check that the rules are sent,
  not that the model always obeys them.
- On follow-up inputs the coach sometimes reuses earlier results instead of calling both tools again.
