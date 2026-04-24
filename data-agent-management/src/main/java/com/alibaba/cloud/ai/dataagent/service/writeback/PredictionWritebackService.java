/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.alibaba.cloud.ai.dataagent.service.writeback;

import com.alibaba.cloud.ai.dataagent.bo.DbConfigBO;
import com.alibaba.cloud.ai.dataagent.connector.pool.DBConnectionPool;
import com.alibaba.cloud.ai.dataagent.connector.pool.DBConnectionPoolFactory;
import com.alibaba.cloud.ai.dataagent.dto.schema.SchemaDTO;
import com.alibaba.cloud.ai.dataagent.dto.schema.TableDTO;
import com.alibaba.cloud.ai.dataagent.dto.writeback.PredictionWritebackPlan;
import com.alibaba.cloud.ai.dataagent.dto.writeback.PredictionWritebackResult;
import com.alibaba.cloud.ai.dataagent.entity.AgentDatasource;
import com.alibaba.cloud.ai.dataagent.service.datasource.AgentDatasourceService;
import com.alibaba.cloud.ai.dataagent.service.schema.SchemaService;
import com.alibaba.cloud.ai.dataagent.util.DatabaseUtil;
import com.alibaba.cloud.ai.dataagent.util.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

/**
 * 预测结果数据库回写服务。
 */
@Slf4j
@Service
@AllArgsConstructor
public class PredictionWritebackService {

	private static final int MAX_WRITEBACK_ROW_COUNT = 500;

	private static final Pattern SAFE_IDENTIFIER_PATTERN = Pattern.compile("^[\\p{L}\\p{N}_$]+$");

	private final AgentDatasourceService agentDatasourceService;

	private final SchemaService schemaService;

	private final DatabaseUtil databaseUtil;

	private final DBConnectionPoolFactory connectionPoolFactory;

	private static final ObjectMapper OBJECT_MAPPER = JsonUtil.getObjectMapper();

	/**
	 * 判断当前问题是否存在回写诉求。
	 * @param queries 用户问题文本列表
	 * @return 是否包含回写意图
	 */
	public boolean hasWritebackIntent(String... queries) {
		if (queries == null || queries.length == 0) {
			return false;
		}
		for (String query : queries) {
			if (StringUtils.isBlank(query)) {
				continue;
			}
			String normalizedQuery = query.replace(" ", "");
			boolean hasWriteAction = normalizedQuery.contains("写回") || normalizedQuery.contains("回写")
					|| normalizedQuery.contains("回填") || normalizedQuery.contains("写入")
					|| normalizedQuery.contains("更新");
			boolean hasStorageTarget = normalizedQuery.contains("数据库") || normalizedQuery.contains("表")
					|| normalizedQuery.contains("字段") || normalizedQuery.contains("列");
			if (hasWriteAction && hasStorageTarget) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 构建 Planner 阶段的回写补充要求。
	 * @param originalQuery 用户原始问题
	 * @param schemaDTO 当前可用表结构
	 * @return Planner 补充要求
	 */
	public String buildPlannerPromptSupplement(String originalQuery, SchemaDTO schemaDTO) {
		return """
				\n【数据库回写规划补充要求】\n
				用户原始诉求：%s\n
				本次数据库回写仅支持：同表、按主键、更新单个结果字段。\n
				你制定执行计划时必须满足以下要求：\n
				1. 只允许规划写回当前分析来源的同一张表，禁止跨表写回、禁止 upsert、禁止插入新记录。\n
				2. 在生成预测结果前，相关 SQL 步骤必须保留目标表完整主键列，确保 Python 阶段能够逐行定位原表记录。\n
				3. Python 步骤必须基于输入数据输出结构化 `writeback_plan`，并明确目标表、目标字段、主键列及逐行回写值。\n
				4. 如果当前数据无法完整定位到原表主键，必须放弃回写，并在 `writeback_plan.error_message` 中给出原因。\n
				5. 最终计划仍需保留报告输出步骤，但不要把数据库写回替代为自由 SQL 更新。\n
				当前可回写表及主键信息如下：\n
				%s\n
				""".formatted(StringUtils.defaultIfBlank(originalQuery, "未提供原始问题"), buildTableSummary(schemaDTO));
	}

	/**
	 * 构建 Python 阶段的回写补充要求。
	 * @param originalQuery 用户原始问题
	 * @param schemaDTO 当前可用表结构
	 * @return 提示补充说明
	 */
	public String buildWritebackPromptSupplement(String originalQuery, SchemaDTO schemaDTO) {
		return """
				\n【数据库回写补充要求】\n
				用户原始诉求：%s\n
				本次仅支持：同表、按主键、更新单个结果字段。\n
				用户明确要求将预测结果写回数据库时，你最终输出的 JSON 顶层必须包含 `writeback_plan` 字段。\n
				`writeback_plan` 必须使用如下结构：\n
				{\n
				  "table_name": "目标表名",\n
				  "target_column": "待更新字段名",\n
				  "match_columns": ["用于定位原表记录的主键或唯一标识列"],\n
				  "rows": [\n
				    {\n
				      "match_values": {"主键列": "对应值"},\n
				      "target_value": 预测结果值\n
				    }\n
				  ],\n
				  "error_message": "无法安全回写时填写原因，否则可省略"\n
				}\n
				约束如下：\n
				1. `table_name` 必须来自当前 Schema。\n
				2. `target_column` 必须是目标表中已存在字段，并且只能填写一个字段。\n
				3. `match_columns` 必须完整包含目标表主键，且每一行都要给出完整 `match_values`。\n
				4. `rows` 中的每一条数据都必须来自当前输入数据推导出的原表记录，禁止猜测主键值。\n
				5. 如果无法从当前数据中安全定位到原表记录，必须返回 `error_message`，不要伪造回写计划。\n
				6. 普通分析结果仍然保留在原有 JSON 字段中，不要只返回 `writeback_plan`。\n
				当前可回写表及主键信息如下：\n
				%s\n
				""".formatted(StringUtils.defaultIfBlank(originalQuery, "未提供原始问题"), buildTableSummary(schemaDTO));
	}

	/**
	 * 处理预测结果回写。
	 * @param agentId 智能体ID
	 * @param userQuery 用户问题
	 * @param schemaDTO 当前表结构
	 * @param pythonOutput Python 输出
	 * @return 回写结果
	 */
	public PredictionWritebackResult handleWriteback(Long agentId, String userQuery, SchemaDTO schemaDTO,
			String pythonOutput) {
		if (!hasWritebackIntent(userQuery)) {
			return PredictionWritebackResult.notRequested();
		}
		if (agentId == null) {
			return PredictionWritebackResult.failure("当前会话缺少有效智能体ID，无法执行数据库回写");
		}
		try {
			PredictionWritebackPlan writebackPlan = parseWritebackPlan(pythonOutput);
			SchemaDTO availableSchema = ensureSchema(agentId, schemaDTO);
			validateWritebackPlan(availableSchema, writebackPlan);
			return executeWriteback(agentId, availableSchema, writebackPlan);
		}
		catch (IllegalArgumentException e) {
			log.error("预测结果回写校验失败，智能体ID={}，原因={}", agentId, e.getMessage());
			return PredictionWritebackResult.failure(e.getMessage());
		}
		catch (Exception e) {
			log.error("预测结果回写执行失败，智能体ID={}", agentId, e);
			return PredictionWritebackResult.failure("预测结果回写失败：" + e.getMessage());
		}
	}

	/**
	 * 直接执行结构化回写计划，供 MCP 工具等外部调用。
	 * @param agentId 智能体ID
	 * @param writebackPlan 回写计划
	 * @return 回写结果
	 */
	public PredictionWritebackResult executeWritebackPlan(Long agentId, PredictionWritebackPlan writebackPlan) {
		if (agentId == null) {
			return PredictionWritebackResult.failure("当前智能体ID不能为空");
		}
		try {
			SchemaDTO schemaDTO = ensureSchema(agentId, null);
			validateWritebackPlan(schemaDTO, writebackPlan);
			return executeWriteback(agentId, schemaDTO, writebackPlan);
		}
		catch (IllegalArgumentException e) {
			log.error("MCP预测结果回写校验失败，智能体ID={}，原因={}", agentId, e.getMessage());
			return PredictionWritebackResult.failure(e.getMessage());
		}
		catch (Exception e) {
			log.error("MCP预测结果回写执行失败，智能体ID={}", agentId, e);
			return PredictionWritebackResult.failure("预测结果回写失败：" + e.getMessage());
		}
	}

	/**
	 * 解析 Python 输出中的回写计划。
	 * @param pythonOutput Python 输出
	 * @return 回写计划
	 * @throws Exception 解析失败时抛出异常
	 */
	private PredictionWritebackPlan parseWritebackPlan(String pythonOutput) throws Exception {
		if (StringUtils.isBlank(pythonOutput)) {
			throw new IllegalArgumentException("Python 输出为空，无法生成回写计划");
		}

		JsonNode rootNode = OBJECT_MAPPER.readTree(pythonOutput);
		JsonNode planNode = rootNode.path("writeback_plan");
		if (planNode.isMissingNode() || planNode.isNull()) {
			throw new IllegalArgumentException("已识别到数据库回写诉求，但 Python 未返回 writeback_plan");
		}
		return OBJECT_MAPPER.treeToValue(planNode, PredictionWritebackPlan.class);
	}

	/**
	 * 确保当前回写拥有可用表结构。
	 * @param agentId 智能体ID
	 * @param schemaDTO 当前流程中的表结构
	 * @return 可用表结构
	 */
	private SchemaDTO ensureSchema(Long agentId, SchemaDTO schemaDTO) {
		if (schemaDTO != null && !CollectionUtils.isEmpty(schemaDTO.getTable())) {
			return schemaDTO;
		}
		return loadActiveDatasourceSchema(agentId);
	}

	/**
	 * 按智能体当前激活数据源加载可回写表结构。
	 * @param agentId 智能体ID
	 * @return Schema 结构
	 */
	private SchemaDTO loadActiveDatasourceSchema(Long agentId) {
		// 步骤1：获取当前智能体激活数据源及其选中的表。
		AgentDatasource activeDatasource = agentDatasourceService.getCurrentAgentDatasource(agentId);
		Integer datasourceId = activeDatasource.getDatasourceId();
		List<String> tables = activeDatasource.getSelectTables();
		if (datasourceId == null) {
			throw new IllegalArgumentException("当前智能体缺少激活数据源配置");
		}
		if (CollectionUtils.isEmpty(tables)) {
			throw new IllegalArgumentException("当前智能体未配置可回写数据表，请先选择并初始化数据表");
		}

		// 步骤2：从向量存储中读取表与列文档，恢复当前智能体可用 Schema。
		List<Document> tableDocuments = schemaService.getTableDocuments(datasourceId, tables);
		List<Document> columnDocuments = schemaService.getColumnDocumentsByTableName(datasourceId, tables);
		if (CollectionUtils.isEmpty(tableDocuments) || CollectionUtils.isEmpty(columnDocuments)) {
			throw new IllegalArgumentException("当前智能体尚未初始化表结构，请先执行数据源初始化");
		}

		// 步骤3：组装 SchemaDTO，供后续回写校验复用。
		SchemaDTO schemaDTO = new SchemaDTO();
		schemaService.extractDatabaseName(schemaDTO, databaseUtil.getAgentDbConfig(agentId));
		schemaService.buildSchemaFromDocuments(String.valueOf(agentId), columnDocuments, tableDocuments, schemaDTO);
		if (CollectionUtils.isEmpty(schemaDTO.getTable())) {
			throw new IllegalArgumentException("当前智能体缺少可用表结构，无法执行回写");
		}
		return schemaDTO;
	}

	/**
	 * 校验回写计划。
	 * @param schemaDTO 当前表结构
	 * @param writebackPlan 回写计划
	 */
	private void validateWritebackPlan(SchemaDTO schemaDTO, PredictionWritebackPlan writebackPlan) {
		if (writebackPlan == null) {
			throw new IllegalArgumentException("回写计划为空");
		}
		if (StringUtils.isNotBlank(writebackPlan.getErrorMessage())) {
			throw new IllegalArgumentException("模型未生成可执行回写计划：" + writebackPlan.getErrorMessage());
		}
		if (StringUtils.isBlank(writebackPlan.getTableName())) {
			throw new IllegalArgumentException("回写计划缺少目标表名");
		}
		if (StringUtils.isBlank(writebackPlan.getTargetColumn())) {
			throw new IllegalArgumentException("回写计划缺少目标字段");
		}
		if (CollectionUtils.isEmpty(writebackPlan.getMatchColumns())) {
			throw new IllegalArgumentException("回写计划缺少匹配列");
		}
		if (CollectionUtils.isEmpty(writebackPlan.getRows())) {
			throw new IllegalArgumentException("回写计划没有可执行的回写数据");
		}
		if (writebackPlan.getRows().size() > MAX_WRITEBACK_ROW_COUNT) {
			throw new IllegalArgumentException("单次回写行数超过限制：" + MAX_WRITEBACK_ROW_COUNT);
		}

		TableDTO targetTable = findTargetTable(schemaDTO, writebackPlan.getTableName());
		validateIdentifier(writebackPlan.getTableName(), "目标表名");
		validateIdentifier(writebackPlan.getTargetColumn(), "目标字段");
		writebackPlan.getMatchColumns().forEach(column -> validateIdentifier(column, "匹配列"));

		Set<String> tableColumns = targetTable.getColumn()
			.stream()
			.map(column -> column.getName().toLowerCase(Locale.ROOT))
			.collect(Collectors.toSet());
		if (!tableColumns.contains(writebackPlan.getTargetColumn().toLowerCase(Locale.ROOT))) {
			throw new IllegalArgumentException("目标字段不存在：" + writebackPlan.getTargetColumn());
		}

		Set<String> primaryKeys = targetTable.getPrimaryKeys() == null ? Set.of()
				: targetTable.getPrimaryKeys().stream().map(key -> key.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
		if (primaryKeys.isEmpty()) {
			throw new IllegalArgumentException("目标表缺少主键信息，禁止执行自动回写");
		}

		Set<String> matchColumns = writebackPlan.getMatchColumns()
			.stream()
			.map(column -> column.toLowerCase(Locale.ROOT))
			.collect(Collectors.toSet());
		if (!matchColumns.containsAll(primaryKeys)) {
			throw new IllegalArgumentException("匹配列必须完整包含目标表主键：" + targetTable.getPrimaryKeys());
		}
		if (matchColumns.contains(writebackPlan.getTargetColumn().toLowerCase(Locale.ROOT))) {
			throw new IllegalArgumentException("目标字段不能同时作为匹配列");
		}

		for (PredictionWritebackPlan.Row row : writebackPlan.getRows()) {
			if (row == null || row.getMatchValues() == null || row.getMatchValues().isEmpty()) {
				throw new IllegalArgumentException("回写行缺少匹配值");
			}
			for (String matchColumn : writebackPlan.getMatchColumns()) {
				if (!row.getMatchValues().containsKey(matchColumn)) {
					throw new IllegalArgumentException("回写行缺少匹配列值：" + matchColumn);
				}
			}
		}
	}

	/**
	 * 执行数据库回写。
	 * @param agentId 智能体ID
	 * @param schemaDTO 当前 Schema
	 * @param writebackPlan 回写计划
	 * @return 回写结果
	 * @throws Exception 执行失败时抛出异常
	 */
	private PredictionWritebackResult executeWriteback(Long agentId, SchemaDTO schemaDTO,
			PredictionWritebackPlan writebackPlan) throws Exception {
		AgentDatasource activeDatasource = agentDatasourceService.getCurrentAgentDatasource(agentId);
		if (activeDatasource.getDatasource() == null) {
			throw new IllegalArgumentException("当前智能体缺少激活数据源配置");
		}
		DbConfigBO dbConfig = databaseUtil.getAgentDbConfig(agentId);
		DBConnectionPool connectionPool = connectionPoolFactory.getPoolByDbType(activeDatasource.getDatasource().getType());
		if (connectionPool == null) {
			throw new IllegalArgumentException("未找到可用数据库连接池");
		}

		String updateSql = buildUpdateSql(activeDatasource.getDatasource().getType(), schemaDTO, writebackPlan);
		int totalRows = writebackPlan.getRows().size();
		int successCount = 0;
		int failedCount = 0;

		try (Connection connection = connectionPool.getConnection(dbConfig);
				PreparedStatement preparedStatement = connection.prepareStatement(updateSql)) {
			prepareSchema(connection, dbConfig, activeDatasource.getDatasource().getType());

			for (PredictionWritebackPlan.Row row : writebackPlan.getRows()) {
				try {
					fillPreparedStatement(preparedStatement, writebackPlan, row);
					int updatedRows = preparedStatement.executeUpdate();
					if (updatedRows > 0) {
						successCount++;
					}
					else {
						failedCount++;
					}
				}
				catch (Exception e) {
					failedCount++;
					log.error("单行预测结果回写失败，智能体ID={}，表={}，匹配值={}", agentId, writebackPlan.getTableName(),
							row.getMatchValues(), e);
				}
				finally {
					preparedStatement.clearParameters();
				}
			}
		}

		String message = "预测结果已写回数据库：成功 %d 条，失败 %d 条".formatted(successCount, failedCount);
		return PredictionWritebackResult.success(writebackPlan.getTableName(), writebackPlan.getTargetColumn(), totalRows,
				successCount, failedCount, message);
	}

	/**
	 * 构建 Update SQL。
	 * @param datasourceType 数据源类型
	 * @param schemaDTO 当前 Schema
	 * @param writebackPlan 回写计划
	 * @return Update SQL
	 */
	private String buildUpdateSql(String datasourceType, SchemaDTO schemaDTO, PredictionWritebackPlan writebackPlan) {
		TableDTO tableDTO = findTargetTable(schemaDTO, writebackPlan.getTableName());
		String tableName = quoteIdentifier(tableDTO.getName(), datasourceType);
		String targetColumn = quoteIdentifier(writebackPlan.getTargetColumn(), datasourceType);
		List<String> whereClauses = writebackPlan.getMatchColumns()
			.stream()
			.map(column -> quoteIdentifier(column, datasourceType) + " = ?")
			.toList();
		return "UPDATE " + tableName + " SET " + targetColumn + " = ? WHERE " + String.join(" AND ", whereClauses);
	}

	/**
	 * 按顺序填充 PreparedStatement。
	 * @param preparedStatement 预编译语句
	 * @param writebackPlan 回写计划
	 * @param row 回写数据
	 * @throws Exception 设置参数失败时抛出异常
	 */
	private void fillPreparedStatement(PreparedStatement preparedStatement, PredictionWritebackPlan writebackPlan,
			PredictionWritebackPlan.Row row) throws Exception {
		int parameterIndex = 1;
		preparedStatement.setObject(parameterIndex++, row.getTargetValue());
		for (String matchColumn : writebackPlan.getMatchColumns()) {
			preparedStatement.setObject(parameterIndex++, row.getMatchValues().get(matchColumn));
		}
	}

	/**
	 * 按数据库类型切换 schema。
	 * @param connection 数据库连接
	 * @param dbConfig 数据库配置
	 * @param datasourceType 数据源类型
	 * @throws Exception 切换失败时抛出异常
	 */
	private void prepareSchema(Connection connection, DbConfigBO dbConfig, String datasourceType) throws Exception {
		if (StringUtils.isBlank(dbConfig.getSchema())) {
			return;
		}
		String schema = quoteIdentifier(dbConfig.getSchema(), datasourceType);
		try (Statement statement = connection.createStatement()) {
			if (Objects.equals("postgresql", datasourceType) || Objects.equals("postgresql-vpc", datasourceType)
					|| Objects.equals("hologress", datasourceType)) {
				statement.execute("set search_path to " + schema);
				return;
			}
			if (Objects.equals("mysql", datasourceType) || Objects.equals("mysql-vpc", datasourceType)
					|| Objects.equals("h2", datasourceType)) {
				statement.execute("use " + schema);
				return;
			}
			if (Objects.equals("oracle", datasourceType) || Objects.equals("dameng", datasourceType)) {
				statement.execute("ALTER SESSION SET CURRENT_SCHEMA = " + schema);
			}
		}
	}

	/**
	 * 从 Schema 中查找目标表。
	 * @param schemaDTO 当前 Schema
	 * @param tableName 表名
	 * @return 目标表
	 */
	private TableDTO findTargetTable(SchemaDTO schemaDTO, String tableName) {
		if (schemaDTO == null || CollectionUtils.isEmpty(schemaDTO.getTable())) {
			throw new IllegalArgumentException("当前上下文缺少可用表结构，无法执行回写");
		}
		return schemaDTO.getTable()
			.stream()
			.filter(table -> StringUtils.equalsIgnoreCase(table.getName(), tableName))
			.findFirst()
			.orElseThrow(() -> new IllegalArgumentException("目标表不存在于当前 Schema：" + tableName));
	}

	/**
	 * 校验标识符是否合法。
	 * @param identifier 标识符
	 * @param fieldName 字段名
	 */
	private void validateIdentifier(String identifier, String fieldName) {
		if (!SAFE_IDENTIFIER_PATTERN.matcher(identifier).matches()) {
			throw new IllegalArgumentException(fieldName + "包含非法字符：" + identifier);
		}
	}

	/**
	 * 对数据库标识符进行转义。
	 * @param identifier 原始标识符
	 * @param datasourceType 数据源类型
	 * @return 转义后的标识符
	 */
	private String quoteIdentifier(String identifier, String datasourceType) {
		if (Objects.equals("sqlserver", datasourceType)) {
			return "[" + identifier.replace("]", "]]") + "]";
		}
		if (Objects.equals("mysql", datasourceType) || Objects.equals("mysql-vpc", datasourceType)
				|| Objects.equals("h2", datasourceType) || Objects.equals("hive", datasourceType)) {
			return "`" + identifier.replace("`", "``") + "`";
		}
		return "\"" + identifier.replace("\"", "\"\"") + "\"";
	}

	/**
	 * 构建表及主键摘要。
	 * @param schemaDTO 当前 Schema
	 * @return 摘要字符串
	 */
	private String buildTableSummary(SchemaDTO schemaDTO) {
		if (schemaDTO == null || CollectionUtils.isEmpty(schemaDTO.getTable())) {
			return "当前无可用表结构";
		}
		List<String> summaries = new ArrayList<>();
		for (TableDTO tableDTO : schemaDTO.getTable()) {
			String primaryKeys = CollectionUtils.isEmpty(tableDTO.getPrimaryKeys()) ? "无主键"
					: String.join(",", tableDTO.getPrimaryKeys());
			summaries.add("- 表名: %s, 主键: %s".formatted(tableDTO.getName(), primaryKeys));
		}
		return String.join("\n", summaries);
	}

}
