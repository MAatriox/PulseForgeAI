# Prompt 02 - Run the remaining official KUMA Cases and report back

- **Date:** 2026-12-14
- **Tool:** Claude Code (VS Code extension), model Claude Opus 5.5
- **Evaluated commit:** `034ecc8` (branch `stage3`)

## Prompt (verbatim)

> Okay you do it, I give you full command to run the next 9 tests and report back to me

## What was done

- The student ran the build, Docker preflight, catalog and Case 01. The assistant ran Cases 02-10 with
  `stage3.ps1 evaluate`, one at a time, stopping on any failure. The student typed the KUMA key into a
  local window; it was not shared with the assistant or written to a file.
- One attempt failed before contacting KUMA because the entered key did not start with `dfx_`
  (`console-20261214-211513.log`). No Case was created. The key was re-entered and all nine Cases finished.
- The assistant read all ten Cases, reports and step submissions, then drafted the analyses.

## Result

Ten `report_ready` runs: 7 pass, 3 issue (01, 03, 07), no evidence gaps. Two defects were identified:
D-04 (fatigue screen skipped) and D-05 (claims of actions it cannot perform, which the Judge passed).

## Files changed

- `docs/stage3/stage3-report-draft.md`: Case overview, ten analyses, defects D-04 and D-05
- `course-demo/results/`: Cases, reports, console logs and evidence

## How to verify

- `course-demo\stage3.ps1 status` lists ten runs.
- Compare each analysis with its `run_<id>-case.json`, `run_<id>.json` and `.kuma/runs/run_<id>/submissions/`.

## Left open

- The student must confirm or rewrite each judgment; the proposed ones were drafted by the assistant.
- Fix and retest D-04 and D-05.
