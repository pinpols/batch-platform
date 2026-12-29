#!/usr/bin/env bash
# 用途：解析配对前端仓库提交 SHA，支持显式配对固定 SHA、非法值强阻断与缺失 fail-closed（禁止静默回退）。
# 用法：由 PR Gate 调用，读取 FRONTEND_BRANCH / PAIRED_FRONTEND_REF / PAIRED_FRONTEND_SHA / PR_BODY / STRICT_PAIRED_CONTRACT。
set -euo pipefail

frontend_repo="${FRONTEND_REPO_URL:-https://github.com/pinpols/batch-console.git}"
github_output="${GITHUB_OUTPUT:-}"
summary_file="${GITHUB_STEP_SUMMARY:-}"

explicit_sha="${PAIRED_FRONTEND_SHA:-}"
explicit_ref="${PAIRED_FRONTEND_REF:-}"
sha_declared="0"
ref_declared="0"
strict_mode="${STRICT_PAIRED_CONTRACT:-0}"

if [[ -n "$explicit_sha" ]]; then
  sha_declared="1"
fi
if [[ -n "$explicit_ref" ]]; then
  ref_declared="1"
fi

# 先检测 PR 描述中是否声明了字段，再严格校验格式，防止 `Paired-Frontend-SHA: 123bad` 被静默忽略回退 main。
if [[ -n "${PR_BODY:-}" ]]; then
  if [[ "$sha_declared" == "0" ]] && printf '%s\n' "$PR_BODY" | grep -qE '^[[:space:]]*Paired-Frontend-SHA:[[:space:]]*'; then
    sha_declared="1"
    explicit_sha="$(printf '%s\n' "$PR_BODY" | sed -nE 's/^[[:space:]]*Paired-Frontend-SHA:[[:space:]]*(.*)$/\1/p' | head -n 1 | tr -d '\r' | sed -E 's/^[[:space:]]+//; s/[[:space:]]+$//')"
  fi
  if [[ "$ref_declared" == "0" ]] && printf '%s\n' "$PR_BODY" | grep -qE '^[[:space:]]*Paired-Frontend-Ref:[[:space:]]*'; then
    ref_declared="1"
    explicit_ref="$(printf '%s\n' "$PR_BODY" | sed -nE 's/^[[:space:]]*Paired-Frontend-Ref:[[:space:]]*(.*)$/\1/p' | head -n 1 | tr -d '\r' | sed -E 's/^[[:space:]]+//; s/[[:space:]]+$//')"
  fi
fi

if [[ "$sha_declared" == "1" || "$ref_declared" == "1" ]]; then
  strict_mode="1"
fi

emit_result() {
  local sha="$1"
  local ref="$2"
  local mode="$3"
  if [[ -n "$github_output" ]]; then
    {
      printf 'sha=%s\n' "$sha"
      printf 'ref=%s\n' "$ref"
      printf 'matrix_mode=%s\n' "$mode"
    } >> "$github_output"
  fi
  if [[ -n "$summary_file" ]]; then
    printf '配对前端契约模式 `%s` · %s · `%s`\n' "$mode" "$ref" "$sha" >> "$summary_file"
  fi
  printf 'resolved frontend contract: mode=%s ref=%s sha=%s\n' "$mode" "$ref" "$sha"
}

if [[ "$sha_declared" == "1" ]]; then
  if ! [[ "$explicit_sha" =~ ^[0-9a-fA-F]{40}$ ]]; then
    echo "显式配对前端 SHA 非法（禁止静默回退 main）: '${explicit_sha}'" >&2
    exit 1
  fi
  if [[ "$ref_declared" == "1" ]]; then
    if [[ -z "$explicit_ref" ]] || ! git check-ref-format "refs/heads/$explicit_ref" >/dev/null 2>&1; then
      echo "显式配对前端分支名非法（禁止静默回退 main）: '${explicit_ref}'" >&2
      exit 1
    fi
    paired_ref="refs/heads/$explicit_ref"
    if ! git ls-remote --exit-code "$frontend_repo" "$paired_ref" >/dev/null; then
      echo "显式配对前端分支不存在（禁止静默回退 main）: $explicit_ref" >&2
      exit 1
    fi
    emit_result "$explicit_sha" "$paired_ref" "PRxPR(pinned-sha)"
  else
    emit_result "$explicit_sha" "pinned-sha" "PRxPR(pinned-sha)"
  fi
  exit 0
fi

if [[ "$ref_declared" == "1" ]]; then
  if [[ -z "$explicit_ref" ]] || ! git check-ref-format "refs/heads/$explicit_ref" >/dev/null 2>&1; then
    echo "显式配对前端分支名非法（禁止静默回退 main）: '${explicit_ref}'" >&2
    exit 1
  fi
fi

target_branch="${explicit_ref:-${FRONTEND_BRANCH:-}}"
frontend_ref="refs/heads/main"
matrix_mode="PRxmain"

if [[ -n "$target_branch" ]]; then
  paired_ref="refs/heads/$target_branch"
  git check-ref-format "$paired_ref"
  set +e
  revision="$(git ls-remote --exit-code "$frontend_repo" "$paired_ref")"
  rc=$?
  set -e
  if [[ "$rc" -eq 0 ]]; then
    frontend_ref="$paired_ref"
    matrix_mode="PRxPR"
  elif [[ "$rc" -eq 2 ]]; then
    if [[ "$strict_mode" == "1" ]]; then
      echo "显式配对前端分支缺失（严格模式禁止静默回退 main）: $target_branch" >&2
      exit 1
    fi
    echo "未找到同名配对前端分支 ${target_branch}，回退验证 PR×main 兼容性。"
  else
    echo "无法查询配对前端分支: $target_branch (rc=$rc)" >&2
    exit 1
  fi
fi

if [[ "$frontend_ref" == "refs/heads/main" ]]; then
  revision="$(git ls-remote --exit-code "$frontend_repo" "$frontend_ref")"
fi

read -r sha resolved_ref extra <<< "$revision"
if ! [[ "$sha" =~ ^[0-9a-f]{40}$ && "$resolved_ref" == "$frontend_ref" && -z "${extra:-}" && "$revision" != *$'\n'* ]]; then
  echo "配对前端引用解析结果异常: $revision" >&2
  exit 1
fi

emit_result "$sha" "$frontend_ref" "$matrix_mode"
