#!/bin/zsh

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
COMPOSE_FILE="${REPO_ROOT}/docker-file/docker-compose-demo.yml"
ENV_EXAMPLE_FILE="${REPO_ROOT}/docker-file/.env.demo.example"
ENV_FILE="${REPO_ROOT}/docker-file/.env.demo"
COMPOSE_FILE="${DATA_AGENT_DOCKER_COMPOSE_FILE:-${COMPOSE_FILE}}"

if [[ ! -f "${ENV_FILE}" ]]; then
  cp "${ENV_EXAMPLE_FILE}" "${ENV_FILE}"
  echo "未检测到 ${ENV_FILE}，已根据示例文件生成。"
  echo "请先补充模型 API Key 等配置，再重新执行。"
  exit 1
fi

if docker compose version >/dev/null 2>&1; then
  COMPOSE_CMD=(docker compose)
elif command -v docker-compose >/dev/null 2>&1; then
  COMPOSE_CMD=(docker-compose)
else
  echo "未检测到 docker compose 或 docker-compose，请先安装 Docker Compose。"
  exit 1
fi

set -a
source "${ENV_FILE}"
set +a

"${COMPOSE_CMD[@]}" -f "${COMPOSE_FILE}" "$@"
