#!/bin/zsh

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
MAVEN_HOME="/Users/wangtianci/Environment/apache-maven-3.9.11"
MAVEN_SETTINGS="${MAVEN_HOME}/conf/settings-gksk.xml"
MAVEN_LOCAL_REPO="/Users/wangtianci/Environment/mavenRepo"
MAVEN_USER_HOME="/Users/wangtianci/Environment/mavenUserHome"

export DATA_AGENT_DATASOURCE_URL='jdbc:mysql://127.0.0.1:3306/saa_data_agent?useUnicode=true&characterEncoding=utf-8&zeroDateTimeBehavior=convertToNull&transformedBitIsBoolean=true&allowMultiQueries=true&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Shanghai'
export DATA_AGENT_DATASOURCE_USERNAME='admin'
export DATA_AGENT_DATASOURCE_PASSWORD='wtc19990629'
export DATA_AGENT_DATASOURCE_SQL_INIT='never'
export MAVEN_USER_HOME
export MAVEN_OPTS="-Dmaven.repo.local=${MAVEN_LOCAL_REPO} -Dmaven.user.home=${MAVEN_USER_HOME} ${MAVEN_OPTS:-}"

echo "使用本地 MySQL 启动 DataAgent 管理端"
echo "数据库: ${DATA_AGENT_DATASOURCE_URL}"
echo "用户名: ${DATA_AGENT_DATASOURCE_USERNAME}"
echo "Maven设置: ${MAVEN_SETTINGS}"
echo "Maven本地仓库: ${MAVEN_LOCAL_REPO}"
echo "Maven用户目录: ${MAVEN_USER_HOME}"

cd "${REPO_ROOT}"
"${MAVEN_HOME}/bin/mvn" \
  -s "${MAVEN_SETTINGS}" \
  -Dmaven.repo.local="${MAVEN_LOCAL_REPO}" \
  -pl data-agent-management \
  -DskipTests \
  spring-boot:run
