#!/bin/zsh

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
COMPOSE_FILE="${REPO_ROOT}/docker-file/docker-compose-demo.yml"
ENV_EXAMPLE_FILE="${REPO_ROOT}/docker-file/.env.demo.example"
ENV_FILE="${REPO_ROOT}/docker-file/.env.demo"
LOCAL_EXPORT_SQL="${REPO_ROOT}/scripts/管理端配置全量导出.sql"
DEFAULT_BUILD_PLATFORM="linux/amd64"

if [[ ! -f "${ENV_FILE}" ]]; then
  cp "${ENV_EXAMPLE_FILE}" "${ENV_FILE}"
  echo "未检测到 ${ENV_FILE}，已根据示例文件生成。"
  echo "请先补充模型 API Key、镜像名等配置，再重新执行。"
  exit 1
fi

if [[ -f "${LOCAL_EXPORT_SQL}" ]]; then
  bash "${REPO_ROOT}/scripts/prepare_docker_demo_seed.sh"
else
  echo "未检测到当前管理配置导出 SQL，将使用仓库内置演示配置构建镜像。"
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

BUILD_PLATFORM="${DATA_AGENT_BUILD_PLATFORM:-${DEFAULT_BUILD_PLATFORM}}"

echo "本次 Docker 演示镜像构建目标平台: ${BUILD_PLATFORM}"
export DOCKER_DEFAULT_PLATFORM="${BUILD_PLATFORM}"

"${COMPOSE_CMD[@]}" --env-file "${ENV_FILE}" -f "${COMPOSE_FILE}" build "$@"

echo "Docker 演示镜像构建完成："
echo "  MySQL:    ${DATA_AGENT_MYSQL_IMAGE:-data-agent-mysql-demo:1.0.0}"
echo "  Backend:  ${DATA_AGENT_BACKEND_IMAGE:-data-agent-backend-demo:1.0.0}"
echo "  Frontend: ${DATA_AGENT_FRONTEND_IMAGE:-data-agent-frontend-demo:1.0.0}"
echo "  Platform: ${BUILD_PLATFORM}"
echo "后续可执行以下命令验证："
echo "  bash scripts/deploy_docker_demo.sh up -d"
