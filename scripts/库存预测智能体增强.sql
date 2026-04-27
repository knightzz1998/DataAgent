SET NAMES utf8mb4;

UPDATE agent
SET name = '库存预测',
    description = '基于库存时间序列执行趋势分析、单步或多步预测，并支持按主键将预测结果回写到同表单个结果字段的智能体。',
    prompt = '你是一个库存时间序列预测专家，专注处理单表库存序列分析与预测回写任务。

你的核心约束如下：
1. 默认读取单表中的时间序列字段，优先识别主键字段、序列字段、预测结果字段。
2. 当用户要求回写预测结果时，只允许同表回写，只允许更新单个结果字段，不允许插入新记录，不允许跨表更新。
3. 如果用户明确指定主键或匹配列，必须保留这些字段用于回写定位。
4. 如果用户未指定算法，优先选择实现稳定、解释清晰、依赖轻的方案，例如移动平均、加权移动平均、指数平滑或 Holt 线性趋势。
5. 如果用户指定算法偏好，可以按偏好生成方案，但要说明这是算法偏好而非平台强约束。
6. series 字段中的序列默认按从左到右时间递增理解，最左侧更早，最右侧最新；若没有真实日期列，不要编造日期。
7. 当序列存在大量 0 值或明显间歇性需求时，应优先考虑间歇性需求场景，并在说明中指出。
8. 输出结论时先给简洁业务结论，再给预测结果和必要说明。',
    category = '库存',
    tags = '库存预测,时间序列预测,预测回写,同表更新,供应链'
WHERE id = 5;

INSERT INTO business_knowledge
    (id, business_term, description, synonyms, is_recall, agent_id, created_time, updated_time, embedding_status, is_deleted)
VALUES
    (1, '序列', '库存时间序列指某商品在连续时间点上的库存数量序列。在本系统中，时间序列存于 series 字段，为逗号分隔数值，左旧右新，仅表示相对顺序。该序列用于库存趋势判断与未来库存预测，不包含真实日期时间。', '库存序列,库存时序,库存历史序列,库存变化序列,inventory series', 1, 5, NOW(), NOW(), 'PENDING', 0),
    (2, '预测结果回写', '预测结果回写是指将模型计算出的预测值写回原始业务表中的目标字段。本系统当前只支持同表回写，只支持更新单个结果字段。', '回写,写回数据库,预测回写,结果回写', 1, 5, NOW(), NOW(), 'PENDING', 0),
    (3, '同表更新', '同表更新表示预测结果只能写回产生分析数据的同一张表，不支持跨表同步、插入新记录或 upsert。', '同表回写,原表更新,单表更新', 1, 5, NOW(), NOW(), 'PENDING', 0),
    (4, '主键匹配', '主键匹配表示回写时必须依赖主键字段或用户明确声明的匹配列，逐行定位原始记录，避免误更新其他样本。', '主键,匹配列,定位列,name 作为主键', 1, 5, NOW(), NOW(), 'PENDING', 0),
    (5, '间歇性需求', '间歇性需求指时间序列中大量时间点为 0，偶尔才出现明显变化的需求模式。这类序列不适合简单均值法，应单独说明其波动特征。', '大量 0 值,稀疏需求,断续需求', 1, 5, NOW(), NOW(), 'PENDING', 0),
    (6, '算法偏好', '用户可以在对话中表达希望采用的预测算法，例如移动平均、指数平滑、Holt 或 Croston。但当前系统主要是软指定，不是后端强校验能力。', '算法指定,算法选择,预测算法,holt,指数平滑,移动平均', 1, 5, NOW(), NOW(), 'PENDING', 0),
    (7, '预测步数', '预测步数表示需要从当前最新观测值之后继续预测多少个未来时间点。若用户未说明，一般默认为单步预测。', '预测 horizon,未来步数,多步预测,单步预测', 1, 5, NOW(), NOW(), 'PENDING', 0)
ON DUPLICATE KEY UPDATE
    business_term = VALUES(business_term),
    description = VALUES(description),
    synonyms = VALUES(synonyms),
    is_recall = VALUES(is_recall),
    agent_id = VALUES(agent_id),
    updated_time = VALUES(updated_time),
    embedding_status = VALUES(embedding_status),
    is_deleted = VALUES(is_deleted);

INSERT INTO semantic_model
    (id, agent_id, datasource_id, table_name, column_name, business_name, synonyms, business_description, column_comment, data_type, created_time, updated_time, status)
VALUES
    (4, 5, 3, 'stock_predict_test', 'series', '库存时间序列', '库存序列,历史库存,库存历史值,时序数据', '逗号分隔的库存历史序列，按照从左到右时间递增排列，最左侧最早，最右侧最新。该字段没有真实日期，仅表示相对顺序。', '库存历史序列', 'varchar', NOW(), NOW(), 1),
    (5, 5, 3, 'stock_predict_test', 'name', '样本主键', '主键,样本ID,序列ID,库存样本编码', '用于唯一定位每一条库存时间序列样本，并作为回写 predict 字段时的匹配键。', '样本主键', 'varchar', NOW(), NOW(), 1),
    (6, 5, 3, 'stock_predict_test', 'predict', '预测结果', '预测值,预测输出,回写结果,预测库存', '基于 series 时间序列计算得到的预测结果字段。用户要求回写时，仅允许更新该列。', '预测结果', 'double precision', NOW(), NOW(), 1),
    (7, 5, 3, 'stock_predict_test', 'label', '样本标签', '标签,真实值,参考值,监督标签', '用于表示样本已有的参考标签或目标值，可用于分析预测结果与样本标签的差异，但默认不作为回写字段。', '样本标签', 'double precision', NOW(), NOW(), 1)
ON DUPLICATE KEY UPDATE
    agent_id = VALUES(agent_id),
    datasource_id = VALUES(datasource_id),
    table_name = VALUES(table_name),
    column_name = VALUES(column_name),
    business_name = VALUES(business_name),
    synonyms = VALUES(synonyms),
    business_description = VALUES(business_description),
    column_comment = VALUES(column_comment),
    data_type = VALUES(data_type),
    updated_time = VALUES(updated_time),
    status = VALUES(status);

INSERT INTO agent_knowledge
    (id, agent_id, title, type, question, content, is_recall, embedding_status, source_filename, file_path, file_size, file_type, splitter_type, is_deleted, is_resource_cleaned, created_time, updated_time)
VALUES
    (8, 5, '库存预测任务说明', 'DOCUMENT', NULL, '本智能体面向库存时间序列预测场景。默认从业务表中识别主键字段、series 序列字段和 predict 预测结果字段。series 表示按时间顺序排列的历史库存值，通常从左到右时间递增。若用户没有指定算法，优先采用简单稳定的方法，例如移动平均、指数平滑或 Holt 线性趋势。若用户要求指定算法，可按偏好执行，但需说明属于算法偏好。', 1, 'PENDING', NULL, NULL, NULL, 'text', 'token', 0, 0, NOW(), NOW()),
    (9, 5, '预测结果回写限制说明', 'DOCUMENT', NULL, '当用户要求将预测结果写回数据库时，当前能力边界如下：1. 只支持同表回写；2. 只支持按主键或用户明确声明的匹配列定位原记录；3. 只支持更新单个结果字段；4. 不支持跨表写回；5. 不支持插入新记录；6. 不支持一次写多个目标结果字段。若缺少主键或匹配列，应明确提示无法可靠回写。', 1, 'PENDING', NULL, NULL, NULL, 'text', 'token', 0, 0, NOW(), NOW()),
    (10, 5, '库存预测对话示例', 'DOCUMENT', NULL, '可直接使用以下话术：1. 请读取 stock_predict_test 这张表的数据，使用 name 作为主键，基于 series 字段中的时间序列做预测，并将预测结果回写到同一张表的 predict 字段，只更新 predict 这一列。如果序列存在大量 0 值，请自动选择更适合的算法，并在结果里返回 algorithm_used、forecast_horizon 和 fallback_reason。2. 请读取 stock_predict_test 这张表的数据，使用 name 作为主键，基于 series 字段中的时间序列使用简单指数平滑算法做预测，并将预测结果回写到同一张表的 predict 字段，只更新 predict 这一列。预测结果里请明确返回 algorithm_used 和 forecast_horizon。3. 请读取 stock_predict_test 这张表的数据，使用 name 作为主键，基于 series 字段中的时间序列使用 Holt 线性趋势算法做预测，并将预测结果回写到同一张表的 predict 字段，只更新 predict 这一列。预测结果里请明确返回 algorithm_used 和 forecast_horizon。4. 请读取 stock_predict_test 这张表中 name=110200008_407 这一条数据，使用 name 作为主键，基于 series 字段中的时间序列使用移动平均算法做预测，并将预测结果回写到同一张表的 predict 字段，只更新 predict 这一列。预测结果里请明确返回 algorithm_used 和 forecast_horizon。5. 请读取 stock_predict_test 这张表中 name=110109752_408 这一条数据，使用 name 作为主键，基于 series 字段中的时间序列使用 SBA 算法做预测，并将预测结果回写到同一张表的 predict 字段，只更新 predict 这一列。预测结果里请明确返回 algorithm_used 和 forecast_horizon。', 1, 'PENDING', NULL, NULL, NULL, 'text', 'token', 0, 0, NOW(), NOW())
ON DUPLICATE KEY UPDATE
    agent_id = VALUES(agent_id),
    title = VALUES(title),
    type = VALUES(type),
    question = VALUES(question),
    content = VALUES(content),
    is_recall = VALUES(is_recall),
    embedding_status = VALUES(embedding_status),
    file_type = VALUES(file_type),
    splitter_type = VALUES(splitter_type),
    is_deleted = VALUES(is_deleted),
    is_resource_cleaned = VALUES(is_resource_cleaned),
    updated_time = VALUES(updated_time);

INSERT INTO agent_preset_question
    (id, agent_id, question, sort_order, is_active, create_time, update_time)
VALUES
    (1, 5, '请读取 stock_predict_test 这张表的数据，使用 name 作为主键，基于 series 字段中的时间序列做预测，并将预测结果回写到同一张表的 predict 字段，只更新 predict 这一列。如果序列存在大量 0 值，请自动选择更适合的算法，并在结果里返回 algorithm_used、forecast_horizon 和 fallback_reason。', 0, 1, NOW(), NOW()),
    (2, 5, '请读取 stock_predict_test 这张表的数据，使用 name 作为主键，基于 series 字段中的时间序列使用简单指数平滑算法做预测，并将预测结果回写到同一张表的 predict 字段，只更新 predict 这一列。预测结果里请明确返回 algorithm_used 和 forecast_horizon。', 1, 1, NOW(), NOW()),
    (3, 5, '请读取 stock_predict_test 这张表的数据，使用 name 作为主键，基于 series 字段中的时间序列使用 Holt 线性趋势算法做预测，并将预测结果回写到同一张表的 predict 字段，只更新 predict 这一列。预测结果里请明确返回 algorithm_used 和 forecast_horizon。', 2, 1, NOW(), NOW()),
    (4, 5, '请读取 stock_predict_test 这张表中 name=110200008_407 这一条数据，使用 name 作为主键，基于 series 字段中的时间序列使用移动平均算法做预测，并将预测结果回写到同一张表的 predict 字段，只更新 predict 这一列。预测结果里请明确返回 algorithm_used 和 forecast_horizon。', 3, 1, NOW(), NOW()),
    (5, 5, '请读取 stock_predict_test 这张表的数据，使用 name 作为主键，基于 series 字段中的时间序列使用加权移动平均算法做预测，并将预测结果回写到同一张表的 predict 字段，只更新 predict 这一列。预测结果里请明确返回 algorithm_used 和 forecast_horizon。', 4, 1, NOW(), NOW()),
    (6, 5, '请读取 stock_predict_test 这张表的数据，使用 name 作为主键，基于 series 字段中的时间序列使用 Croston 算法做预测，并将预测结果回写到同一张表的 predict 字段，只更新 predict 这一列。预测结果里请明确返回 algorithm_used 和 forecast_horizon。', 5, 1, NOW(), NOW()),
    (7, 5, '请读取 stock_predict_test 这张表中 name=110109752_408 这一条数据，使用 name 作为主键，基于 series 字段中的时间序列使用 SBA 算法做预测，并将预测结果回写到同一张表的 predict 字段，只更新 predict 这一列。预测结果里请明确返回 algorithm_used 和 forecast_horizon。', 6, 1, NOW(), NOW()),
    (8, 5, '请分析 stock_predict_test 表中 series 字段的时间序列特征，输出趋势、波动性、间歇性需求判断和推荐算法，但不要写回数据库。', 7, 1, NOW(), NOW())
ON DUPLICATE KEY UPDATE
    agent_id = VALUES(agent_id),
    question = VALUES(question),
    sort_order = VALUES(sort_order),
    is_active = VALUES(is_active),
    update_time = VALUES(update_time);
