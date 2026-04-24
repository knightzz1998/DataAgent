# DataAgent 对话式预测回写 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 支持用户在对话中要求“将预测结果写回当前数据源表字段”时，由 DataAgent 在预测完成后受控更新数据库。

**Architecture:** 复用现有 `SQL -> Python -> Report` 流程，不新增前端接口。在 `PythonGenerateNode` 中补充回写输出约束，在 `PythonExecuteNode` 中解析并执行受控回写，再由 `ReportGeneratorNode` 汇总写回结果。

**Tech Stack:** Spring Boot、StateGraph、MyBatis、JDBC、Jackson

---

### Task 1: 定义回写数据结构

**Files:**
- Create: `data-agent-management/src/main/java/com/alibaba/cloud/ai/dataagent/dto/writeback/PredictionWritebackPlan.java`
- Create: `data-agent-management/src/main/java/com/alibaba/cloud/ai/dataagent/dto/writeback/PredictionWritebackResult.java`

- [ ] 定义回写计划 DTO，包含目标表、目标字段、匹配列、回写行和错误信息
- [ ] 定义回写结果 DTO，包含是否请求、是否成功、成功/失败条数和结果消息

### Task 2: 实现受控写回服务

**Files:**
- Create: `data-agent-management/src/main/java/com/alibaba/cloud/ai/dataagent/service/writeback/PredictionWritebackService.java`

- [ ] 实现写回意图识别
- [ ] 实现 Python 输出中的 `writeback_plan` 严格解析
- [ ] 实现基于 Schema 的表、字段、主键校验
- [ ] 实现 JDBC 单行受控更新与结果统计

### Task 3: 接入 Python 执行链路

**Files:**
- Modify: `data-agent-management/src/main/java/com/alibaba/cloud/ai/dataagent/workflow/node/PythonGenerateNode.java`
- Modify: `data-agent-management/src/main/java/com/alibaba/cloud/ai/dataagent/workflow/node/PythonExecuteNode.java`
- Modify: `data-agent-management/src/main/java/com/alibaba/cloud/ai/dataagent/constant/Constant.java`
- Modify: `data-agent-management/src/main/java/com/alibaba/cloud/ai/dataagent/config/DataAgentConfiguration.java`

- [ ] 在 Python 生成提示中加入回写输出约束
- [ ] 在 Python 执行成功后尝试执行数据库回写
- [ ] 将写回结果放入图状态，供后续报告节点读取

### Task 4: 更新提示词与报告输出

**Files:**
- Modify: `data-agent-management/src/main/resources/prompts/planner.txt`
- Modify: `data-agent-management/src/main/resources/prompts/python-generator.txt`
- Modify: `data-agent-management/src/main/java/com/alibaba/cloud/ai/dataagent/workflow/node/ReportGeneratorNode.java`

- [ ] 引导 Planner 在写回诉求下生成明确的 Python 指令
- [ ] 引导 Python 返回结构化 `writeback_plan`
- [ ] 在最终报告中补充数据库写回摘要

### Task 5: 验证

**Files:**
- None

- [ ] 基于代码链路检查回写只在显式意图下触发
- [ ] 基于边界逻辑检查无主键、无目标字段、空回写行等失败场景
- [ ] 按仓库约束不新增单元测试，最终说明建议的接口联调验证点
