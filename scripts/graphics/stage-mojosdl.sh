#!/usr/bin/env bash
set -euo pipefail

SRC_DIR="$(cd "${1:?usage: stage-mojosdl.sh <src_dir> <patch_dir> <dst_dir>}" && pwd)"
PATCH_DIR="$(cd "${2:?missing patch_dir}" && pwd)"
DST_DIR="${3:?missing dst_dir}"

SRC_HEAD="$(git -C "${SRC_DIR}" rev-parse HEAD 2>/dev/null || echo no-git)"
PATCH_FILES=()
if [ -d "${PATCH_DIR}" ]; then
    while IFS= read -r p; do
        PATCH_FILES+=("${p}")
    done < <(find "${PATCH_DIR}" -maxdepth 1 -type f -name '*.patch' | sort)
fi

STAMP_INPUT="${SRC_HEAD}"
for p in "${PATCH_FILES[@]}"; do
    STAMP_INPUT+=$'\n'"$(sha256sum "${p}" | awk '{print $1}')"
done
STAMP="$(printf '%s' "${STAMP_INPUT}" | sha256sum | awk '{print $1}')"
STAMP_FILE="${DST_DIR}/.fa_patch_stamp"

if [ -f "${STAMP_FILE}" ] && [ "$(cat "${STAMP_FILE}")" = "${STAMP}" ]; then
    echo "stage-mojosdl: up-to-date (${STAMP:0:12})"
    exit 0
fi

rm -rf "${DST_DIR}"
mkdir -p "${DST_DIR}"
tar -C "${SRC_DIR}" --exclude=.git -cf - . | tar -C "${DST_DIR}" -xf -

if [ "${#PATCH_FILES[@]}" -gt 0 ]; then
    git -C "${DST_DIR}" init -q
    for p in "${PATCH_FILES[@]}"; do
        echo "stage-mojosdl: applying $(basename "${p}")"
        git -C "${DST_DIR}" apply --whitespace=nowarn "${p}"
    done
    rm -rf "${DST_DIR}/.git"
fi

printf '%s\n' "${STAMP}" > "${STAMP_FILE}"
echo "stage-mojosdl: staged cleanly (${STAMP:0:12})"
