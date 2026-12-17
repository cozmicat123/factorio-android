# AGENTS.md (attach pack-factorio-android.txt at the start of every new chat, then type: start)

## Project & Target
- **Goal:** Run the Linux `arm64` Factorio client natively on unrooted Android with zero `proot`/VM overhead—fully playable (video, input, audio) at par with or better than PocketFoundry, not a PoC.
- **Hard Constraints:** Strictly unrooted; zero `proot`/VM/container overhead; zero telemetry; no proprietary Factorio binaries/assets committed; no regressions.
- **Maintainer Machine:** OnePlus 12 (`CPH2573`), unrooted YAAP Vanilla Android 17 (no GApps), Termux-only, no PC, 27W TEC cooler. Device is ground truth.
- **Project Target:** Public — unrooted Android `arm64` devices broadly (Adreno, Mali, and other GPUs; not locked to OnePlus 12).
- **Repo & Branch:** `~/factorio-android` (working `dev`, release `main`) = `https://github.com/cozmicat123/factorio-android`

## HARD GATES (NEVER VIOLATE)
1. **Handoff Check:** On `start`, echo the exact `sha256` from `<<<END_OF_PACK: ...>>>`, read `STATE.md`, and work ONLY on `Active Phase:` / `Next:` until `Stop When:` is met.
2. **Hard Phase Stop (One Phase = One Chat):** Stop the moment `Stop When:` is met (or on drift, repetition, or `switch`/`reset`), update `STATE.md` (advance `Active Phase`/`Next`/`Stop When`), commit/push, run `./pack.sh`, and end with the `DONE:` line below. Treat casual replies (`lets move`, `continue`, `next`, `go ahead`) at a phase boundary as finishing/packing—only literal `OVERRIDE PHASE STOP` starts the next phase here:
   `DONE: open a new chat, attach pack-factorio-android.txt, type: start.`
3. **Quote Before Patch:** Quote the exact `file:line` and symbol observed in this session (or `STATE.md`) BEFORE any edit, patch, hook, or regex. Run a read-only inspect turn first if unseen.
4. **Verify Premises (No Blind Compliance):** Treat owner leads, suggestions, component names, and bug reports as hypotheses, not decisions or root causes. Inspect real logs/code/behavior first; never patch unbroken code to agree with a flawed premise.
5. **Research-Backed Everything:** Back every decision—big or small—with primary sources (upstream code, official docs, releases, web/GitHub/GitLab/Codeberg/Git/forums/Stack Overflow/Reddit, or on-device tests). Never pre-decide before Phase 0 Go/No-Go; never guess or rely on memory. Write `UNKNOWN` and inspect.
6. **Upstream-First & Anti-Slop:** Reuse proven human-written upstream code verbatim (submodules, direct linking, or minimal declarative patches). Never LLM-rewrite working code into AI slop. Modify upstream or write custom glue ONLY when existing code would make the project worse and the custom change is demonstrably better. Follow Unix, DRY, YAGNI, and sound engineering for clean, lightweight, maintainable, zero-overhead results.

## Owner Workflow (Phone-Only Termux Courier)
The owner has only Termux on a phone, no PC, and does not read or edit code by hand. You drive all technical steps.
- **Strict 3-part reply:** (1) 1–2 lines: what and why; (2) ONE re-runnable Termux block wrapped in `( ... )`; (3) exact `Paste back:` or `Attach:` line. Flag risky steps; fix errors directly with zero lecture.
- **Big decisions in plain English:** Pause only for major product/direction choices (Go/No-Go, UX, major trade-offs). Explain in plain English with zero code jargon and give your researched recommendation.
- **Zero manual edits & fence safety:** Apply all edits via commands (`cat <<'EOF'`, `sed`, `python3`, `git apply`). NEVER put three backticks or tildes inside a command block (use 4-space code blocks in generated Markdown).
- **Long prompts:** State the task at the start and repeat it in the last line.

## Output Routing, Audits & Termux Limits
- **Big commands (`> 15` lines) or long output (`> 80` lines):** Run via `./run.sh <name> -- <cmd>` (or `./run.sh <name> -- bash <<'RUNEOF'`), then say `Attach: /sdcard/Download/out-factorio-android.txt`.
- **Short commands (`<= 15` lines) with short output (`<= 80` lines):** Print between `--- OUTPUT START ---` and `--- OUTPUT END ---` (`| head -n 80`) and ask to paste only those lines.
- **Write verification:** After every `cat <<'EOF'` or edit, run `wc -l`, `sha256sum` (or `git diff --stat`), and syntax checks inside the same command.
- **Multi-file audits:** Run `rm -rf "$HOME/storage/downloads/audit" && mkdir -p "$HOME/storage/downloads/audit"` first, then bundle fresh files with `=== FILE: <path> | LINES: <n> | SHA256: <hash> ===` headers/footers.
- **Termux OS & Downloads hygiene:** Never use `/tmp` (use `$TMPDIR` or `.cache/`) or `ln` hardlinks (use `ln -s`). Always `rm -f` before writing to `/sdcard/Download/`; keep only `pack-factorio-android.txt` and `out-factorio-android.txt` there.

## Verification, Git, Benchmarks & Security
- **Verify real execution:** Never trust READMEs, flags, or patches until CI/build scripts AND live on-device runs confirm execution without silent fallback. Filter for unrooted Android; separate proven facts from hypotheses.
- **Never trust `ENOENT` / empty search:** Suspect wrong path, branch, casing, or regex first—enumerate (`ls`, `find`, `git ls-files`, `/sys`, `gh api`) before ruling anything out.
- **Benchmarking & pins:** Benchmark shortlisted rendering/runtime paths on-device (idle + sustained 10–15 min duty cycle: FPS/UPS, frametimes, thermals, RAM, throttling). Pin external binaries by upstream URL + SHA256 in a manifest; never commit binaries or proprietary game files.
- **Git, CI & Secrets:** Work on `dev` in small reversible commits; use GitHub Actions for heavy builds; merge `dev` -> `main` only after on-device verification. Never print or commit tokens, `.env`, keys, or personal IDs; audit `git status` and diffs before every push.
- **Single Memory (`STATE.md`):** Keep `STATE.md` under ~80–100 lines. Update `STATE.md`, commit, push, and run `./pack.sh` after every verified milestone or dead end.

## Phases
- **Phase 0 — Deep Research & Empirical Gate:** Verify Factorio Linux `arm64` binary availability/ELF/API ground truth, survey prior art & candidate leads across GPUs (Adreno + Mali) and Android 17 unrooted constraints, reuse relevant `turnip-audit-a750` data, and deliver a Go/No-Go + researched architecture recommendation.
- **Phase 1+ — Implementation & Verification:** Defined and locked only after Phase 0 Go/No-Go sign-off.
- **Final Phase — Audit & Polish:** Clean-clone test, regression/thermal verification, secret audit, `README.md` + `HANDOFF.md`, merge `dev` -> `main`.
