#!/bin/zsh

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
OUTPUT_DIR="${REPO_ROOT}/docker-file/local/release-bundle"
SAVE_IMAGES="${1:-}"
ENV_EXAMPLE_FILE="${REPO_ROOT}/docker-file/.env.demo.example"
ENV_FILE="${REPO_ROOT}/docker-file/.env.demo"
RELEASE_COMPOSE_FILE="${REPO_ROOT}/docker-file/docker-compose-demo-release.yml"
DEPLOY_DOC_FILE="${REPO_ROOT}/docs/Docker演示一键部署说明.md"

mkdir -p "${OUTPUT_DIR}"
cp "${RELEASE_COMPOSE_FILE}" "${OUTPUT_DIR}/docker-compose.yml"
cp "${ENV_EXAMPLE_FILE}" "${OUTPUT_DIR}/.env.demo.example"
if [[ -f "${ENV_FILE}" ]]; then
  cp "${ENV_FILE}" "${OUTPUT_DIR}/.env.demo"
fi
cp "${DEPLOY_DOC_FILE}" "${OUTPUT_DIR}/Docker演示一键部署说明.md"

if [[ "${SAVE_IMAGES}" == "--save-images" ]]; then
  set -a
  if [[ -f "${REPO_ROOT}/docker-file/.env.demo" ]]; then
    source "${REPO_ROOT}/docker-file/.env.demo"
  fi
  set +a

  docker save \
    -o "${OUTPUT_DIR}/data-agent-demo-images.tar" \
    "${DATA_AGENT_MYSQL_IMAGE:-data-agent-mysql-demo:1.0.0}" \
    "${DATA_AGENT_BACKEND_IMAGE:-data-agent-backend-demo:1.0.0}" \
    "${DATA_AGENT_FRONTEND_IMAGE:-data-agent-frontend-demo:1.0.0}"
fi

echo "Docker 发布包已生成：${OUTPUT_DIR}"
if [[ -f "${ENV_FILE}" ]]; then
  echo "包含：docker-compose.yml、.env.demo、.env.demo.example、部署说明"
else
  echo "包含：docker-compose.yml、.env.demo.example、部署说明"
fi
if [[ "${SAVE_IMAGES}" == "--save-images" ]]; then
  echo "并已额外导出镜像归档：${OUTPUT_DIR}/data-agent-demo-images.tar"
fi
