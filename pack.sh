#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
KIT_DIR="${AGENT_KIT_DIR:-${HOME}/templates/agent-kit}"
MODE=""
PROJECT=""
EXPLICIT_PROJECT=0

while [ "$#" -gt 0 ]; do
  case "$1" in
    -m|--mode)
      [ "$#" -ge 2 ] || { echo "ERROR: $1 requires a playbook name" >&2; exit 2; }
      MODE="$2"
      shift 2
      ;;
    -p|--project)
      [ "$#" -ge 2 ] || { echo "ERROR: $1 requires a project name" >&2; exit 2; }
      PROJECT="$2"
      EXPLICIT_PROJECT=1
      shift 2
      ;;
    -h|--help)
      echo "Usage: ./pack.sh [-m|--mode <bugfix|audit|sync>] [-p|--project <name>]"
      exit 0
      ;;
    -*)
      echo "ERROR: unknown option: $1" >&2
      exit 2
      ;;
    *)
      if [ -z "${PROJECT}" ]; then
        PROJECT="$1"
        shift
      else
        echo "ERROR: unexpected argument: $1" >&2
        exit 2
      fi
      ;;
  esac
done

if [ -n "${PROJECT}" ] && [ "${EXPLICIT_PROJECT}" -eq 0 ] && [ -z "${MODE}" ] && [ -f "${KIT_DIR}/playbooks/${PROJECT}.md" ]; then
  echo "ERROR: '${PROJECT}' matches a playbook name; use '-m ${PROJECT}' for playbook mode or '-p ${PROJECT}' for project name." >&2
  exit 2
fi

PROJECT="${PROJECT:-$(basename "$ROOT")}"
PACK_NAME="pack-${PROJECT}.txt"
OUT_LOCAL="${ROOT}/${PACK_NAME}"
DL_DIR="${HOME}/storage/downloads"

for f in AGENTS.md STATE.md; do
  if [ ! -f "${ROOT}/${f}" ]; then
    echo "ERROR: missing ${ROOT}/${f}" >&2
    exit 1
  fi
done

PLAYBOOK_FILE=""
if [ -n "${MODE}" ]; then
  if ! [[ "${MODE}" =~ ^[A-Za-z0-9._-]+$ ]]; then
    echo "ERROR: invalid mode name: ${MODE}" >&2
    exit 2
  fi
  PLAYBOOK_FILE="${KIT_DIR}/playbooks/${MODE}.md"
  if [ ! -f "${PLAYBOOK_FILE}" ]; then
    echo "ERROR: playbook not found: ${PLAYBOOK_FILE}" >&2
    if [ -d "${KIT_DIR}/playbooks" ]; then
      AVAIL=""
      for pb in "${KIT_DIR}/playbooks"/*.md; do
        [ -f "${pb}" ] || continue
        AVAIL="${AVAIL} $(basename "${pb}" .md)"
      done
      [ -n "${AVAIL}" ] && echo "Available modes:${AVAIL}" >&2
    fi
    exit 1
  fi
fi

AGENTS_WORDS="$(wc -w < "${ROOT}/AGENTS.md" | tr -d ' ')"
if [ "${AGENTS_WORDS}" -gt 750 ]; then
  echo "WARN: AGENTS.md is ${AGENTS_WORDS} words (target <= 750W); prune before next phase." >&2
fi

STATE_LINES="$(wc -l < "${ROOT}/STATE.md" | tr -d ' ')"
if [ "${STATE_LINES}" -gt 100 ]; then
  echo "WARN: STATE.md is ${STATE_LINES} lines (target <= 80-100); compact or move pinned specs to KNOWLEDGE.md." >&2
fi

if [ -f "${ROOT}/KNOWLEDGE.md" ]; then
  KNOWLEDGE_LINES="$(wc -l < "${ROOT}/KNOWLEDGE.md" | tr -d ' ')"
  if [ "${KNOWLEDGE_LINES}" -gt 200 ]; then
    echo "WARN: KNOWLEDGE.md is ${KNOWLEDGE_LINES} lines (target <= 200); split subsystems into docs/<area>.md from ~/templates/agent-kit/SUBSYSTEM-DOC.md." >&2
  fi
fi

if command -v git >/dev/null 2>&1 && git -C "${ROOT}" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  CHECK_FILES=(AGENTS.md STATE.md)
  [ -f "${ROOT}/KNOWLEDGE.md" ] && CHECK_FILES+=(KNOWLEDGE.md)
  [ -d "${ROOT}/docs" ] && CHECK_FILES+=(docs)
  DIRTY_DOCS="$(git -C "${ROOT}" status --porcelain -- "${CHECK_FILES[@]}" 2>/dev/null || true)"
  if [ -n "${DIRTY_DOCS}" ]; then
    echo "WARN: uncommitted changes in ${CHECK_FILES[*]} — commit before final handoff." >&2
  fi
fi

TMP_FILE="${ROOT}/.pack.tmp.$$"
trap 'rm -f "${TMP_FILE}"' EXIT

{
  printf '<<<BEGIN_OF_PACK: %s | project=%s | mode=%s | utc=%s>>>\n\n' \
    "${PACK_NAME}" "${PROJECT}" "${MODE:-standard}" "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  for f in AGENTS.md STATE.md; do
    LINES="$(wc -l < "${ROOT}/${f}" | tr -d ' ')"
    FSHA="$(sha256sum "${ROOT}/${f}" | awk '{print $1}')"
    printf '=== FILE: %s | LINES: %s | SHA256: %s ===\n' "${f}" "${LINES}" "${FSHA}"
    cat "${ROOT}/${f}"
    printf '\n=== END FILE: %s (LINES: %s) ===\n\n' "${f}" "${LINES}"
  done
  if [ -n "${PLAYBOOK_FILE}" ]; then
    cat "${PLAYBOOK_FILE}"
    printf '\n'
  fi
  if [ -n "${MODE}" ]; then
    cat <<GATE
=== SESSION RECENCY LOCK ===
1. On "start", echo the exact sha256 from END_OF_PACK and execute ACTIVE PLAYBOOK (${MODE}) scoped to the user's request.
2. Live evidence outranks docs, training memory, and user hypotheses; reuse VERIFIED (pin) facts unless the pin changed or live output conflicts; run a read-only inspect turn before editing unseen state, route big/long commands via ./run.sh, and edit working files only for an explicit requirement or verified failure witness (NO VERIFIED DEFECTS + checks passed/untested is valid).
3. When the playbook finishes, emit one closing command to update STATE.md (and touched cold docs), commit/push if git-backed, and run ./pack.sh; treat casual boundary replies as DONE unless literal "OVERRIDE PHASE STOP".
=== END SESSION RECENCY LOCK ===
GATE
  else
    cat <<'GATE'
=== SESSION RECENCY LOCK ===
1. On "start", echo the exact sha256 from END_OF_PACK and work only on STATE.md "Active Phase" / "Next" until "Stop When" is met.
2. Live evidence outranks docs, training memory, and user hypotheses; reuse VERIFIED (pin) facts unless the pin changed or live output conflicts; run a read-only inspect turn before editing unseen state, route big/long commands via ./run.sh, and edit working files only for an explicit requirement or verified failure witness (NO VERIFIED DEFECTS + checks passed/untested is valid).
3. When "Stop When" is met, emit one closing command to update STATE.md (and touched cold docs), commit/push if git-backed, and run ./pack.sh; treat casual boundary replies as DONE unless literal "OVERRIDE PHASE STOP".
=== END SESSION RECENCY LOCK ===
GATE
  fi
} > "${TMP_FILE}"

PACK_SHA="$(sha256sum "${TMP_FILE}" | awk '{print $1}')"
printf '<<<END_OF_PACK: %s | sha256=%s>>>\n' "${PACK_NAME}" "${PACK_SHA}" >> "${TMP_FILE}"

mv -f "${TMP_FILE}" "${OUT_LOCAL}"

if [ -d "${DL_DIR}" ]; then
  rm -f "${DL_DIR}/${PACK_NAME}"
  cp "${OUT_LOCAL}" "${DL_DIR}/${PACK_NAME}"
  echo "Packed (${MODE:-standard}): ${DL_DIR}/${PACK_NAME} | sha256=${PACK_SHA}"
else
  echo "Packed locally (${MODE:-standard}): ${OUT_LOCAL} | sha256=${PACK_SHA}"
  echo "WARN: ${DL_DIR} not found (run termux-setup-storage to enable /sdcard/Download copy)." >&2
fi
