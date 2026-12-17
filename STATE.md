# STATE.md — factorio-android
Active Phase: Phase 0 — Deep Research Gate (HARD STOP: do NOT start Phase 1 in this chat)
Next: Verify Factorio Linux arm64 binary availability/ELF requirements, inspect local Termux/Android 17 constraints, and begin primary-source survey of prior art and candidate leads.
Stop When: Phase 0 Go/No-Go verdict + evidence-backed architecture options (covering ELF/libc, graphics for Adreno + Mali, windowing/input/audio, and maintainability) are delivered and signed off by owner.

## Setup, Targets & Pins
- **Repo:** `~/factorio-android` (branch `dev`, default `main`) = `https://github.com/cozmicat123/factorio-android`
- **Pack output:** `/sdcard/Download/pack-factorio-android.txt` (generated via `./pack.sh`)
- **Dev machine:** OnePlus 12 (`CPH2573`), YAAP Vanilla Android 17 (no GApps), unrooted Termux-only, 27W TEC cooler.
- **Project target:** Public — unrooted Android `arm64` devices (Adreno, Mali, etc.), fully playable Factorio (at par with or better than PocketFoundry), zero `proot`/VM overhead.
- **Upstream / Reference Pins:** None locked yet (Phase 0).

## Unverified Candidate Leads (Owner Awareness Only — NOT Decisions)
Evaluate, replace, or discard strictly on Phase 0 primary evidence:
- **Libc / ELF / Loader leads:** `Yarpopcat08/BionicExtras`, `patchelf`, `MojoLauncher/mojoexec`, `PocketFoundry` (glibc + libhybris + Termux:X11 reference).
- **Windowing / Input / Graphics leads:** `MojoLauncher/MojoSDL`, `MojoLauncher/glfw`, `MojoLauncher/LTW` (broad GPU / Mali relevance), upstream Mesa `freedreno` & `zink` (`android_stub`), `MJLauncher justicia-h2` APK prebuilts, `Banners-AIO` Turnip.
- **Existing owner reference data:** `cozmicat123/turnip-audit-a750` (Adreno 750 / Turnip reports; reuse only what is directly relevant).
- **Maintenance idea (unverified suggestion):** Submodule upstream repos + clean minimal declarative patches to avoid hardcoding and AI bloat.

## Locked Architecture & Invariants
- None yet (filled only after Phase 0 Go verdict with exact source/report citations).

## File Map (compact)
- `AGENTS.md`: Project rules, hard gates, and owner Termux workflow.
- `STATE.md`: Single rolling project memory (target <= 80–100 lines).
- `pack.sh`: Generates `/sdcard/Download/pack-factorio-android.txt` handoff bundle.
- `run.sh`: Fail-safe command runner logging to `/sdcard/Download/out-factorio-android.txt`.

## Decision Log & Dead Ends (do not retry failed paths)
| Decision | Why (with evidence) | Dead Ends Ruled Out |
| --- | --- | --- |
| — | Pending Phase 0 | `proot` / VM / container overhead (hard constraint) |

## Verified Facts (checked on source/device — do not re-research)
- None yet (Phase 0).

## Milestones & Open Items
- [ ] Phase 0: Deep Research Gate & Go/No-Go Verdict
- [ ] Phase 1+: Defined after Phase 0 sign-off
- **Open items / Untested:** Factorio Linux `arm64` binary availability & exact ELF/GL/SDL/audio requirements; Android 17 unrooted linker/SELinux/seccomp limits; Adreno + Mali graphics path parity; zero-proot launch/packaging UX.

## Log
- 2026-12-18: Repo initialized (pre-Phase 0 neutral bootstrap).
