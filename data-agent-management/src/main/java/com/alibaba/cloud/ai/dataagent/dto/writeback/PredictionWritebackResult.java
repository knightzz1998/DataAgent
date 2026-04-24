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

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 预测结果回写结果。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PredictionWritebackResult {

	private boolean requested;

	private boolean success;

	private String tableName;

	private String targetColumn;

	private int totalRows;

	private int successCount;

	private int failedCount;

	private String message;

	/**
	 * 构造未请求回写结果。
	 * @return 未请求回写结果
	 */
	public static PredictionWritebackResult notRequested() {
		return PredictionWritebackResult.builder().requested(false).success(false).message("未请求数据库回写").build();
	}

	/**
	 * 构造失败结果。
	 * @param message 失败信息
	 * @return 失败结果
	 */
	public static PredictionWritebackResult failure(String message) {
		return PredictionWritebackResult.builder().requested(true).success(false).message(message).build();
	}

	/**
	 * 构造成功结果。
	 * @param tableName 目标表
	 * @param targetColumn 目标字段
	 * @param totalRows 总行数
	 * @param successCount 成功行数
	 * @param failedCount 失败行数
	 * @param message 结果消息
	 * @return 成功结果
	 */
	public static PredictionWritebackResult success(String tableName, String targetColumn, int totalRows,
			int successCount, int failedCount, String message) {
		return PredictionWritebackResult.builder()
			.requested(true)
			.success(true)
			.tableName(tableName)
			.targetColumn(targetColumn)
			.totalRows(totalRows)
			.successCount(successCount)
			.failedCount(failedCount)
			.message(message)
			.build();
	}

}
