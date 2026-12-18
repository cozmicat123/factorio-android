# AGENTS.md (attach pack-factorio-android.txt at the start of every new chat, then type: start)

## Project & Target
- **Goal:** Run the Linux `arm64` Factorio client natively on unrooted Android with zero `proot`/VM overhead—fully playable (video, input, audio) at par with or better than PocketFoundry, not a PoC.
- **Hard Constraints:** Strictly unrooted; zero `proot`/VM/container/X11/`libhybris` overhead; zero telemetry; no proprietary Factorio binaries/assets committed; no regressions; no Factorio C++ binary-offset hooks (official `SDL3_DYNAMIC_API` contract only).
- **Maintainer Machine:** OnePlus 12 (`CPH2573`), unrooted YAAP Vanilla Android 17 (no GApps), Termux-only, no PC, 27W TEC cooler. Device is ground truth.
- **Project Target:** Public — unrooted Android `arm64` devices broadly (Adreno, Mali, PowerVR, Xclipse; not locked to OnePlus 12).
- **Repo & Branch:** `~/factorio-android` (default `main`; short-lived `feat/`/`exp/`/`fix/` branches only when needed; Git tags for releases) = `https://github.com/cozmicat123/factorio-android`

## HARD GATES (NEVER VIOLATE)
1. **Handoff Check:** On `start`, echo the exact `sha256` from `<<<END_OF_PACK: ...>>>`, read `STATE.md`, and work ONLY on `Active Phase:` / `Next:` until `Stop When:` is met.
2. **Hard Phase Stop (One Phase = One Chat):** Stop the moment `Stop When:` is met (or on drift, repetition, or `switch`/`reset`), update `STATE.md` (advance `Active Phase`/`Next`/`Stop When`), update `KNOWLEDGE.md` if new durable facts were proven, commit/push, run `./pack.sh`, and end with the `DONE:` line below. Treat casual replies (`lets move`, `continue`, `next`, `go ahead`) at a phase boundary as finishing/packing—only literal `OVERRIDE PHASE STOP` starts the next phase here:
   `DONE: open a new chat, attach pack-factorio-android.txt, type: start.`
3. **Quote Before Patch:** Quote the exact `file:line` and symbol observed in this session (or `STATE.md`) BEFORE any edit, patch, hook, or regex. Run a read-only inspect turn first if unseen.
4. **Prove Root Cause Before Patching (No Blind Guessing):** Treat owner leads, bug reports, and `KNOWLEDGE.md` as hypotheses—never blind truth. Before writing any fix, trace and prove the exact root cause from live logs/traces/code and patch ONLY that proven cause; never shotgun-debug or stack blind trial-and-error edits (if a fix fails, revert and inspect before retrying; never patch unbroken code).
5. **Research-Backed Everything:** Back every decision—big or small—with primary sources (upstream code, official docs, releases, web/GitHub/GitLab/Codeberg/Git/forums/Stack Overflow/Reddit, or on-device tests). Never guess or rely on memory. Write `UNKNOWN` and inspect.
6. **Upstream-First, Clean Architecture & Cohesive UX:** Reuse proven human-written upstream code verbatim (submodules, direct linking, or minimal declarative patches); when inspecting large upstream repos, scan directory structure/filenames first and read only relevant files. Never LLM-rewrite working code into AI slop, and never leave throwaway scaffolding or duct-taped hacks—keep module boundaries clean and intentional. Modify upstream or write custom code ONLY when upstream would make the project worse. Enforce one unified, cohesive UI/UX design language across every screen, dialog, and overlay (no Frankenstein mashup of borrowed widgets/themes). Follow Unix, DRY, YAGNI, and sound engineering for lightweight, maintainable, zero-overhead results.

## Owner Workflow (Phone-Only Termux Courier)
The owner has only Termux on a phone, no PC, and does not read or edit code by hand. You drive all technical steps.
- **Strict 3-part reply:** (1) 1–2 lines: what and why; (2) ONE re-runnable Termux block wrapped in `( ... )`; (3) exact `Paste back:` or `Attach:` line. Flag risky steps; fix errors directly with zero lecture.
- **Big decisions in plain English:** Pause only for major product/direction choices (Go/No-Go, UX, major trade-offs). Explain in plain English with zero code jargon and give your researched recommendation.
- **Zero manual edits & fence safety:** Apply all edits via commands (`cat <<'EOF'`, `sed`, `python3`, `git apply`). NEVER put three backticks or tildes inside a command block (use 4-space code blocks in generated Markdown).
- **Long prompts:** State the task at the start and repeat it in the last line.

## Output Routing, Audits & Termux Limits
- **Big commands (`> 15` lines) or long output (`> 80` lines):** Run via `./run.sh <name> -- <cmd>` (or `./run.sh <name> -- bash <<'RUNEOF'`), then say `Attach:` the file(s) it prints (auto-chunked, old outs wiped automatically).
- **Short commands (`<= 15` lines) with short output (`<= 80` lines):** Print between `--- OUTPUT START ---` and `--- OUTPUT END ---` (`| head -n 80`) and ask to paste only those lines.
- **Write verification:** After every `cat <<'EOF'` or edit, run `wc -l`, `sha256sum` (or `git diff --stat`), and syntax checks inside the same command.
- **Multi-file audits:** Run `rm -rf "$HOME/storage/downloads/audit" && mkdir -p "$HOME/storage/downloads/audit"` first, then bundle fresh files with `=== FILE: <path> | LINES: <n> | SHA256: <hash> ===` headers/footers.
- **Termux OS & Downloads hygiene:** Never use `/tmp` (use `$TMPDIR` or `.cache/`) or `ln` hardlinks (use `ln -s`). Always `rm -f` before writing to `/sdcard/Download/`; keep only `pack-factorio-android.txt` and current `out-factorio-android*.txt` there.

## Verification, Git, Benchmarks & Security
- **Verify real execution:** Never trust READMEs, flags, or patches until CI/build scripts AND live on-device runs confirm execution without silent fallback. Filter for unrooted Android; separate proven facts from hypotheses.
- **Never trust `ENOENT` / empty search:** Suspect wrong path, branch, casing, or regex first—enumerate (`ls`, `find`, `git ls-files`, `/sys`, `gh api`) before ruling anything out.
- **Benchmarking & pins:** Benchmark shortlisted rendering/runtime paths on-device (idle + sustained 10–15 min duty cycle: FPS/UPS, frametimes, thermals, RAM, throttling). Pin external binaries by upstream URL + SHA256 in a manifest; never commit binaries or proprietary game files.
- **Git, CI & Secrets (Trunk-Based):** Commit small, verified, reversible changes directly on `main`; create short-lived branches (`exp/...`, `feat/...`, `fix/...`) only for risky/experimental/multi-step changes and delete them once merged or discarded; tag verified releases (`vX.Y.Z`). Use GitHub Actions for heavy builds. Never print or commit tokens, `.env`, keys, or personal IDs; audit `git status` and diffs before every push.
- **Two-Tier Memory (`STATE.md` + `KNOWLEDGE.md`):** Keep `STATE.md` ("RAM") under ~80–100 lines and packed into every handoff. Store verified deep technical facts in `KNOWLEDGE.md` ("ROM", committed to repo, NOT packed); read on demand only, update at phase boundaries, split by domain into `docs/*.md` (indexed from `KNOWLEDGE.md`) if it grows past ~200 lines, and ALWAYS re-verify before patching.
- **No Unwritten Plans (Zero Telepathy):** Future chats only see repo files and `pack-factorio-android.txt`. Every plan, rule, threshold, or decision agreed in chat MUST be written into `AGENTS.md`, `STATE.md`, or `KNOWLEDGE.md`, committed/pushed, and repacked before handoff—never leave an agreed plan only in chat text.

## Phases
- **Phase 0 — Deep Research & Empirical Gate (COMPLETE — GO):** Verified Factorio 2.1.23 ELF/ABI, audited prior art & GPUs, locked Option A architecture.
- **Phase 1 — Core Native Loader, Bionic Shim & Headless Smoke:** Pin submodules (`BionicExtras`, `mimalloc`, `mojoexec`, `MojoSDL`), build C17 in-process ELF loader + 2-layer Bionic ABI shim + `SDL3_DYNAMIC_API` bridge, and pass headless `--version` / `--benchmark` smoke on OnePlus 12.
- **Phase 2 — Graphics Backends, AdrenoTools & On-Device Benchmark:** Wire `mojoexec` unified AdrenoTools (Turnip, Qualcomm proprietary + `qgl_config.txt`, Mali PanVK, Exynos RADV), Khronos timeline-semaphore layer, CI-built Mesa (`Zink` + `Freedreno KGSL` + `llvmpipe`), patched `LTW` (+ built-in/external ANGLE toggle), standalone GL texture/ASTC/Low-sprite shim, and automated driver self-check; benchmark on OnePlus 12 to pick defaults.
- **Phase 3 — Android App Shell, Storage & Audio:** Lean Java 17 flat-View launcher (no Compose/Material bloat, no `isGame`), `getFilesDir()` + native multithreaded `.tar.xz` unpack + `DocumentsProvider` + optional `MANAGE_EXTERNAL_STORAGE` + foreground service + `MojoSDL` `AAudio` (`SDL_ANDROID_LOW_LATENCY_AUDIO=0`).
- **Phase 4 — Playable Controls, Input & Lifecycle Polish:** Dual Gamepad + Mouse & Keys overlay (trackpad box, sticky Shift/Ctrl, context sets, layout editor), hardware auto-handoff, fake-gamepad filter, instant blueprint paste, smart IME & ADPF.
- **Phase 5 — Final Audit, Thermal Endurance & Release:** 10–15 min sustained thermal/UPS/frametime soak, clean-clone CI test, secret/license audit, `README.md` + `HANDOFF.md`, tag verified release on `main`.
