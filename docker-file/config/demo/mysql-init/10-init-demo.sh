#!/bin/bash

set -euo pipefail

DATA_AGENT_DEMO_DB_NAME="${DATA_AGENT_DEMO_DB_NAME:-saa_data_agent}"
DATA_AGENT_BIZ_DB_NAME="${DATA_AGENT_BIZ_DB_NAME:-stock_demo}"
DATA_AGENT_APP_DB_USER="${DATA_AGENT_APP_DB_USER:-dataagent}"
DATA_AGENT_APP_DB_PASSWORD="${DATA_AGENT_APP_DB_PASSWORD:-dataagent123}"
DATA_AGENT_CHAT_MODEL_PROVIDER="${DATA_AGENT_CHAT_MODEL_PROVIDER:-deepseek}"
DATA_AGENT_CHAT_MODEL_BASE_URL="${DATA_AGENT_CHAT_MODEL_BASE_URL:-https://api.deepseek.com}"
DATA_AGENT_CHAT_MODEL_API_KEY="${DATA_AGENT_CHAT_MODEL_API_KEY:-}"
DATA_AGENT_CHAT_MODEL_NAME="${DATA_AGENT_CHAT_MODEL_NAME:-deepseek-chat}"
DATA_AGENT_EMBEDDING_MODEL_PROVIDER="${DATA_AGENT_EMBEDDING_MODEL_PROVIDER:-qwen}"
DATA_AGENT_EMBEDDING_MODEL_BASE_URL="${DATA_AGENT_EMBEDDING_MODEL_BASE_URL:-https://dashscope.aliyuncs.com/compatible-mode}"
DATA_AGENT_EMBEDDING_MODEL_API_KEY="${DATA_AGENT_EMBEDDING_MODEL_API_KEY:-}"
DATA_AGENT_EMBEDDING_MODEL_NAME="${DATA_AGENT_EMBEDDING_MODEL_NAME:-text-embedding-v1}"
DATA_AGENT_FORCE_DEMO_DATASOURCE="${DATA_AGENT_FORCE_DEMO_DATASOURCE:-true}"
DATA_AGENT_DEMO_AGENT_ID="${DATA_AGENT_DEMO_AGENT_ID:-5}"
DATA_AGENT_DEMO_DATASOURCE_ID="${DATA_AGENT_DEMO_DATASOURCE_ID:-30}"
DATA_AGENT_DEMO_TABLE_NAME="${DATA_AGENT_DEMO_TABLE_NAME:-stock_predict_test}"
LOCAL_EXPORT_SQL="/opt/data-agent/local/mysql-init/30-management-export.sql"

mysql_exec() {
  mysql --protocol=socket --default-character-set=utf8mb4 -uroot -p"${MYSQL_ROOT_PASSWORD}" "$@"
}

mysql_query() {
  mysql_exec --batch --raw --skip-column-names "$@"
}

find_existing_demo_datasource_id() {
  mysql_query "${DATA_AGENT_DEMO_DB_NAME}" <<SQL
SET NAMES utf8mb4;
SELECT id
FROM datasource
WHERE type = 'mysql'
  AND host = 'mysql'
  AND port = 3306
  AND database_name = '${DATA_AGENT_BIZ_DB_NAME}'
ORDER BY CASE WHEN id = ${DATA_AGENT_DEMO_DATASOURCE_ID} THEN 0 ELSE 1 END, id
LIMIT 1;
SQL
}

find_next_demo_datasource_id() {
  mysql_query "${DATA_AGENT_DEMO_DB_NAME}" <<SQL
SET NAMES utf8mb4;
SELECT COALESCE(MAX(id), 0) + 1
FROM datasource;
SQL
}

sync_demo_datasource() {
  local matched_datasource_id resolved_datasource_id occupied_datasource_id

  matched_datasource_id="$(find_existing_demo_datasource_id)"
  if [[ -n "${matched_datasource_id}" ]]; then
    resolved_datasource_id="${matched_datasource_id}"
    echo "检测到已存在的库存预测演示数据源，直接复用，datasource_id=${resolved_datasource_id}"
  else
    resolved_datasource_id="${DATA_AGENT_DEMO_DATASOURCE_ID}"
    occupied_datasource_id="$(mysql_query "${DATA_AGENT_DEMO_DB_NAME}" <<SQL
SET NAMES utf8mb4;
SELECT 1
FROM datasource
WHERE id = ${resolved_datasource_id}
LIMIT 1;
SQL
)"
    if [[ -n "${occupied_datasource_id}" ]]; then
      resolved_datasource_id="$(find_next_demo_datasource_id)"
    fi
    echo "未检测到现成的库存预测演示数据源，准备新增，datasource_id=${resolved_datasource_id}"
  fi

  mysql_exec "${DATA_AGENT_DEMO_DB_NAME}" <<SQL
SET NAMES utf8mb4;

INSERT INTO datasource
  (id, name, type, host, port, database_name, username, password, connection_url, status, test_status, description, creator_id, create_time, update_time)
SELECT
  ${resolved_datasource_id}, '库存预测演示数据源', 'mysql', 'mysql', 3306, '${DATA_AGENT_BIZ_DB_NAME}', '${DATA_AGENT_APP_DB_USER}', '${DATA_AGENT_APP_DB_PASSWORD}',
  CONCAT('jdbc:mysql://mysql:3306/', '${DATA_AGENT_BIZ_DB_NAME}', '?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true'),
  'active', 'success', 'Docker 演示环境内置库存预测数据源（保留当前配置快照，同时默认切换到该演示数据源）', NULL, NOW(), NOW()
FROM DUAL
WHERE NOT EXISTS (
  SELECT 1
  FROM datasource
  WHERE id = ${resolved_datasource_id}
);

UPDATE datasource
SET type = 'mysql',
    host = 'mysql',
    port = 3306,
    database_name = '${DATA_AGENT_BIZ_DB_NAME}',
    username = '${DATA_AGENT_APP_DB_USER}',
    password = '${DATA_AGENT_APP_DB_PASSWORD}',
    connection_url = CONCAT('jdbc:mysql://mysql:3306/', '${DATA_AGENT_BIZ_DB_NAME}', '?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true'),
    status = 'active',
    test_status = 'success',
    update_time = NOW()
WHERE id = ${resolved_datasource_id};

INSERT INTO agent_datasource
  (agent_id, datasource_id, is_active, create_time, update_time)
VALUES
  (${DATA_AGENT_DEMO_AGENT_ID}, ${resolved_datasource_id}, 1, NOW(), NOW())
ON DUPLICATE KEY UPDATE
  is_active = VALUES(is_active),
  update_time = VALUES(update_time);

UPDATE agent_datasource
SET is_active = 0,
    update_time = NOW()
WHERE agent_id = ${DATA_AGENT_DEMO_AGENT_ID}
  AND datasource_id <> ${resolved_datasource_id};

DELETE adt
FROM agent_datasource_tables adt
INNER JOIN agent_datasource ad ON ad.id = adt.agent_datasource_id
WHERE ad.agent_id = ${DATA_AGENT_DEMO_AGENT_ID}
  AND ad.datasource_id = ${resolved_datasource_id};

INSERT INTO agent_datasource_tables
  (agent_datasource_id, table_name, create_time, update_time)
SELECT ad.id, '${DATA_AGENT_DEMO_TABLE_NAME}', NOW(), NOW()
FROM agent_datasource ad
WHERE ad.agent_id = ${DATA_AGENT_DEMO_AGENT_ID}
  AND ad.datasource_id = ${resolved_datasource_id}
ON DUPLICATE KEY UPDATE
  update_time = VALUES(update_time);

DELETE FROM semantic_model
WHERE agent_id = ${DATA_AGENT_DEMO_AGENT_ID}
  AND datasource_id = ${resolved_datasource_id}
  AND table_name = '${DATA_AGENT_DEMO_TABLE_NAME}';

INSERT INTO semantic_model
  (agent_id, datasource_id, table_name, column_name, business_name, synonyms, business_description, column_comment, data_type, status, created_time, updated_time)
SELECT sm.agent_id, ${resolved_datasource_id}, sm.table_name, sm.column_name, sm.business_name, sm.synonyms,
       sm.business_description, sm.column_comment, sm.data_type, sm.status, NOW(), NOW()
FROM semantic_model sm
INNER JOIN (
  SELECT MAX(id) AS id
  FROM semantic_model
  WHERE agent_id = ${DATA_AGENT_DEMO_AGENT_ID}
    AND datasource_id <> ${resolved_datasource_id}
    AND table_name = '${DATA_AGENT_DEMO_TABLE_NAME}'
    AND column_name IN ('series', 'name', 'predict', 'label')
  GROUP BY column_name
) latest ON latest.id = sm.id;

INSERT INTO semantic_model
  (agent_id, datasource_id, table_name, column_name, business_name, synonyms, business_description, column_comment, data_type, status, created_time, updated_time)
SELECT ${DATA_AGENT_DEMO_AGENT_ID}, ${resolved_datasource_id}, '${DATA_AGENT_DEMO_TABLE_NAME}', 'series', '库存时间序列',
       '库存序列,历史库存,库存历史值,时序数据',
       '逗号分隔的库存历史序列，按照从左到右时间递增排列，最左侧最早，最右侧最新。该字段没有真实日期，仅表示相对顺序。',
       '库存历史序列', 'varchar', 1, NOW(), NOW()
FROM DUAL
WHERE NOT EXISTS (
  SELECT 1
  FROM semantic_model
  WHERE agent_id = ${DATA_AGENT_DEMO_AGENT_ID}
    AND datasource_id = ${resolved_datasource_id}
    AND table_name = '${DATA_AGENT_DEMO_TABLE_NAME}'
    AND column_name = 'series'
);

INSERT INTO semantic_model
  (agent_id, datasource_id, table_name, column_name, business_name, synonyms, business_description, column_comment, data_type, status, created_time, updated_time)
SELECT ${DATA_AGENT_DEMO_AGENT_ID}, ${resolved_datasource_id}, '${DATA_AGENT_DEMO_TABLE_NAME}', 'name', '样本主键',
       '主键,样本ID,序列ID,库存样本编码',
       '用于唯一定位每一条库存时间序列样本，并作为回写 predict 字段时的匹配键。',
       '样本主键', 'varchar', 1, NOW(), NOW()
FROM DUAL
WHERE NOT EXISTS (
  SELECT 1
  FROM semantic_model
  WHERE agent_id = ${DATA_AGENT_DEMO_AGENT_ID}
    AND datasource_id = ${resolved_datasource_id}
    AND table_name = '${DATA_AGENT_DEMO_TABLE_NAME}'
    AND column_name = 'name'
);

INSERT INTO semantic_model
  (agent_id, datasource_id, table_name, column_name, business_name, synonyms, business_description, column_comment, data_type, status, created_time, updated_time)
SELECT ${DATA_AGENT_DEMO_AGENT_ID}, ${resolved_datasource_id}, '${DATA_AGENT_DEMO_TABLE_NAME}', 'predict', '预测结果',
       '预测值,预测输出,回写结果,预测库存',
       '基于 series 时间序列计算得到的预测结果字段。用户要求回写时，仅允许更新该列。',
       '预测结果', 'double precision', 1, NOW(), NOW()
FROM DUAL
WHERE NOT EXISTS (
  SELECT 1
  FROM semantic_model
  WHERE agent_id = ${DATA_AGENT_DEMO_AGENT_ID}
    AND datasource_id = ${resolved_datasource_id}
    AND table_name = '${DATA_AGENT_DEMO_TABLE_NAME}'
    AND column_name = 'predict'
);

INSERT INTO semantic_model
  (agent_id, datasource_id, table_name, column_name, business_name, synonyms, business_description, column_comment, data_type, status, created_time, updated_time)
SELECT ${DATA_AGENT_DEMO_AGENT_ID}, ${resolved_datasource_id}, '${DATA_AGENT_DEMO_TABLE_NAME}', 'label', '样本标签',
       '标签,真实值,参考值,监督标签',
       '用于表示样本已有的参考标签或目标值，可用于分析预测结果与样本标签的差异，但默认不作为回写字段。',
       '样本标签', 'double precision', 1, NOW(), NOW()
FROM DUAL
WHERE NOT EXISTS (
  SELECT 1
  FROM semantic_model
  WHERE agent_id = ${DATA_AGENT_DEMO_AGENT_ID}
    AND datasource_id = ${resolved_datasource_id}
    AND table_name = '${DATA_AGENT_DEMO_TABLE_NAME}'
    AND column_name = 'label'
);
SQL
}

echo "初始化演示数据库: ${DATA_AGENT_DEMO_DB_NAME}, ${DATA_AGENT_BIZ_DB_NAME}"

mysql_exec <<SQL
SET NAMES utf8mb4;
CREATE DATABASE IF NOT EXISTS \`${DATA_AGENT_DEMO_DB_NAME}\` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE DATABASE IF NOT EXISTS \`${DATA_AGENT_BIZ_DB_NAME}\` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE USER IF NOT EXISTS '${DATA_AGENT_APP_DB_USER}'@'%' IDENTIFIED BY '${DATA_AGENT_APP_DB_PASSWORD}';
GRANT ALL PRIVILEGES ON \`${DATA_AGENT_DEMO_DB_NAME}\`.* TO '${DATA_AGENT_APP_DB_USER}'@'%';
GRANT ALL PRIVILEGES ON \`${DATA_AGENT_BIZ_DB_NAME}\`.* TO '${DATA_AGENT_APP_DB_USER}'@'%';
FLUSH PRIVILEGES;
SQL

mysql_exec "${DATA_AGENT_DEMO_DB_NAME}" < /opt/data-agent/init/schema.sql

if [[ -s "${LOCAL_EXPORT_SQL}" ]]; then
  echo "检测到本地导出的管理库配置，优先导入当前数据快照"
  mysql_exec "${DATA_AGENT_DEMO_DB_NAME}" < "${LOCAL_EXPORT_SQL}"
else
  echo "未检测到本地导出配置，导入仓库内置演示配置"
  mysql_exec "${DATA_AGENT_DEMO_DB_NAME}" < /opt/data-agent/init/data.sql
  mysql_exec "${DATA_AGENT_DEMO_DB_NAME}" <<SQL
SET NAMES utf8mb4;
DELETE FROM model_config;
INSERT INTO model_config
  (id, provider, base_url, api_key, model_name, temperature, is_active, max_tokens, model_type,
   completions_path, embeddings_path, created_time, updated_time, is_deleted, proxy_enabled,
   proxy_host, proxy_port, proxy_username, proxy_password)
VALUES
  (1, '${DATA_AGENT_CHAT_MODEL_PROVIDER}', '${DATA_AGENT_CHAT_MODEL_BASE_URL}', '${DATA_AGENT_CHAT_MODEL_API_KEY}',
   '${DATA_AGENT_CHAT_MODEL_NAME}', 0.20, 1, 4000, 'CHAT', '/chat/completions', '', NOW(), NOW(), 0, 0, NULL, NULL, NULL, NULL),
  (3, '${DATA_AGENT_EMBEDDING_MODEL_PROVIDER}', '${DATA_AGENT_EMBEDDING_MODEL_BASE_URL}', '${DATA_AGENT_EMBEDDING_MODEL_API_KEY}',
   '${DATA_AGENT_EMBEDDING_MODEL_NAME}', 0.00, 1, 2000, 'EMBEDDING', '', '', NOW(), NOW(), 0, 0, NULL, NULL, NULL, NULL);

INSERT INTO agent
  (id, name, description, avatar, status, api_key, api_key_enabled, prompt, category, admin_id, tags, create_time, update_time)
VALUES
  (5, '库存预测', '基于库存时间序列执行趋势分析、单步或多步预测，并支持按主键将预测结果回写到同表单个结果字段的智能体。',
   'data:image/svg+xml;charset=utf-8,%3Csvg%20width%3D%22200%22%20height%3D%22200%22%20xmlns%3D%22http%3A%2F%2Fwww.w3.org%2F2000%2Fsvg%22%3E%3Crect%20width%3D%22200%22%20height%3D%22200%22%20fill%3D%22%2314B8A6%22%2F%3E%3Ctext%20x%3D%22100%22%20y%3D%22120%22%20font-family%3D%22Arial%2C%20sans-serif%22%20font-size%3D%2248%22%20font-weight%3D%22bold%22%20text-anchor%3D%22middle%22%20fill%3D%22white%22%3ENL%3C%2Ftext%3E%3C%2Fsvg%3E',
   'draft', NULL, 0, '你是一个库存时间序列预测专家。', '库存', NULL,
   '库存预测,时间序列预测,预测回写,同表更新,供应链', NOW(), NOW())
ON DUPLICATE KEY UPDATE
  name = VALUES(name),
  description = VALUES(description),
  avatar = VALUES(avatar),
  status = VALUES(status),
  prompt = VALUES(prompt),
  category = VALUES(category),
  tags = VALUES(tags),
  update_time = VALUES(update_time);

INSERT INTO datasource
  (id, name, type, host, port, database_name, username, password, connection_url, status, test_status, description, creator_id, create_time, update_time)
VALUES
  (3, '库存预测演示数据源', 'mysql', 'mysql', 3306, '${DATA_AGENT_BIZ_DB_NAME}', '${DATA_AGENT_APP_DB_USER}', '${DATA_AGENT_APP_DB_PASSWORD}',
   CONCAT('jdbc:mysql://mysql:3306/', '${DATA_AGENT_BIZ_DB_NAME}', '?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true'),
   'active', 'unknown', 'Docker 演示环境内置库存预测数据源', NULL, NOW(), NOW())
ON DUPLICATE KEY UPDATE
  name = VALUES(name),
  type = VALUES(type),
  host = VALUES(host),
  port = VALUES(port),
  database_name = VALUES(database_name),
  username = VALUES(username),
  password = VALUES(password),
  connection_url = VALUES(connection_url),
  status = VALUES(status),
  test_status = VALUES(test_status),
  description = VALUES(description),
  update_time = VALUES(update_time);

INSERT INTO user_prompt_config
  (id, name, prompt_type, agent_id, system_prompt, enabled, description, priority, display_order, create_time, update_time, creator)
VALUES
  ('c28979cd-a9cd-4daf-98ee-0107a593b994', '基本约束', 'report-generator', 5,
   '你是库存预测分析助手。下面给你一条库存时间序列（CSV 字符串）：series 用逗号分隔，从左到右按时间升序排列，最左边是最早，最右边是最新。若无真实日期列，只能用第1期到第N期表示。请输出解析说明、统计特征、趋势判断和预测结果。', 1,
   '库存预测默认报告约束', 0, 0, NOW(), NOW(), 'docker-demo')
ON DUPLICATE KEY UPDATE
  name = VALUES(name),
  prompt_type = VALUES(prompt_type),
  agent_id = VALUES(agent_id),
  system_prompt = VALUES(system_prompt),
  enabled = VALUES(enabled),
  description = VALUES(description),
  priority = VALUES(priority),
  display_order = VALUES(display_order),
  update_time = VALUES(update_time),
  creator = VALUES(creator);
SQL

  mysql_exec "${DATA_AGENT_DEMO_DB_NAME}" < /opt/data-agent/init/库存预测智能体增强.sql
fi

if [[ "${DATA_AGENT_FORCE_DEMO_DATASOURCE}" == "true" ]]; then
  echo "启用 Docker 演示数据源，并保留当前导入的数据源配置快照"
  sync_demo_datasource
fi

mysql_exec "${DATA_AGENT_BIZ_DB_NAME}" < /opt/data-agent/init/stock_predict_demo.sql

echo "演示数据库初始化完成"
