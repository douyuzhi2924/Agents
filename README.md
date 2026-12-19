# Agents — Mendix Agent Builder + 本地大模型 + PgVector 知识库

基于 Mendix **Agent Builder Starter App** 的实践项目：用本地 Ollama 模型和 PgVector 向量知识库，搭建一条设备报修多 Agent 流水线，以及人员知识库问答。

## 环境

| 组件 | 版本 |
| --- | --- |
| Mendix Studio Pro | 11.12.9 |
| 对话模型 | Ollama `qwen2.5:7b`（OpenAI 兼容接口 `http://localhost:11434/v1`） |
| 向量模型 | Ollama `bge-m3`（1024 维） |
| 向量库 | PostgreSQL 18 + pgvector，库名 `agents_kb` |

## 主要内容

- **RepairCrew**：分诊 → 诊断 → 报告 → 执行修复 四个 Agent，每步只检索自己的知识库（rc_triagekb / rc_diagnosiskb / rc_reportkb / rc_dealkb），检索在微流中完成，结果以 `{{KnowledgeContext}}` 传给 Agent。
- **维修知识库**页面：同一页面维护四个阶段的知识，一键写入向量库。
- **PersonKB**：员工信息知识库 + HR 问答 Agent。
- `_ai/`：需求与测试手册、Studio Pro MCP 调用脚本。

## 运行

1. 用 Studio Pro 11.12.9 打开 `Agents.mpr`，运行（依赖 `vendorlib/` 会自动下载）。
2. 安装 Ollama 并拉取 `qwen2.5:7b`、`bge-m3`；PostgreSQL 安装 pgvector 并建库 `agents_kb`。
3. 在应用中配置 OpenAI（Ollama 端点）、PgVector 连接和 App settings；Agent、密码等运行时配置存储在应用数据库中，不在仓库里。
4. 「维修知识库」→ 初始化演示数据 → 写入全部知识库；「报修单」→ 新建 → 打开流水线。

## 说明

- `javasource/openaiconnector/actions/Request_ChatCompletions_Stream.java` 补了 `setToolType("function")`（修复 Ollama 工具调用的二次请求报错），升级 OpenAI Connector 后需重新补上。
