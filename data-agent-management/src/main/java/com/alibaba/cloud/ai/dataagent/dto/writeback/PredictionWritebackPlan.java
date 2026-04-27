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
package com.alibaba.cloud.ai.dataagent.dto.writeback;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 预测结果回写计划。
 */
@Data
@NoArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class PredictionWritebackPlan {

	@JsonProperty("table_name")
	private String tableName;

	@JsonProperty("target_column")
	private String targetColumn;

	@JsonProperty("match_columns")
	private List<String> matchColumns;

	private List<Row> rows;

	@JsonProperty("error_message")
	private String errorMessage;

	/**
	 * 单行回写数据。
	 */
	@Data
	@NoArgsConstructor
	@JsonIgnoreProperties(ignoreUnknown = true)
	public static class Row {

		@JsonProperty("match_values")
		private Map<String, Object> matchValues;

		@JsonProperty("target_value")
		private Object targetValue;

	}

}
