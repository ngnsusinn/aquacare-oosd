#!/usr/bin/env bash
set -euo pipefail

# =============================================================================
# Script triển khai và cập nhật hệ thống AquaCare trên VPS Ubuntu (S3-14)
# Mặc định PULL toàn bộ image dựng sẵn từ GHCR (GitHub Actions), KHÔNG build trên VPS.
#
# Bảo đảm tính nhất quán & an toàn rollback:
#   - Cấu hình Compose/Kong/Mosquitto, SQL Flyway và Docker images LUÔN dùng
#     cùng một Git revision (đối chiếu cả Git ref và label OCI org.opencontainers.image.revision).
#   - Trước khi chuyển revision hoặc áp migration, chạy Flyway validate (read-only)
#     trên SQL của revision đích để CHẶN rollback nếu schema CSDL không tương thích.
#   - Chỉ ghi IMAGE_TAG mới vào vps.env SAU KHI toàn bộ bước kiểm tra, khởi chạy
#     và xác minh healthy thành công.
# =============================================================================

# Các biến trạng thái dùng trong trap EXIT phải ở phạm vi toàn cục (không khai báo local trong main)
REPO_ROOT=""
ORIG_HEAD=""
ORIG_BRANCH=""
TMP_ROOT=""
STAGE_DIR=""
REPO_SWITCHED=0
FF_MERGED=0
STACK_TOUCHED=0

main() {
  local SCRIPT_DIR
  SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
  REPO_ROOT="$(cd "${SCRIPT_DIR}/../../.." && pwd)"

  local VPS_ENV_FILE="${VPS_ENV_FILE:-/etc/aquacare/vps.env}"
  local MIGRATION_ENV_FILE="${MIGRATION_ENV_FILE:-/etc/aquacare/migration.env}"
  local DO_UPDATE=0
  local SKIP_MIGRATE=0
  local SKIP_PULL=0
  local LOCAL_BUILD=0
  local TAG_OVERRIDE=""
  local REVISION_OVERRIDE=""

  while [ $# -gt 0 ]; do
    case "$1" in
      --update) DO_UPDATE=1; shift ;;
      --tag) TAG_OVERRIDE="$2"; shift 2 ;;
      --revision) REVISION_OVERRIDE="$2"; shift 2 ;;
      --env-file) VPS_ENV_FILE="$2"; shift 2 ;;
      --migration-env) MIGRATION_ENV_FILE="$2"; shift 2 ;;
      --skip-migrate) SKIP_MIGRATE=1; shift ;;
      --skip-pull) SKIP_PULL=1; shift ;;
      --local-build) LOCAL_BUILD=1; shift ;;
      -h|--help)
        cat <<EOF
Cách dùng:
  sudo $0 [--update] [--tag <version-tag>] [--revision <git-ref>] [--env-file /etc/aquacare/vps.env] [--migration-env /etc/aquacare/migration.env] [--skip-migrate] [--skip-pull] [--local-build]

Ví dụ:
  sudo $0                           # Pull tag đang cấu hình trong vps.env và chạy cùng đúng revision
  sudo $0 --update --tag v0.3.0-rc1 # Fetch Git + đồng bộ cấu hình/SQL/image đúng phiên bản v0.3.0-rc1
  sudo $0 --tag sha-1a2b3c4         # Rollback đồng bộ cấu hình, SQL và image về commit 1a2b3c4 (tự chặn nếu schema không tương thích)
EOF
        exit 0
        ;;
      *)
        echo "ERROR: Tham số không hợp lệ: $1" >&2
        exit 1
        ;;
    esac
  done

  if [ ! -f "$VPS_ENV_FILE" ]; then
    echo "ERROR: Không tìm thấy file cấu hình VPS: ${VPS_ENV_FILE}" >&2
    exit 1
  fi

  if [ -n "$TAG_OVERRIDE" ] && ! printf '%s' "$TAG_OVERRIDE" | grep -Eq '^[A-Za-z0-9._-]+$'; then
    echo "ERROR: Giá trị --tag không hợp lệ: '${TAG_OVERRIDE}'" >&2
    exit 1
  fi

  cd "$REPO_ROOT"

  if ! git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    echo "ERROR: ${REPO_ROOT} không phải thư mục Git hợp lệ." >&2
    exit 1
  fi

  ORIG_HEAD="$(git rev-parse HEAD)"
  ORIG_BRANCH="$(git symbolic-ref --quiet --short HEAD || true)"

  TMP_ROOT="$(mktemp -d)"

  # Lưu bản sao validator & migrate.sh hiện tại vào TMP_ROOT để kể cả khi rollback về
  # commit cũ hơn, các cơ chế kiểm tra tương thích schema và bảo mật vẫn hoạt động đầy đủ.
  mkdir -p "${TMP_ROOT}/scripts"
  cp "${SCRIPT_DIR}/validate-env.sh" "${TMP_ROOT}/scripts/validate-env.sh"
  cp "${SCRIPT_DIR}/migrate.sh" "${TMP_ROOT}/scripts/migrate.sh"
  local VALIDATOR_SCRIPT="${TMP_ROOT}/scripts/validate-env.sh"
  local MIGRATE_SCRIPT="${TMP_ROOT}/scripts/migrate.sh"

  cleanup() {
    local rc=$?
    if [ -n "${STAGE_DIR:-}" ] && [ -d "${STAGE_DIR}" ]; then
      git -C "${REPO_ROOT}" worktree remove --force "${STAGE_DIR}" >/dev/null 2>&1 || rm -rf "${STAGE_DIR}"
      STAGE_DIR=""
    fi
    # Nếu lỗi xảy ra sau khi chuyển REPO_ROOT nhưng trước khi chạy `compose up`, khôi phục lại revision cũ
    if [ "$rc" -ne 0 ] && [ "${REPO_SWITCHED:-0}" -eq 1 ] && [ "${STACK_TOUCHED:-0}" -eq 0 ]; then
      echo "Đang khôi phục thư mục Git về revision trước đó..." >&2
      if [ "${FF_MERGED:-0}" -eq 1 ] && [ -n "${ORIG_BRANCH:-}" ]; then
        git -C "${REPO_ROOT}" reset -q --hard "${ORIG_HEAD}" >/dev/null 2>&1 || true
      elif [ -n "${ORIG_BRANCH:-}" ]; then
        git -C "${REPO_ROOT}" checkout -q "${ORIG_BRANCH}" >/dev/null 2>&1 || git -C "${REPO_ROOT}" checkout -q --detach "${ORIG_HEAD}" >/dev/null 2>&1 || true
      else
        git -C "${REPO_ROOT}" checkout -q --detach "${ORIG_HEAD}" >/dev/null 2>&1 || true
      fi
    fi
    if [ -n "${TMP_ROOT:-}" ] && [ -d "${TMP_ROOT}" ]; then
      rm -rf "${TMP_ROOT}"
    fi
    if [ -n "${REPO_ROOT:-}" ] && [ -d "${REPO_ROOT}" ]; then
      git -C "${REPO_ROOT}" worktree prune >/dev/null 2>&1 || true
    fi
  }
  trap cleanup EXIT

  to_tool_path() {
    local p="$1"
    if command -v cygpath >/dev/null 2>&1; then
      cygpath -m "$p"
    else
      printf '%s' "$p"
    fi
  }

  read_env_val() {
    local key="$1"
    local line k val found=""
    while IFS= read -r line || [ -n "$line" ]; do
      line="${line%$'\r'}"
      if [[ "$line" =~ ^[[:space:]]*$ ]] || [[ "$line" =~ ^[[:space:]]*# ]]; then
        continue
      fi
      if [[ "$line" != *"="* ]]; then
        continue
      fi
      k="${line%%=*}"
      val="${line#*=}"
      k="${k#export }"
      k="$(printf '%s' "$k" | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')"
      if [ "$k" != "$key" ]; then
        continue
      fi
      val="${val#"${val%%[![:space:]]*}"}"
      if [[ "$val" =~ ^\"(([^\"\\]|\\.)*)\"([[:space:]]*(#.*)?)?$ ]]; then
        val="${BASH_REMATCH[1]}"
      elif [[ "$val" =~ ^\'([^\']*)\'([[:space:]]*(#.*)?)?$ ]]; then
        val="${BASH_REMATCH[1]}"
      else
        val="$(printf '%s' "$val" | sed -E 's/[[:space:]]+#.*$//; s/[[:space:]]+$//')"
      fi
      found="$val"
    done < "$VPS_ENV_FILE"
    printf '%s' "$found"
  }

  local DB_MODE IMAGE_REGISTRY_VAL ENV_IMAGE_TAG IMAGE_TAG_VAL
  DB_MODE="$(read_env_val DB_MODE)"
  IMAGE_REGISTRY_VAL="$(read_env_val IMAGE_REGISTRY)"
  IMAGE_REGISTRY_VAL="${IMAGE_REGISTRY_VAL:-ghcr.io/ngnsusinn}"
  ENV_IMAGE_TAG="$(read_env_val IMAGE_TAG)"
  IMAGE_TAG_VAL="${TAG_OVERRIDE:-$ENV_IMAGE_TAG}"
  IMAGE_TAG_VAL="${IMAGE_TAG_VAL:-latest}"

  ensure_clean_worktree() {
    if ! git diff --quiet || ! git diff --cached --quiet; then
      echo "ERROR: Thư mục Git ${REPO_ROOT} đang có thay đổi chưa commit. Hãy commit/stash/dọn sạch trước khi chuyển revision." >&2
      exit 1
    fi
  }

  resolve_git_ref_commit() {
    local ref="$1"
    local candidate resolved
    for candidate in \
      "refs/tags/${ref}^{commit}" \
      "refs/remotes/origin/${ref}^{commit}" \
      "refs/heads/${ref}^{commit}" \
      "${ref}^{commit}"
    do
      if resolved="$(git rev-parse --verify --quiet "$candidate" 2>/dev/null)"; then
        printf '%s' "$resolved"
        return 0
      fi
    done
    return 1
  }

  resolve_commit_from_tag() {
    local tag="$1"
    local sha_part resolved
    if [[ "$tag" =~ ^sha-([0-9a-fA-F]{7,40})$ ]]; then
      sha_part="${BASH_REMATCH[1]}"
      if resolved="$(git rev-parse --verify --quiet "${sha_part}^{commit}" 2>/dev/null)"; then
        printf '%s' "$resolved"
        return 0
      fi
      if [ "$DO_UPDATE" -eq 1 ]; then
        git fetch --quiet origin "$sha_part" >/dev/null 2>&1 || true
        if resolved="$(git rev-parse --verify --quiet "${sha_part}^{commit}" 2>/dev/null)"; then
          printf '%s' "$resolved"
          return 0
        fi
      fi
      return 2
    fi

    if resolved="$(git rev-parse --verify --quiet "refs/tags/${tag}^{commit}" 2>/dev/null)"; then
      printf '%s' "$resolved"
      return 0
    fi
    if [ "$DO_UPDATE" -eq 1 ] && resolved="$(git rev-parse --verify --quiet "refs/remotes/origin/${tag}^{commit}" 2>/dev/null)"; then
      printf '%s' "$resolved"
      return 0
    fi
    if resolved="$(git rev-parse --verify --quiet "refs/heads/${tag}^{commit}" 2>/dev/null)"; then
      printf '%s' "$resolved"
      return 0
    fi
    if resolved="$(git rev-parse --verify --quiet "refs/remotes/origin/${tag}^{commit}" 2>/dev/null)"; then
      printf '%s' "$resolved"
      return 0
    fi
    return 1
  }

  stage_revision_dir() {
    local target_commit="$1"
    if [ "$target_commit" = "$ORIG_HEAD" ]; then
      ACTIVE_DIR="$REPO_ROOT"
      return 0
    fi
    ensure_clean_worktree
    if [ -n "$STAGE_DIR" ] && [ -d "$STAGE_DIR" ]; then
      git -C "$REPO_ROOT" worktree remove --force "$STAGE_DIR" >/dev/null 2>&1 || rm -rf "$STAGE_DIR"
      STAGE_DIR=""
    fi
    STAGE_DIR="${TMP_ROOT}/stage-${target_commit:0:12}"
    git -C "$REPO_ROOT" worktree add --quiet --detach "$STAGE_DIR" "$target_commit"
    ACTIVE_DIR="$STAGE_DIR"
  }

  run_compose_in() {
    local work_dir="$1"
    shift
    local -a cmd=(
      docker compose
      --project-directory "$(to_tool_path "$work_dir")"
      --env-file "$(to_tool_path "$VPS_ENV_FILE")"
      -f "$(to_tool_path "${work_dir}/docker-compose.yml")"
      -f "$(to_tool_path "${work_dir}/docker-compose.vps.yml")"
    )
    if [ "$DB_MODE" = "vps" ]; then
      cmd+=(--profile local-db)
    fi
    if [ "$DB_MODE" = "external" ]; then
      IMAGE_TAG="$IMAGE_TAG_VAL" POSTGRES_PASSWORD="unused_when_external_db" "${cmd[@]}" "$@"
    else
      IMAGE_TAG="$IMAGE_TAG_VAL" "${cmd[@]}" "$@"
    fi
  }

  run_validation() {
    local compose_dir="$1"
    local -a validate_args=(
      --env-file "$VPS_ENV_FILE"
      --compose-dir "$compose_dir"
      --image-tag "$IMAGE_TAG_VAL"
      --check-certs
    )
    if [ "$SKIP_MIGRATE" -eq 0 ]; then
      validate_args+=(--migration-env "$MIGRATION_ENV_FILE")
    fi
    bash "$VALIDATOR_SCRIPT" "${validate_args[@]}"
  }

  inspect_images_revision() {
    local img_names=(
      aquacare-web
      aquacare-mqtt-broker
      aquacare-svc-identity
      aquacare-svc-pond-config
      aquacare-svc-iot-device
      aquacare-svc-commerce-ops
      aquacare-svc-notification
      aquacare-svc-feeding-vision
      aquacare-svc-ai-rag
    )
    local found_rev="" img full_ref rev
    for img in "${img_names[@]}"; do
      full_ref="${IMAGE_REGISTRY_VAL}/${img}:${IMAGE_TAG_VAL}"
      rev="$(docker image inspect -f '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$full_ref" 2>/dev/null | tr -d '\r' || true)"
      [ -z "$rev" ] && continue
      if [ -z "$found_rev" ]; then
        found_rev="$rev"
      elif [ "$found_rev" != "$rev" ]; then
        echo "ERROR: Các image của tag '${IMAGE_TAG_VAL}' không cùng Git revision (${found_rev} vs ${rev} ở ${img})." >&2
        return 2
      fi
    done
    printf '%s' "$found_rev"
    return 0
  }

  wait_container_healthy() {
    local container="$1"
    local timeout="${2:-180}"
    local elapsed=0
    local status=""
    while [ "$elapsed" -lt "$timeout" ]; do
      status="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else if .State.Running}}running{{else}}stopped{{end}}' "$container" 2>/dev/null | tr -d '\r' || echo missing)"
      if [ "$status" = "healthy" ]; then
        return 0
      fi
      if [ "$status" = "stopped" ] || [ "$status" = "missing" ]; then
        echo "ERROR: Container ${container} đã dừng (trạng thái: ${status}). Xem log: docker logs --tail 50 ${container}" >&2
        return 1
      fi
      sleep 3
      elapsed=$((elapsed + 3))
    done
    echo "ERROR: Hết thời gian chờ ${container} healthy (${timeout}s, hiện tại: ${status})." >&2
    return 1
  }

  persist_image_tag() {
    local new_tag="$1"
    if [ ! -w "$VPS_ENV_FILE" ]; then
      echo "Cảnh báo: Không có quyền ghi ${VPS_ENV_FILE}; bỏ qua lưu IMAGE_TAG=${new_tag}." >&2
      return 0
    fi
    local updated_tmp="${TMP_ROOT}/vps.env.updated"
    if grep -q '^[[:space:]]*IMAGE_TAG=' "$VPS_ENV_FILE"; then
      awk -v tag="$new_tag" '
        BEGIN { updated = 0 }
        /^[[:space:]]*IMAGE_TAG=/ && !updated {
          print "IMAGE_TAG=" tag
          updated = 1
          next
        }
        { print }
      ' "$VPS_ENV_FILE" > "$updated_tmp"
    else
      cat "$VPS_ENV_FILE" > "$updated_tmp"
      printf '\nIMAGE_TAG=%s\n' "$new_tag" >> "$updated_tmp"
    fi
    # Ghi đè nội dung trực tiếp để giữ nguyên inode, owner và quyền 0600 của vps.env
    cat "$updated_tmp" > "$VPS_ENV_FILE"
    echo "Đã lưu IMAGE_TAG=${new_tag} vào ${VPS_ENV_FILE} sau khi triển khai thành công."
  }

  # 1. Cập nhật refs/tags từ Git nếu bật --update (CHƯA đổi working tree)
  if [ "$DO_UPDATE" -eq 1 ]; then
    echo "=== [1/7] Tải danh sách nhánh & tag mới nhất từ Git (git fetch --tags --prune origin) ==="
    git fetch --tags --prune origin
  fi

  # 2. Xác định Git revision tương ứng cho cấu hình, SQL và image (CHƯA ghi vps.env)
  echo "=== [2/7] Xác định revision đồng bộ cho cấu hình, SQL và image (tag: ${IMAGE_TAG_VAL}) ==="
  local TARGET_COMMIT=""
  if [ -n "$REVISION_OVERRIDE" ]; then
    if ! TARGET_COMMIT="$(resolve_git_ref_commit "$REVISION_OVERRIDE")"; then
      echo "ERROR: Không tìm thấy Git revision '${REVISION_OVERRIDE}' trong repo cục bộ. Hãy chạy kèm --update." >&2
      exit 1
    fi
  elif [ "$LOCAL_BUILD" -eq 1 ]; then
    if [ "$DO_UPDATE" -eq 1 ] && [ -n "$ORIG_BRANCH" ] && git rev-parse --verify --quiet "refs/remotes/origin/${ORIG_BRANCH}^{commit}" >/dev/null 2>&1; then
      TARGET_COMMIT="$(git rev-parse "refs/remotes/origin/${ORIG_BRANCH}^{commit}")"
    else
      TARGET_COMMIT="$ORIG_HEAD"
    fi
  else
    local tag_rc=0
    TARGET_COMMIT="$(resolve_commit_from_tag "$IMAGE_TAG_VAL")" || tag_rc=$?
    if [ "$tag_rc" -eq 2 ]; then
      echo "ERROR: Không tìm thấy commit tương ứng với tag '${IMAGE_TAG_VAL}' trong repo Git. Hãy chạy kèm --update." >&2
      exit 1
    fi
  fi

  local ACTIVE_DIR="$REPO_ROOT"
  if [ -n "$TARGET_COMMIT" ] && [ "$TARGET_COMMIT" != "$ORIG_HEAD" ]; then
    stage_revision_dir "$TARGET_COMMIT"
  fi

  # 3. Kiểm tra chặt cấu hình env, 7 role DB, khóa JWT và chứng chỉ TLS trước khi kéo image / đụng repo
  echo "=== [3/7] Kiểm tra cấu hình môi trường & chứng chỉ TLS ==="
  run_validation "$ACTIVE_DIR"

  # 4. Kéo toàn bộ image dựng sẵn từ GHCR (không build trên VPS) và đối chiếu label revision
  if [ "$LOCAL_BUILD" -eq 1 ]; then
    echo "=== [4/7] Chế độ dự phòng --local-build: build image cục bộ ==="
    run_compose_in "$ACTIVE_DIR" build
  elif [ "$SKIP_PULL" -eq 0 ]; then
    echo "=== [4/7] Kéo Docker images từ ${IMAGE_REGISTRY_VAL} (tag: ${IMAGE_TAG_VAL}) ==="
    if ! run_compose_in "$ACTIVE_DIR" pull; then
      echo "" >&2
      echo "ERROR: Không kéo được image từ ${IMAGE_REGISTRY_VAL} với tag '${IMAGE_TAG_VAL}'." >&2
      echo "Kiểm tra lại:" >&2
      echo "  1. Workflow 'Publish Docker Images (GHCR)' trên GitHub Actions đã chạy thành công cho tag '${IMAGE_TAG_VAL}' chưa." >&2
      echo "  2. Nếu GHCR packages đang ở chế độ Private, đăng nhập 1 lần trên VPS:" >&2
      echo "     echo \"<GITHUB_PAT_read_packages>\" | sudo docker login ghcr.io -u <github_user> --password-stdin" >&2
      exit 1
    fi
  else
    echo "=== [4/7] Bỏ qua bước pull (--skip-pull) ==="
  fi

  if [ "$LOCAL_BUILD" -eq 0 ]; then
    local IMG_REV="" inspect_rc=0
    IMG_REV="$(inspect_images_revision)" || inspect_rc=$?
    if [ "$inspect_rc" -ne 0 ]; then
      exit 1
    fi

    if [ -n "$IMG_REV" ]; then
      local IMG_COMMIT=""
      if ! IMG_COMMIT="$(git rev-parse --verify --quiet "${IMG_REV}^{commit}" 2>/dev/null)"; then
        git fetch --quiet --tags origin >/dev/null 2>&1 || true
        git fetch --quiet origin "$IMG_REV" >/dev/null 2>&1 || true
        if ! IMG_COMMIT="$(git rev-parse --verify --quiet "${IMG_REV}^{commit}" 2>/dev/null)"; then
          echo "ERROR: Image tag '${IMAGE_TAG_VAL}' mang revision ${IMG_REV} nhưng không tìm thấy commit này trong Git. Hãy chạy kèm --update." >&2
          exit 1
        fi
      fi

      if [ -n "$TARGET_COMMIT" ] && [ "$TARGET_COMMIT" != "$IMG_COMMIT" ]; then
        echo "ERROR: Lệch revision giữa Git và Docker image! Tag '${IMAGE_TAG_VAL}' trên registry là commit ${IMG_COMMIT}, nhưng Git ref trỏ tới ${TARGET_COMMIT}." >&2
        echo "Hãy chạy kèm --update để đồng bộ Git với image mới nhất, hoặc dùng tag bất biến sha-<commit> / v*." >&2
        exit 1
      fi

      if [ -z "$TARGET_COMMIT" ]; then
        TARGET_COMMIT="$IMG_COMMIT"
        if [ "$TARGET_COMMIT" != "$ORIG_HEAD" ]; then
          stage_revision_dir "$TARGET_COMMIT"
          echo "Đã nhận diện revision ${TARGET_COMMIT:0:7} từ label OCI của image; kiểm tra lại cấu hình ở revision này..."
          run_validation "$ACTIVE_DIR"
        fi
      fi
    else
      if [ -z "$TARGET_COMMIT" ]; then
        if [ -n "$TAG_OVERRIDE" ]; then
          echo "ERROR: Không xác định được Git revision khớp với --tag '${IMAGE_TAG_VAL}' (không có trong Git và image không có label org.opencontainers.image.revision). Hãy chạy kèm --update hoặc truyền --revision <commit/tag>." >&2
          exit 1
        elif [ "$DO_UPDATE" -eq 1 ] && [ -n "$ORIG_BRANCH" ] && git rev-parse --verify --quiet "refs/remotes/origin/${ORIG_BRANCH}^{commit}" >/dev/null 2>&1; then
          TARGET_COMMIT="$(git rev-parse "refs/remotes/origin/${ORIG_BRANCH}^{commit}")"
          if [ "$TARGET_COMMIT" != "$ORIG_HEAD" ]; then
            stage_revision_dir "$TARGET_COMMIT"
            run_validation "$ACTIVE_DIR"
          fi
        else
          TARGET_COMMIT="$ORIG_HEAD"
        fi
      fi
    fi
  fi

  echo "Revision đồng bộ (config + SQL + image): ${TARGET_COMMIT:0:7} (full: ${TARGET_COMMIT}, tag: ${IMAGE_TAG_VAL})"

  # 5. Khởi động DB nội bộ (nếu DB_MODE=vps). Không tạo container postgres từ worktree tạm để tránh bind-mount đường dẫn tạm.
  if [ "$DB_MODE" = "vps" ]; then
    echo "=== [5/7] Đảm bảo PostgreSQL 15 nội bộ trên VPS đang sẵn sàng ==="
    if [ "$(docker inspect -f '{{.State.Running}}' aquacare-postgres 2>/dev/null | tr -d '\r' || echo false)" != "true" ]; then
      run_compose_in "$REPO_ROOT" up -d --no-build postgres
    fi
    wait_container_healthy "aquacare-postgres" 90
    echo "OK: aquacare-postgres đã sẵn sàng."
  else
    echo "=== [5/7] DB_MODE=external: bỏ qua container PostgreSQL cục bộ ==="
    docker network inspect aquacare-net >/dev/null 2>&1 || docker network create aquacare-net >/dev/null
  fi

  # 6. Kiểm tra tương thích schema (CHẶN rollback nếu không tương thích) trước khi chuyển REPO_ROOT & chạy migration
  if [ "$SKIP_MIGRATE" -eq 0 ]; then
    echo "=== [6/7] Kiểm tra tương thích schema & chạy Flyway migration ở đúng revision ${TARGET_COMMIT:0:7} ==="
    bash "$MIGRATE_SCRIPT" \
      --migration-env "$MIGRATION_ENV_FILE" \
      --source-dir "$ACTIVE_DIR" \
      --current-dir "$REPO_ROOT" \
      --validate-only
  else
    echo "=== [6/7] Bỏ qua bước migration (--skip-migrate) ==="
    if [ "$TARGET_COMMIT" != "$ORIG_HEAD" ]; then
      echo "Cảnh báo: Đang chuyển revision (${ORIG_HEAD:0:7} -> ${TARGET_COMMIT:0:7}) với --skip-migrate; không kiểm tra tương thích schema." >&2
    fi
  fi

  # Giải phóng worktree tạm và đồng bộ REPO_ROOT sang đúng TARGET_COMMIT để toàn bộ bind-mount
  # của Kong, Mosquitto, Nginx và SQL migration đều trỏ cố định về đúng revision đã kiểm chứng.
  if [ -n "$STAGE_DIR" ] && [ -d "$STAGE_DIR" ]; then
    git -C "$REPO_ROOT" worktree remove --force "$STAGE_DIR" >/dev/null 2>&1 || rm -rf "$STAGE_DIR"
    STAGE_DIR=""
  fi

  if [ "$TARGET_COMMIT" != "$ORIG_HEAD" ]; then
    ensure_clean_worktree
    echo "Đang chuyển thư mục triển khai ${REPO_ROOT} sang revision ${TARGET_COMMIT:0:7}..."
    if [ -n "$ORIG_BRANCH" ] && [ "$DO_UPDATE" -eq 1 ] && git merge-base --is-ancestor "$ORIG_HEAD" "$TARGET_COMMIT"; then
      git merge --ff-only "$TARGET_COMMIT"
      FF_MERGED=1
    else
      git checkout --detach "$TARGET_COMMIT"
    fi
    REPO_SWITCHED=1
  fi

  if [ "$SKIP_MIGRATE" -eq 0 ]; then
    bash "$MIGRATE_SCRIPT" \
      --migration-env "$MIGRATION_ENV_FILE" \
      --source-dir "$REPO_ROOT" \
      --current-dir "$REPO_ROOT"
  fi

  # 7. Khởi chạy toàn bộ stack từ ảnh đã pull (--no-build) và kiểm chứng bảo mật
  echo "=== [7/7] Khởi chạy stack production (--no-build) & kiểm tra trạng thái ==="
  STACK_TOUCHED=1
  if [ "$LOCAL_BUILD" -eq 1 ]; then
    run_compose_in "$REPO_ROOT" up -d --remove-orphans
  else
    run_compose_in "$REPO_ROOT" up -d --no-build --remove-orphans
  fi

  local EXPECTED_CONTAINERS=(
    aquacare-acme-http
    aquacare-web
    aquacare-event-bus
    aquacare-mqtt-broker
    aquacare-svc-identity
    aquacare-svc-pond-config
    aquacare-svc-iot-device
    aquacare-svc-commerce-ops
    aquacare-svc-notification
    aquacare-svc-feeding-vision
    aquacare-svc-ai-rag
    aquacare-api-gateway
  )
  if [ "$DB_MODE" = "vps" ]; then
    EXPECTED_CONTAINERS=(aquacare-postgres "${EXPECTED_CONTAINERS[@]}")
  fi

  local c
  for c in "${EXPECTED_CONTAINERS[@]}"; do
    wait_container_healthy "$c" 240
  done

  # Xác minh không container microservice nào giữ tài khoản migration hoặc dùng sai DB role
  local RUNTIME_SPECS=(
    "aquacare-svc-identity:svc_identity"
    "aquacare-svc-pond-config:svc_pond_config"
    "aquacare-svc-iot-device:svc_iot_device"
    "aquacare-svc-commerce-ops:svc_commerce_ops"
    "aquacare-svc-notification:svc_notification"
    "aquacare-svc-feeding-vision:svc_feeding_vision"
    "aquacare-svc-ai-rag:svc_ai_rag"
  )
  local spec svc expected_role env_dump actual_db_user
  for spec in "${RUNTIME_SPECS[@]}"; do
    IFS=':' read -r svc expected_role <<< "$spec"
    env_dump="$(docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$svc" | tr -d '\r')"
    if printf '%s\n' "$env_dump" | grep -Eq '^(FLYWAY_USER|FLYWAY_PASSWORD|FLYWAY_URL)=.+'; then
      echo "ERROR: Phát hiện biến migration trong container runtime ${svc}!" >&2
      exit 1
    fi
    if printf '%s\n' "$env_dump" | grep -Eq '^FLYWAY_ENABLED=true$'; then
      echo "ERROR: FLYWAY_ENABLED vẫn đang bật trong container runtime ${svc}!" >&2
      exit 1
    fi
    actual_db_user="$(printf '%s\n' "$env_dump" | awk -F= '$1 == "DB_USER" {sub(/^[^=]*=/, ""); print; exit}')"
    if [ "$DB_MODE" = "external" ]; then
      if ! printf '%s' "$actual_db_user" | grep -Eq "^${expected_role}(\\.[A-Za-z0-9][A-Za-z0-9_-]*)?$"; then
        echo "ERROR: Container runtime ${svc} đang dùng DB_USER='${actual_db_user}' (phải là '${expected_role}' hoặc '${expected_role}.<project-ref>')!" >&2
        exit 1
      fi
    elif [ "$actual_db_user" != "$expected_role" ]; then
      echo "ERROR: Container runtime ${svc} đang dùng DB_USER='${actual_db_user}' (bắt buộc '${expected_role}')!" >&2
      exit 1
    fi
  done

  # Chỉ lưu IMAGE_TAG mới vào vps.env SAU KHI toàn bộ kiểm tra triển khai đã thành công
  if [ -n "$TAG_OVERRIDE" ]; then
    persist_image_tag "$TAG_OVERRIDE"
  fi

  echo ""
  run_compose_in "$REPO_ROOT" ps
  echo ""
  echo "OK: Triển khai AquaCare trên VPS thành công (version: ${IMAGE_TAG_VAL}, revision: ${TARGET_COMMIT:0:7})!"
  echo "  - Web : https://$(read_env_val WEB_DOMAIN)"
  echo "  - API : https://$(read_env_val API_DOMAIN)"
  echo "  - MQTT: tls://$(read_env_val MQTT_DOMAIN):8883"
}

main "$@"
