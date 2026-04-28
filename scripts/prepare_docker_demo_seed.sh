#!/bin/zsh

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
SOURCE_SQL="${REPO_ROOT}/scripts/管理端配置全量导出.sql"
TARGET_DIR="${REPO_ROOT}/docker-file/local/mysql-init"
TARGET_SQL="${TARGET_DIR}/30-management-export.sql"

if [[ ! -f "${SOURCE_SQL}" ]]; then
  echo "未找到管理端配置导出SQL: ${SOURCE_SQL}"
  echo "请先在本机生成 scripts/管理端配置全量导出.sql，再重试。"
  exit 1
fi

mkdir -p "${TARGET_DIR}"
cp "${SOURCE_SQL}" "${TARGET_SQL}"

echo "已生成 Docker 演示环境本地种子文件:"
echo "  ${TARGET_SQL}"
echo "注意：该文件包含当前本机管理配置，可能含敏感信息，已被 .gitignore 忽略，不要提交到仓库。"
