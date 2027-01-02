#!/usr/bin/env bash
set -euo pipefail

# =============================================================================
# Tính tag phiên bản phát hành SemVer bất biến kế tiếp cho nhánh main.
#
# Quy tắc đánh số phiên bản (tuân thủ Immutable Tag Policy):
#   1. Chỉ xét các tag phát hành ổn định dạng `vMAJOR.MINOR.PATCH` (bỏ qua pre-release
#      như `v0.3.0-s3-14` khi tính nền phiên bản, nhưng vẫn kiểm tra tránh trùng tên).
#   2. Nếu commit đích đã có sẵn tag ổn định `vMAJOR.MINOR.PATCH` trỏ trực tiếp vào nó,
#      trả lại chính tag đó với `ALREADY_TAGGED=true` (idempotent khi chạy lại CI).
#   3. Nếu PR gộp vào `main` xuất phát từ nhánh `sprint-<N>` với `MAJOR == 0` và
#      `N > MINOR` hiện tại: nâng lên `v0.<N>.0` (ví dụ `v0.3.0` + `sprint-4` -> `v0.4.0`).
#   4. Mọi trường hợp merge khác vào `main` (gộp bổ sung cùng sprint, hotfix, hoặc
#      `MAJOR >= 1`): tăng patch `vMAJOR.MINOR.(PATCH + 1)` (ví dụ `v0.3.0` -> `v0.3.1`).
#   5. Vòng kiểm tra chống trùng: nếu tag ứng viên đã tồn tại trong Git (trên commit khác),
#      tự động tăng PATCH cho tới khi chọn được tag chưa từng tồn tại.
# =============================================================================

REPO_DIR="."
COMMIT_REF="HEAD"
SOURCE_BRANCH=""

require_opt_arg() {
  local opt="$1"
  local argc="$2"
  if [ "$argc" -lt 2 ]; then
    echo "ERROR: Thiếu giá trị cho tham số ${opt}." >&2
    exit 1
  fi
}

while [ $# -gt 0 ]; do
  case "$1" in
    --repo-dir) require_opt_arg "$1" "$#"; REPO_DIR="$2"; shift 2 ;;
    --commit) require_opt_arg "$1" "$#"; COMMIT_REF="$2"; shift 2 ;;
    --source-branch) require_opt_arg "$1" "$#"; SOURCE_BRANCH="$2"; shift 2 ;;
    -h|--help)
      cat <<EOF
Cách dùng:
  $0 [--repo-dir <dir>] [--commit <git-ref>] [--source-branch <branch-name>]

Đầu ra (stdout, KEY=VALUE):
  RELEASE_TAG=vX.Y.Z
  PREVIOUS_TAG=vA.B.C
  ALREADY_TAGGED=true|false
  SOURCE_BRANCH=<detected-or-provided>
EOF
      exit 0
      ;;
    *)
      echo "ERROR: Tham số không hợp lệ: $1" >&2
      exit 1
      ;;
  esac
done

COMMIT_SHA="$(git -C "$REPO_DIR" rev-parse --verify "${COMMIT_REF}^{commit}")"

# Thu thập toàn bộ tag hiện có và tách danh sách tag ổn định vMAJOR.MINOR.PATCH
declare -A ALL_TAGS=()
STABLE_TUPLES=()

while IFS= read -r tag; do
  tag="${tag%$'\r'}"
  [ -n "$tag" ] || continue
  ALL_TAGS["$tag"]=1
  if [[ "$tag" =~ ^v([0-9]+)\.([0-9]+)\.([0-9]+)$ ]]; then
    STABLE_TUPLES+=("$((10#${BASH_REMATCH[1]})).$((10#${BASH_REMATCH[2]})).$((10#${BASH_REMATCH[3]})):${tag}")
  fi
done < <(git -C "$REPO_DIR" tag -l)

SORTED_STABLE_TAGS=()
if [ "${#STABLE_TUPLES[@]}" -gt 0 ]; then
  while IFS= read -r entry; do
    [ -n "$entry" ] || continue
    SORTED_STABLE_TAGS+=("${entry#*:}")
  done < <(printf '%s\n' "${STABLE_TUPLES[@]}" | sort -t. -k1,1n -k2,2n -k3,3n)
fi

# Tự nhận diện nhánh nguồn từ thông điệp commit gộp PR nếu caller không truyền --source-branch
if [ -z "$SOURCE_BRANCH" ]; then
  COMMIT_SUBJECT="$(git -C "$REPO_DIR" log -1 --format=%s "$COMMIT_SHA" | tr -d '\r')"
  if [[ "$COMMIT_SUBJECT" =~ ^Merge\ pull\ request\ #[0-9]+\ from\ [^/]+/([^[:space:]]+) ]]; then
    SOURCE_BRANCH="${BASH_REMATCH[1]}"
  elif [[ "$COMMIT_SUBJECT" =~ ^Merge\ branch\ \'([^\']+)\' ]]; then
    SOURCE_BRANCH="${BASH_REMATCH[1]}"
  fi
fi

# 1. Kiểm tra idempotent: commit đích đã có sẵn tag ổn định vMAJOR.MINOR.PATCH chưa
EXISTING_ON_COMMIT_TUPLES=()
while IFS= read -r tag; do
  tag="${tag%$'\r'}"
  [ -n "$tag" ] || continue
  if [[ "$tag" =~ ^v([0-9]+)\.([0-9]+)\.([0-9]+)$ ]]; then
    EXISTING_ON_COMMIT_TUPLES+=("$((10#${BASH_REMATCH[1]})).$((10#${BASH_REMATCH[2]})).$((10#${BASH_REMATCH[3]})):${tag}")
  fi
done < <(git -C "$REPO_DIR" tag --points-at "$COMMIT_SHA")

if [ "${#EXISTING_ON_COMMIT_TUPLES[@]}" -gt 0 ]; then
  EXISTING_TAG="$(printf '%s\n' "${EXISTING_ON_COMMIT_TUPLES[@]}" | sort -t. -k1,1n -k2,2n -k3,3n | tail -n 1)"
  EXISTING_TAG="${EXISTING_TAG#*:}"
  PREV_TAG=""
  for t in "${SORTED_STABLE_TAGS[@]}"; do
    if [ "$t" = "$EXISTING_TAG" ]; then
      break
    fi
    PREV_TAG="$t"
  done
  printf 'RELEASE_TAG=%s\n' "$EXISTING_TAG"
  printf 'PREVIOUS_TAG=%s\n' "$PREV_TAG"
  printf 'ALREADY_TAGGED=true\n'
  printf 'SOURCE_BRANCH=%s\n' "$SOURCE_BRANCH"
  exit 0
fi

# 2. Tính phiên bản ứng viên kế tiếp
LATEST_TAG=""
LATEST_MAJOR=0
LATEST_MINOR=0
LATEST_PATCH=0
HAS_STABLE=0

if [ "${#SORTED_STABLE_TAGS[@]}" -gt 0 ]; then
  HAS_STABLE=1
  LATEST_TAG="${SORTED_STABLE_TAGS[$((${#SORTED_STABLE_TAGS[@]} - 1))]}"
  if [[ "$LATEST_TAG" =~ ^v([0-9]+)\.([0-9]+)\.([0-9]+)$ ]]; then
    LATEST_MAJOR=$((10#${BASH_REMATCH[1]}))
    LATEST_MINOR=$((10#${BASH_REMATCH[2]}))
    LATEST_PATCH=$((10#${BASH_REMATCH[3]}))
  fi
fi

SPRINT_NUM=""
if [[ "$SOURCE_BRANCH" =~ ^sprint-([0-9]+)$ ]]; then
  SPRINT_NUM=$((10#${BASH_REMATCH[1]}))
fi

if [ "$HAS_STABLE" -eq 0 ]; then
  if [ -n "$SPRINT_NUM" ] && [ "$SPRINT_NUM" -ge 1 ]; then
    CAND_MAJOR=0
    CAND_MINOR="$SPRINT_NUM"
    CAND_PATCH=0
  else
    CAND_MAJOR=0
    CAND_MINOR=1
    CAND_PATCH=0
  fi
else
  if [ -n "$SPRINT_NUM" ] && [ "$LATEST_MAJOR" -eq 0 ] && [ "$SPRINT_NUM" -gt "$LATEST_MINOR" ]; then
    CAND_MAJOR=0
    CAND_MINOR="$SPRINT_NUM"
    CAND_PATCH=0
  else
    CAND_MAJOR="$LATEST_MAJOR"
    CAND_MINOR="$LATEST_MINOR"
    CAND_PATCH=$((LATEST_PATCH + 1))
  fi
fi

# 3. Chống trùng tuyệt đối với mọi tag đã tồn tại (kể cả tag ngoài thứ tự)
while [ -n "${ALL_TAGS["v${CAND_MAJOR}.${CAND_MINOR}.${CAND_PATCH}"]:-}" ]; do
  CAND_PATCH=$((CAND_PATCH + 1))
done

RELEASE_TAG="v${CAND_MAJOR}.${CAND_MINOR}.${CAND_PATCH}"

printf 'RELEASE_TAG=%s\n' "$RELEASE_TAG"
printf 'PREVIOUS_TAG=%s\n' "$LATEST_TAG"
printf 'ALREADY_TAGGED=false\n'
printf 'SOURCE_BRANCH=%s\n' "$SOURCE_BRANCH"
