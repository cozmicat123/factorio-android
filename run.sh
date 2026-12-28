#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -lt 3 ] || [ "$2" != "--" ]; then
  echo "Usage: ./run.sh <run-name> -- <command...>" >&2
  exit 2
fi

RUN_NAME="$1"
shift 2

if ! [[ "${RUN_NAME}" =~ ^[A-Za-z0-9._-]+$ ]]; then
  echo "ERROR: run-name must match [A-Za-z0-9._-]+ (got: ${RUN_NAME})" >&2
  exit 2
fi

ROOT="$(cd "$(dirname "$0")" && pwd)"
PROJECT="$(basename "$ROOT")"
DL_DIR="${HOME}/storage/downloads"
DL_PREFIX="out-${PROJECT}"
LOG_DIR="${ROOT}/.cache"
CHUNK_MAX_BYTES="${RUN_CHUNK_BYTES:-180000}"

mkdir -p "${LOG_DIR}"
LOG="${LOG_DIR}/${RUN_NAME}.txt"
rm -f "${LOG}" "${LOG_DIR}/${DL_PREFIX}.txt" "${LOG_DIR}/${DL_PREFIX}-part"*.txt
if [ -d "${DL_DIR}" ]; then
  rm -f "${DL_DIR}/${DL_PREFIX}.txt" "${DL_DIR}/${DL_PREFIX}-part"*.txt
fi

exec 3>&1 4>&2
START_TS="$(date +%s)"
TICKER_PID=""

(
  spid=""
  trap 'kill "${spid:-}" 2>/dev/null || true; exit 0' TERM INT
  while true; do
    sleep 20 &
    spid=$!
    wait "$spid" || break
    ELAPSED=$(( $(date +%s) - START_TS ))
    printf '[%s] still running: %s (%ds elapsed)...\n' "$(date +%H:%M:%S)" "${RUN_NAME}" "${ELAPSED}" >&3
  done
) </dev/null &
TICKER_PID=$!

finish() {
  local rc=$?
  local py_rc=0
  set +e
  trap - EXIT INT TERM
  if [ -n "${TICKER_PID:-}" ]; then
    kill "${TICKER_PID}" 2>/dev/null || true
    wait "${TICKER_PID}" 2>/dev/null || true
  fi
  exec 1>&3 2>&4
  printf '\nFINAL_EXIT_CODE=%d\n' "${rc}" >> "${LOG}"

  python3 - "${LOG}" "${DL_DIR}" "${DL_PREFIX}" "${RUN_NAME}" "${CHUNK_MAX_BYTES}" "${rc}" <<'PYEOF' || py_rc=$?
import hashlib, os, sys

log_path, dl_dir, dl_prefix, run_name, max_bytes_s, rc_s = sys.argv[1:7]
max_bytes = int(max_bytes_s)
rc = int(rc_s)

with open(log_path, "rb") as f:
    raw = f.read()

full_sha = hashlib.sha256(raw).hexdigest()
lines = raw.splitlines(keepends=True)
total_lines = len(lines)
total_bytes = len(raw)

chunks = []
cur = []
cur_bytes = 0
start_line = 1
for idx, ln in enumerate(lines, 1):
    if cur and cur_bytes + len(ln) > max_bytes:
        chunks.append((start_line, idx - 1, b"".join(cur)))
        cur = [ln]
        cur_bytes = len(ln)
        start_line = idx
    else:
        cur.append(ln)
        cur_bytes += len(ln)
if cur or not chunks:
    chunks.append((start_line, total_lines, b"".join(cur)))

n_parts = len(chunks)
out_dir = dl_dir if os.path.isdir(dl_dir) else os.path.dirname(log_path)
for name in os.listdir(out_dir):
    if name == f"{dl_prefix}.txt" or (name.startswith(f"{dl_prefix}-part") and name.endswith(".txt")):
        try:
            os.remove(os.path.join(out_dir, name))
        except OSError:
            pass

written = []
for part_idx, (l_start, l_end, payload) in enumerate(chunks, 1):
    fname = f"{dl_prefix}.txt" if n_parts == 1 else f"{dl_prefix}-part{part_idx}of{n_parts}.txt"
    fpath = os.path.join(out_dir, fname)
    part_sha = hashlib.sha256(payload).hexdigest()
    header = (
        f"<<<PART {part_idx}/{n_parts} | run={run_name} | lines={l_start}-{l_end}/{total_lines} "
        f"| part_bytes={len(payload)}/{total_bytes} | truncated=NO>>>\n"
    ).encode()
    footer = (
        f"\n<<<END_OF_PART {part_idx}/{n_parts} | file={fname} | run={run_name} "
        f"| lines={l_start}-{l_end}/{total_lines} | part_sha256={part_sha} | full_sha256={full_sha}>>>\n"
    ).encode()
    with open(fpath, "wb") as out:
        out.write(header)
        out.write(payload)
        out.write(footer)
    written.append(fname)

if os.path.isdir(dl_dir):
    attach_list = ", ".join(f"/sdcard/Download/{w}" for w in written)
    print(f"DONE (exit={rc}) | parts={n_parts} | lines={total_lines} | bytes={total_bytes} | full_sha256={full_sha}")
    print(f"Attach: {attach_list}")
else:
    print(f"DONE (exit={rc}) | parts={n_parts} | dir={out_dir} | files={written} | full_sha256={full_sha}")
PYEOF

  if [ "${rc}" -eq 0 ] && [ "${py_rc}" -ne 0 ]; then
    rc="${py_rc}"
  fi
  exit "${rc}"
}
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

printf '[%s] START: %s\n' "$(date +%H:%M:%S)" "${RUN_NAME}" >&3
exec >"${LOG}" 2>&1
printf '=== RUN: %s | UTC: %s ===\n' "${RUN_NAME}" "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
"$@" 3>&- 4>&-
