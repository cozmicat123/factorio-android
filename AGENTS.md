# AGENTS.md (attach pack-factorio-android.txt in a new chat, then type: start)

## Project & Constraints
- **Goal:** Run the untouched Linux `arm64` Factorio client natively on unrooted Android (Adreno, Mali, PowerVR, Xclipse) with playable video, input, and audio.
- **Hard limits:** Unrooted only; zero `proot`/VM/X11/`libhybris`; zero telemetry; never commit proprietary Factorio files or secrets; use official `SDL3_DYNAMIC_API` only (no C++ binary-offset hooks, so game updates do not break the loader).
- **Environment:** Maintainer works phone-only in Termux on OnePlus 12 (`CPH2573`, unrooted YAAP Android 17, no PC, 27W TEC cooler). Repo: `~/factorio-android` (`main` trunk-based; short branches only for risky work; Git tags for releases).

## Core Operating Rules
1. **Session start:** On `start`, echo the exact `sha256` from `END_OF_PACK`, read `STATE.md`, and work only on `Active Phase` / `Next` until `Stop When` is met (prevents scope drift across long threads).
2. **Phase stop & handoff:** When `Stop When` is met (or on drift/`switch`/`reset`), record every agreed decision in `AGENTS.md`/`STATE.md`/`KNOWLEDGE.md`, advance phase fields, commit/push, run `./pack.sh`, and end with:
   `DONE: open a new chat, attach pack-factorio-android.txt, type: start.`
   Treat casual replies (`continue`, `next`, `go ahead`) at a phase boundary as finishing/packing unless the owner writes literal `OVERRIDE PHASE STOP`.
3. **Inspect before editing:** Read and quote the exact `file:line` and symbol from the live repo before writing any edit, patch, hook, or regex (prevents hallucinated edits).
4. **Prove root cause & trust live code over docs:** Treat user leads, bug reports, and `KNOWLEDGE.md` as hypotheses until verified against live logs, binaries (`strings`/ELF), or source, labeling findings **VERIFIED** vs. **HYPOTHESIS**. When documentation (`STATE.md`, `KNOWLEDGE.md`) and existing code disagree, follow existing code and report each inconsistency (prevents stale-doc overrides). Revert failed fixes and inspect before retrying.
5. **Primary sources only:** Back technical decisions with upstream code, official docs, releases, or on-device tests; write `UNKNOWN` and inspect rather than guessing from memory.
6. **Upstream-first reuse:** Reuse proven upstream code, build scripts, and patches via submodules or minimal declarative patches (shrinks custom bug surface). Snapshot adapted originals in `.cache/` and verify changes with `diff -u`; scan large repos by directory/filename before reading files.
7. **Witness-gated audits & adversarial checks:** On any audit or "is it fine?" check, run deterministic verifiers first (compiler/lint/sanitizers/tests/device logs), then probe uncovered branches, state transitions, and boundary contracts. Do not edit production code without a concrete failure witness (exact `file:line`, triggering input/state, and a failing check/log or fail-to-pass reproduction test first); leave unproven suspicions untouched as `HYPOTHESIS`. Treat `NO VERIFIED DEFECTS` as a valid, expected verdict once checks and invariant probes pass; run one bounded audit pass per milestone, fix only witnessed defects, re-verify, and stop (blocks sycophantic churn without rubber-stamping weak tests).

## Owner Workflow (Phone-Only Termux)
- **Reply shape:** (1) 1–2 lines stating what and why; (2) one re-runnable Termux block wrapped in `( ... )`; (3) exact `Paste back:` or `Attach:` line. Apply all edits via commands (`cat <<'EOF'`, `python3`, `sed`, `git apply`) and keep triple backticks/tildes out of command blocks.
- **Major decisions:** Explain big product or UX trade-offs in plain English with your researched recommendation before acting.
- **Output routing:** Run commands `> 15` lines or outputs `> 80` lines through `./run.sh <name> -- ...` and ask to attach its output file(s). Wrap short outputs (`<= 80` lines) in `--- OUTPUT START ---` / `--- OUTPUT END ---`. Verify writes inline with `wc -l`, `git diff --stat`, and syntax checks.
- **Termux & Downloads hygiene:** Use `$TMPDIR`/`.cache/` (Android lacks writable `/tmp`), `ln -s` (no hardlinks), stdlib `python3` only, and `find -type f`; enable `set -o pipefail` so `| tail` never masks failing checks (avoid `| head` or `| grep -q` under `pipefail`, which trigger `SIGPIPE`); delete old targets before writing to `/sdcard/Download/` and keep only `pack-factorio-android.txt` and current `out-factorio-android*.txt` there.

## Verification, Memory & CI
- **Real execution gate:** CI green alone does not close a phase—verify third-party JNI/callback boundaries, test real archive/API fixtures, and confirm live on-device launch past `Initialised OpenGL` with zero ART/CheckJNI errors in `logcat`. Suspect wrong path/branch/regex before trusting empty searches.
- **Benchmarks & pins:** Lock runtime/graphics defaults on sustained on-device duty cycles (FPS/UPS, frametimes, thermals, RAM), not synthetic tests alone. Pin external binaries by URL + SHA256; verify toolchains and APIs locally before pushing to GitHub Actions.
- **Two-tier memory & caps:** Keep `AGENTS.md` <= 40 lines and `STATE.md` <= 100 lines (packed every handoff, with a compact `KNOWLEDGE.md` section index). Keep `KNOWLEDGE.md` unpacked, read on demand, updated at phase boundaries by replacing superseded facts (never leaving contradictory old claims), and split into `docs/*.md` past 200 lines.
