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
package com.alibaba.cloud.ai.dataagent.service.mcp;

import com.alibaba.cloud.ai.dataagent.dto.writeback.PredictionWritebackPlan;
import com.alibaba.cloud.ai.dataagent.dto.writeback.PredictionWritebackResult;
import com.alibaba.cloud.ai.dataagent.entity.Agent;
import com.alibaba.cloud.ai.dataagent.mapper.AgentMapper;
import com.alibaba.cloud.ai.dataagent.service.graph.GraphService;
import com.alibaba.cloud.ai.dataagent.service.writeback.PredictionWritebackService;
import com.alibaba.cloud.ai.graph.exception.GraphRunnerException;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import lombok.AllArgsConstructor;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.util.List;

// 封装Mcp 服务
@Service
@AllArgsConstructor
public class McpServerService {

	private final AgentMapper agentMapper;

	private GraphService graphService;

	private final PredictionWritebackService predictionWritebackService;

	public record AgentListRequest(
			@JsonPropertyDescription("按状态过滤，例如 '状态：draft-待发布，published-已发布，offline-已下线") String status,

			@JsonPropertyDescription("按关键词搜索智能体名称或描述") String keyword) {
	}

	@Tool(description = "查询智能体列表，支持按状态和关键词过滤。可以根据智能体的状态（如已发布PUBLISHED、草稿DRAFT等）进行过滤，也可以通过关键词搜索智能体的名称、描述或标签。返回按创建时间降序排列的智能体列表。")
	public List<Agent> listAgentsToolCallback(AgentListRequest agentListRequest) {
		return agentMapper.findByConditions(agentListRequest.status(), agentListRequest.keyword());
	}

	// NL2SQL 请求参数
	public record Nl2SqlRequest(@JsonPropertyDescription("自然语言查询描述，例如：'查询销售额最高的10个产品'") String naturalQuery,
			@JsonPropertyDescription("智能体ID，用于指定使用哪个智能体进行NL2SQL转换") String agentId) {
	}

	@Tool(description = "将自然语言查询转换为SQL语句。使用指定的智能体将用户的自然语言查询描述转换为可执行的SQL语句，支持复杂的数据查询需求。")
	public String nl2SqlToolCallback(Nl2SqlRequest nl2SqlRequest) throws GraphRunnerException {
		Assert.hasText(nl2SqlRequest.agentId(), "AgentId cannot be empty");
		Assert.hasText(nl2SqlRequest.naturalQuery(), "Natural query cannot be empty");
		return graphService.nl2sql(nl2SqlRequest.naturalQuery(), nl2SqlRequest.agentId());
	}

	public record PredictionWritebackToolRequest(
			@JsonPropertyDescription("智能体ID，仅允许写入该智能体当前激活的数据源") String agentId,
			@JsonPropertyDescription("目标表名，仅支持当前分析来源的同一张表") String tableName,
			@JsonPropertyDescription("待更新字段名，仅支持单个结果字段") String targetColumn,
			@JsonPropertyDescription("用于定位原表记录的匹配列，必须完整包含目标表主键") List<String> matchColumns,
			@JsonPropertyDescription("逐行回写数据列表，每行需包含 match_values 和 target_value") List<PredictionWritebackPlan.Row> rows) {
	}

	@Tool(description = "将预测结果按主键写回数据库。仅支持当前智能体激活数据源中的同表、单字段更新，不支持跨表、upsert 或任意 SQL。")
	public PredictionWritebackResult savePredictionResultToolCallback(
			PredictionWritebackToolRequest predictionWritebackToolRequest) {
		if (predictionWritebackToolRequest == null) {
			return PredictionWritebackResult.failure("回写请求不能为空");
		}
		if (!StringUtils.hasText(predictionWritebackToolRequest.agentId())) {
			return PredictionWritebackResult.failure("智能体ID不能为空");
		}
		if (!StringUtils.hasText(predictionWritebackToolRequest.tableName())) {
			return PredictionWritebackResult.failure("目标表名不能为空");
		}
		if (!StringUtils.hasText(predictionWritebackToolRequest.targetColumn())) {
			return PredictionWritebackResult.failure("目标字段不能为空");
		}
		if (CollectionUtils.isEmpty(predictionWritebackToolRequest.matchColumns())) {
			return PredictionWritebackResult.failure("匹配列不能为空");
		}
		if (CollectionUtils.isEmpty(predictionWritebackToolRequest.rows())) {
			return PredictionWritebackResult.failure("回写数据不能为空");
		}
		Long agentId;
		try {
			agentId = Long.valueOf(predictionWritebackToolRequest.agentId());
		}
		catch (NumberFormatException e) {
			return PredictionWritebackResult.failure("智能体ID格式非法");
		}

		PredictionWritebackPlan writebackPlan = new PredictionWritebackPlan();
		writebackPlan.setTableName(predictionWritebackToolRequest.tableName());
		writebackPlan.setTargetColumn(predictionWritebackToolRequest.targetColumn());
		writebackPlan.setMatchColumns(predictionWritebackToolRequest.matchColumns());
		writebackPlan.setRows(predictionWritebackToolRequest.rows());
		return predictionWritebackService.executeWritebackPlan(agentId, writebackPlan);
	}

}
