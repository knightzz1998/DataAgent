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
import java.util.LinkedHashSet;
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

	private static final int WRITEBACK_BATCH_SIZE = 500;

	private static final Pattern SAFE_IDENTIFIER_PATTERN = Pattern.compile("^[\\p{L}\\p{N}_$]+$");

	private static final Pattern DECLARED_PRIMARY_KEY_PATTERN = Pattern
		.compile("(?:使用|用)([\\p{L}\\p{N}_$]+)作为主键");

	private static final Pattern DECLARED_MATCH_KEY_PATTERN = Pattern
		.compile("(?:按|按照)([\\p{L}\\p{N}_$]+)(?:字段)?(?:匹配|更新|定位)");

	private static final String DEFAULT_FORECAST_ALGORITHM = "简单指数平滑";

	private static final String DEFAULT_TREND_FORECAST_ALGORITHM = "Holt 线性趋势";

	private static final String DEFAULT_INTERMITTENT_FORECAST_ALGORITHM = "Croston 或 SBA";

	private static final List<ForecastAlgorithmDescriptor> SUPPORTED_FORECAST_ALGORITHMS = List.of(
			new ForecastAlgorithmDescriptor("移动平均", List.of("移动平均", "moving average")),
			new ForecastAlgorithmDescriptor("加权移动平均", List.of("加权移动平均", "weighted moving average")),
			new ForecastAlgorithmDescriptor("简单指数平滑", List.of("简单指数平滑", "指数平滑", "single exponential smoothing")),
			new ForecastAlgorithmDescriptor("Holt 线性趋势", List.of("holt", "holt线性趋势", "holt trend", "线性趋势法")),
			new ForecastAlgorithmDescriptor("Croston", List.of("croston")),
			new ForecastAlgorithmDescriptor("SBA", List.of("sba")));

	private static final List<String> UNSUPPORTED_FORECAST_ALGORITHMS = List.of("arima", "sarima", "prophet", "lstm",
			"gru", "transformer", "tft", "n-beats", "nbeats");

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
	 * 判断当前问题是否存在预测诉求。
	 * @param queries 用户问题文本列表
	 * @return 是否包含预测意图
	 */
	public boolean hasPredictionIntent(String... queries) {
		if (queries == null || queries.length == 0) {
			return false;
		}
		for (String query : queries) {
			if (StringUtils.isBlank(query)) {
				continue;
			}
			String normalizedQuery = query.replace(" ", "");
			if (normalizedQuery.contains("预测") || normalizedQuery.contains("forecast")
					|| normalizedQuery.contains("时间序列")) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 判断当前请求是否应直接进入数据分析流程。
	 * @param originalQuery 用户原始问题
	 * @param canonicalQuery 规范化问题
	 * @param schemaDTO 当前召回的表结构
	 * @return 是否跳过可行性大模型判断
	 */
	public boolean shouldBypassFeasibilityAssessment(String originalQuery, String canonicalQuery, SchemaDTO schemaDTO) {
		// 步骤1：必须同时具备预测与回写诉求，避免误放行普通分析请求。
		if (!hasPredictionIntent(originalQuery, canonicalQuery) || !hasWritebackIntent(originalQuery, canonicalQuery)) {
			return false;
		}

		// 步骤2：必须召回到可用表结构，且请求中能定位表或当前上下文仅剩一张候选表。
		if (schemaDTO == null || CollectionUtils.isEmpty(schemaDTO.getTable())) {
			return false;
		}
		if (schemaDTO.getTable().size() == 1) {
			return true;
		}
		String normalizedQuery = StringUtils.defaultIfBlank(originalQuery, canonicalQuery).replace(" ", "")
			.toLowerCase(Locale.ROOT);
		return schemaDTO.getTable()
			.stream()
			.map(TableDTO::getName)
			.filter(StringUtils::isNotBlank)
			.map(tableName -> tableName.toLowerCase(Locale.ROOT))
			.anyMatch(normalizedQuery::contains);
	}

	/**
	 * 构建直接进入数据分析流程的固定评估结果。
	 * @param canonicalQuery 规范化问题
	 * @return 评估结果文本
	 */
	public String buildDirectAnalysisAssessmentResult(String canonicalQuery) {
		return """
				【需求类型】：《数据分析》
				【语种类型】：《中文》
				【需求内容】：%s
				""".formatted(StringUtils.defaultIfBlank(canonicalQuery, "请执行当前预测分析请求"));
	}

	/**
	 * 构建库存预测算法补充要求。
	 * @param originalQuery 用户原始问题
	 * @return 算法补充要求
	 */
	public String buildForecastAlgorithmPromptSupplement(String originalQuery) {
		String normalizedQuery = normalizeQuery(originalQuery);
		String supportedAlgorithm = extractSupportedForecastAlgorithm(normalizedQuery);
		Set<String> unsupportedAlgorithms = extractUnsupportedForecastAlgorithms(normalizedQuery);
		boolean intermittentDemandHint = hasIntermittentDemandHint(normalizedQuery);
		String preferredAlgorithmText = StringUtils.defaultIfBlank(supportedAlgorithm, "未显式指定");
		String unsupportedAlgorithmText = CollectionUtils.isEmpty(unsupportedAlgorithms) ? "无"
				: String.join("、", unsupportedAlgorithms);
		String intermittentDemandText = intermittentDemandHint ? "用户已明确提到间歇性需求或大量 0 值。"
				: "用户未明确提到间歇性需求。";
		return """
				\n【库存预测算法补充要求】\n
				用户原始诉求：%s\n
				当前受控支持算法白名单：移动平均、加权移动平均、简单指数平滑、Holt 线性趋势、Croston、SBA。\n
				用户显式指定的受控算法偏好：%s\n
				用户提到但当前未纳入受控支持范围的算法：%s\n
				%s\n
				你必须遵守以下要求：\n
				1. 如果用户显式指定且命中白名单，执行计划和 Python 实现必须优先按该算法执行，并在最终 JSON 中返回 `algorithm_used`。\n
				2. 如果用户指定的算法不在白名单中，不要直接拒绝，应保留该偏好说明，并回退到最接近的受控算法，同时在最终 JSON 中返回 `fallback_reason`。\n
				3. 如果用户没有显式指定算法，默认优先使用 %s；若序列存在明显趋势，可优先使用 %s；若用户明确提到间歇性需求或后续数据判断大量 0 值，应优先使用 %s。\n
				4. 预测任务最终 JSON 除原有分析结果外，必须额外返回 `algorithm_used`、`forecast_horizon`；若发生回退，必须返回 `fallback_reason`。\n
				5. 禁止使用需要额外训练流程、额外安装依赖或当前白名单之外的复杂算法作为默认实现。\n
				6. Python 实现必须优先使用标准库纯 Python 写法，禁止依赖 pandas、numpy、scipy、statsmodels 等当前运行环境未内置保证可用的第三方库。\n
				"""
			.formatted(StringUtils.defaultIfBlank(originalQuery, "未提供原始问题"), preferredAlgorithmText,
					unsupportedAlgorithmText, intermittentDemandText, DEFAULT_FORECAST_ALGORITHM,
					DEFAULT_TREND_FORECAST_ALGORITHM, DEFAULT_INTERMITTENT_FORECAST_ALGORITHM);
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
				%s
				你制定执行计划时必须满足以下要求：\n
				1. 只允许规划写回当前分析来源的同一张表，禁止跨表写回、禁止 upsert、禁止插入新记录。\n
				2. 在生成预测结果前，相关 SQL 步骤必须保留目标表完整主键列，确保 Python 阶段能够逐行定位原表记录。\n
				3. Python 步骤必须基于输入数据输出结构化 `writeback_plan`，并明确目标表、目标字段、主键列及逐行回写值。\n
				4. 如果当前数据无法完整定位到原表主键，必须放弃回写，并在 `writeback_plan.error_message` 中给出原因。\n
				5. 最终计划仍需保留报告输出步骤，但不要把数据库写回替代为自由 SQL 更新。\n
				当前可回写表及主键信息如下：\n
				%s\n
				""".formatted(StringUtils.defaultIfBlank(originalQuery, "未提供原始问题"),
					buildDeclaredMatchColumnPrompt(originalQuery), buildTableSummary(schemaDTO));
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
				%s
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
				""".formatted(StringUtils.defaultIfBlank(originalQuery, "未提供原始问题"),
					buildDeclaredMatchColumnPrompt(originalQuery), buildTableSummary(schemaDTO));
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
			validateWritebackPlan(availableSchema, writebackPlan, userQuery);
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
			validateWritebackPlan(schemaDTO, writebackPlan, null);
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
	 * @param userQuery 用户原始问题
	 */
	private void validateWritebackPlan(SchemaDTO schemaDTO, PredictionWritebackPlan writebackPlan, String userQuery) {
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
		Set<String> matchColumns = writebackPlan.getMatchColumns()
			.stream()
			.map(column -> column.toLowerCase(Locale.ROOT))
			.collect(Collectors.toSet());
		Set<String> requiredMatchColumns = primaryKeys;
		if (primaryKeys.isEmpty()) {
			requiredMatchColumns = extractDeclaredMatchColumns(userQuery);
			if (requiredMatchColumns.isEmpty()) {
				throw new IllegalArgumentException("目标表缺少主键信息，且用户未显式指定匹配列，禁止执行自动回写");
			}
			log.info("目标表{}未声明数据库主键，按用户显式指定匹配列{}执行回写校验", targetTable.getName(), requiredMatchColumns);
		}
		if (!matchColumns.containsAll(requiredMatchColumns)) {
			throw new IllegalArgumentException("匹配列必须完整包含要求的定位列：" + requiredMatchColumns);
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

			int batchCount = (totalRows + WRITEBACK_BATCH_SIZE - 1) / WRITEBACK_BATCH_SIZE;
			for (int batchIndex = 0; batchIndex < batchCount; batchIndex++) {
				int fromIndex = batchIndex * WRITEBACK_BATCH_SIZE;
				int toIndex = Math.min(fromIndex + WRITEBACK_BATCH_SIZE, totalRows);
				List<PredictionWritebackPlan.Row> currentBatchRows = writebackPlan.getRows().subList(fromIndex, toIndex);
				log.info("开始执行预测结果分批回写，智能体ID={}，表={}，批次={}/{}，行数={}", agentId, writebackPlan.getTableName(),
						batchIndex + 1, batchCount, currentBatchRows.size());

				BatchWritebackSummary batchSummary = executeWritebackBatch(agentId, writebackPlan, preparedStatement,
						currentBatchRows);
				successCount += batchSummary.getSuccessCount();
				failedCount += batchSummary.getFailedCount();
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
	 * 执行单个回写批次。
	 * @param agentId 智能体ID
	 * @param writebackPlan 回写计划
	 * @param preparedStatement 预编译语句
	 * @param rows 当前批次回写行
	 * @return 批次执行结果
	 */
	private BatchWritebackSummary executeWritebackBatch(Long agentId, PredictionWritebackPlan writebackPlan,
			PreparedStatement preparedStatement, List<PredictionWritebackPlan.Row> rows) {
		int successCount = 0;
		int failedCount = 0;
		for (PredictionWritebackPlan.Row row : rows) {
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
				try {
					preparedStatement.clearParameters();
				}
				catch (Exception e) {
					log.error("清理预测结果回写参数失败，智能体ID={}，表={}", agentId, writebackPlan.getTableName(), e);
				}
			}
		}
		return new BatchWritebackSummary(successCount, failedCount);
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
	 * 分批回写结果汇总。
	 * @param successCount 成功行数
	 * @param failedCount 失败行数
	 */
	private static final class BatchWritebackSummary {

		private final int successCount;

		private final int failedCount;

		private BatchWritebackSummary(int successCount, int failedCount) {
			this.successCount = successCount;
			this.failedCount = failedCount;
		}

		private int getSuccessCount() {
			return successCount;
		}

		private int getFailedCount() {
			return failedCount;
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

	/**
	 * 构建用户显式主键补充说明。
	 * @param originalQuery 用户原始问题
	 * @return 补充说明
	 */
	private String buildDeclaredMatchColumnPrompt(String originalQuery) {
		Set<String> declaredMatchColumns = extractDeclaredMatchColumns(originalQuery);
		if (CollectionUtils.isEmpty(declaredMatchColumns)) {
			return "";
		}
		return "用户已显式指定用于定位原表记录的主键/匹配列：%s。若目标表未声明数据库主键，可按这些列生成 match_columns。\n"
			.formatted(String.join(",", declaredMatchColumns));
	}

	/**
	 * 从用户问题中提取显式声明的主键或匹配列。
	 * @param userQuery 用户问题
	 * @return 声明的匹配列集合
	 */
	private Set<String> extractDeclaredMatchColumns(String userQuery) {
		if (StringUtils.isBlank(userQuery)) {
			return Set.of();
		}
		String normalizedQuery = normalizeQuery(userQuery);
		Set<String> declaredColumns = new LinkedHashSet<>();
		collectDeclaredColumns(declaredColumns, DECLARED_PRIMARY_KEY_PATTERN, normalizedQuery);
		collectDeclaredColumns(declaredColumns, DECLARED_MATCH_KEY_PATTERN, normalizedQuery);
		return declaredColumns.stream().map(column -> column.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
	}

	/**
	 * 统一归一化用户问题文本。
	 * @param query 用户问题
	 * @return 归一化后的文本
	 */
	private String normalizeQuery(String query) {
		return StringUtils.defaultString(query).replace(" ", "").toLowerCase(Locale.ROOT);
	}

	/**
	 * 提取用户显式指定的受控算法。
	 * @param normalizedQuery 归一化后的问题文本
	 * @return 命中的受控算法名称
	 */
	private String extractSupportedForecastAlgorithm(String normalizedQuery) {
		if (StringUtils.isBlank(normalizedQuery)) {
			return null;
		}
		for (ForecastAlgorithmDescriptor descriptor : SUPPORTED_FORECAST_ALGORITHMS) {
			for (String alias : descriptor.aliases()) {
				if (normalizedQuery.contains(alias.toLowerCase(Locale.ROOT).replace(" ", ""))) {
					return descriptor.canonicalName();
				}
			}
		}
		return null;
	}

	/**
	 * 提取用户提及但当前未受控支持的算法。
	 * @param normalizedQuery 归一化后的问题文本
	 * @return 未受控支持的算法集合
	 */
	private Set<String> extractUnsupportedForecastAlgorithms(String normalizedQuery) {
		if (StringUtils.isBlank(normalizedQuery)) {
			return Set.of();
		}
		Set<String> unsupportedAlgorithms = new LinkedHashSet<>();
		for (String algorithm : UNSUPPORTED_FORECAST_ALGORITHMS) {
			if (normalizedQuery.contains(algorithm.toLowerCase(Locale.ROOT).replace(" ", ""))) {
				unsupportedAlgorithms.add(algorithm.toUpperCase(Locale.ROOT));
			}
		}
		return unsupportedAlgorithms;
	}

	/**
	 * 判断用户是否显式提到间歇性需求场景。
	 * @param normalizedQuery 归一化后的问题文本
	 * @return 是否命中间歇性需求提示
	 */
	private boolean hasIntermittentDemandHint(String normalizedQuery) {
		return StringUtils.isNotBlank(normalizedQuery) && (normalizedQuery.contains("间歇性需求")
				|| normalizedQuery.contains("大量0值") || normalizedQuery.contains("很多0值")
				|| normalizedQuery.contains("稀疏需求") || normalizedQuery.contains("断续需求"));
	}

	/**
	 * 按正则收集用户显式声明的匹配列。
	 * @param declaredColumns 结果集合
	 * @param pattern 匹配规则
	 * @param normalizedQuery 归一化后的问题文本
	 */
	private void collectDeclaredColumns(Set<String> declaredColumns, Pattern pattern, String normalizedQuery) {
		var matcher = pattern.matcher(normalizedQuery);
		while (matcher.find()) {
			String columnName = matcher.group(1);
			if (StringUtils.isNotBlank(columnName)) {
				declaredColumns.add(columnName);
			}
		}
	}

	/**
	 * 预测算法描述。
	 * @param canonicalName 标准算法名称
	 * @param aliases 别名列表
	 */
	private record ForecastAlgorithmDescriptor(String canonicalName, List<String> aliases) {
	}

}
