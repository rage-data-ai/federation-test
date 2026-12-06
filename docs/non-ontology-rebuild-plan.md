# 本体以外：删除 / 重构规划（AgentScope 编排版）

状态：阶段 0–2 已执行（2026-12-06 Asia/Shanghai）；阶段 3/4 部分完成（导航精简、起草 API 拆除）  
前提：

- 本体核已定：`docs/stardog-aligned-feature-list.md`（类/属性/关系/公理、P1/P2/P3 SPARQL、向量默认必存）
- **编排选型：阿里 AgentScope Java 2.x**（含 DashScope 模型）；**不上 Tinyflow**；自研 ChatFlow / LangChain4j `AiServices` 问数主路径退役

本规划只谈本体包以外怎么拆、删、重建；**确认后按阶段开 PR 执行**。

---

## 1. 一句话结论

**本体是产品核；问数编排改由 AgentScope 承担；平台薄层（鉴权 / 数据源 / SQL）瘦身保留。**  
AgentScope 负责智能体编排（工具循环、多步流水线、会话）；不另引 Tinyflow 可视化引擎，避免双编排器。

| 层级 | 范围 | 策略 |
| --- | --- | --- |
| L0 本体核 | `ontology/**`、本体控制台、P1/P2/P3、术语向量必存 | **保留** |
| L1 平台薄层 | 鉴权、数据源、元数据、Query/Trino、联邦库、配置 | **瘦身保留** |
| L2 旧编排面 | LangChain4j `AiServices` / `@Tool` 问数、`AskService` 巨石、ChatFlow/Apps | **删除 → AgentScope 重建** |
| L2b 附属产品 | 知识库 / 反馈 / 提示词 UI | 一期冻结或旁路；二期挂 AgentScope 工具 |
| L3 死码 | 表起草主入口、Spark 501、旧五段树文案 | **直接删** |

---

## 2. 为什么用 AgentScope（而不是 Tinyflow / 续用 LangChain4j）

| 能力 | 现状 LangChain4j | AgentScope Java | Tinyflow |
| --- | --- | --- | --- |
| 单轮补全 | `LlmClient.complete` | ChatModel / DashScope | 节点内需再接模型适配 |
| 工具型 Agent | `AiServices` + `@Tool` | `ReActAgent` / Toolkit | 流程节点，不是原生 ReAct |
| 多步编排 | 硬编码 stage / ChatFlow DAG | **框架内流水线 / Harness / 多 Agent** | 可视化 Chain JSON |
| 通义官方 | OpenAI 兼容 URL 曲线接入 | **DashScope 一等公民** | 需另接 support 模块 |
| 本仓库取舍 | 退役问数主路径 | **选定为编排与模型栈** | **不做**（避免与 AgentScope 抢编排） |

控制台若以后要「拖拽画布」，再单独立项；MVP **程序化 Agent + 固定问数流水线** 即可。

---

## 3. 目标架构

```
┌─────────────────────── 控制台 ───────────────────────┐
│  本体（L0）  │  新问数（SSE）  │  数据源  │  登录/Setup │
└──────┬───────────────┬───────────────┬───────────────┘
       │               │               │
  P1/P2/P3 SPARQL      │               │
       │               ▼               ▼
       │    ┌──── Ask Runtime（薄门面）────┐
       │    │  构造 RuntimeContext         │
       │    │  调用 AgentScope 编排        │
       │    │  把事件映射为 SSE            │
       │    └─────────────┬───────────────┘
       │                  ▼
       │    ┌──── AgentScope Java ────────┐
       │    │  Model: dashscope:qwen-*    │
       │    │  Agent / Pipeline:          │
       │    │    align → tbox → sql → answer
       │    │  Tools（Java 实现，注册进 Toolkit）:
       │    │    · ontology.align / sparql / neighborhood
       │    │    · metadata.verify
       │    │    · query.executeSql（只读守卫）
       │    │    · （可选）knowledge.search
       │    └─────────────┬───────────────┘
       └──────────────────┼───────────────┘
                          ▼
              L1：Auth · Catalog · Metadata · QueryService · federal DB
```

**固定问数流水线（默认图，代码配置，非拖拽）：**

1. **align** — 概念对齐（字面 + 必存向量索引）  
2. **tbox** — SPARQL 扩邻域（复用 `OntologySparqlTemplates`）  
3. **plan** — Agent 生成/修订只读 SQL（工具读 BusinessContext）  
4. **sql** — `QueryService` 执行（SqlGuard）  
5. **answer** — 摘要；不足则 **clarify**  

澄清轮可再进 AgentScope 工具循环；**不再**以旧 `InsightSession` + LangChain4j 为主路径。

---

## 4. 现状盘点 → 处置

| 模块 | 作用 | 处置 |
| --- | --- | --- |
| `security` / `account` | 登录角色 ACL | L1 保留 |
| `catalog` + Datasource UI | 数据源 / Trino | L1 保留 |
| `metadata` | 表列快照 | L1 保留；工具化给 Agent |
| `engine` / `router` / `sql` / `QueryService` | 联邦执行 | L1 保留；工具化 |
| `llm` + LangChain4j | OpenAI/Anthropic + AiServices | **替换为 AgentScope + DashScope**；`LlmClient` 可薄封装或删除 |
| `store` / `cache` / `vector` | federal / Milvus | L1 保留；Milvus 可选 |
| `ask/AskService` + ontologytools 中的 Agent 面 | 问数巨石 | **删主路径**；对齐/SPARQL 逻辑抽到工具与 Runtime |
| `ask/ontologytools` 检索/向量 | 对齐能力 | **保留算法**，改由 AgentScope Tool 调用 |
| `chatflow` + Apps / Plaza UI | 自研 DAG | **删除**（编排交给 AgentScope；应用入口二期再做「发布某 Agent 配置」） |
| Knowledge / Feedback / Prompt | 附属 | 一期菜单隐藏或只读；二期 Tool |
| `ontology/draft` | 表起草 | L3 删入口 |

控制台 MVP：**登录/Setup + 数据源 + 本体 + 新问数**。  
不保留 ChatFlow 编辑器；**不上 Tinyflow**。

---

## 5. AgentScope 落地要点

### 5.1 依赖（示意）

```xml
<!-- 版本以当时稳定的 AgentScope Java 2.x 为准 -->
<dependency>
  <groupId>io.agentscope</groupId>
  <artifactId>agentscope-core</artifactId>
</dependency>
<dependency>
  <groupId>io.agentscope</groupId>
  <artifactId>agentscope-extensions-model-dashscope</artifactId>
</dependency>
```

环境 / 配置：`DASHSCOPE_API_KEY` 或控制台写入的密钥；模型 id 形如 `dashscope:qwen-plus`。

### 5.2 配置面（替换现「协议 openai/anthropic」）

| 字段 | 含义 |
| --- | --- |
| `provider` | 默认 `dashscope`（可保留 openai 兼容作逃生舱，非主路径） |
| `model` | `qwen-plus` / `qwen-max` 等 |
| `apiKey` | DashScope Key |
| （可选）`baseUrl` | 专有云 / VPC 端点 |

前端 `models.ts` 预设改为通义系列；去掉「编排依赖 LangChain4j 协议」的心智。

### 5.3 工具边界（必须白名单）

只注册只读、可审计工具，例如：

| Tool | 实现归属 |
| --- | --- |
| `align_question` | 现 `BusinessContextBuilder` |
| `sparql_select` | `OntologyQueryService` + `OntologySparqlGuard` |
| `class_neighborhood` | `OntologySparqlTemplates` |
| `verify_metadata` | `MetadataVerifier` |
| `run_readonly_sql` | `QueryService` + `SqlGuard` |
| `search_knowledge` | 可选，二期 |

禁止：任意写库、任意外部 SERVICE SPARQL、无守卫 SQL。

### 5.4 与本体三条路径的关系

| 路径 | 谁用 |
| --- | --- |
| P1 `/sparql`、P2 `/query-builder` | 控制台 / 调试；**不强制**经 Agent |
| P3 `/nl-query` | 可改为 AgentScope 生成受限 SPARQL，或保留模板降级 |
| 问数主路径 | **必须**经 AgentScope 流水线（align→tbox→sql→answer） |

---

## 6. 删除清单

### 6.1 L3 立刻可删

- 表起草控制台主入口与 SSE 主叙事  
- Spark 501 桩（若无引用）  
- 旧本体五段树文案 / 路由残留  

### 6.2 L2 随 AgentScope 上线删除

- `AskService` 内 `AiServices.builder` / Analyst 主路径  
- `InsightSession` 作为默认工具宿主（逻辑迁 Tool）  
- `chatflow/**`、`FlowController` 编排运行时、Apps 编辑器与 Plaza（或整模块移出默认构建）  
- pom 中问数主路径对 `langchain4j` 的硬依赖（若无残留 OpenAI 逃生舱可暂留 core；目标去掉 AiServices）  

### 6.3 明确不删（L1 + L0）

- 本体 CRUD / SPARQL / 向量索引  
- Auth、Catalog、Metadata、Query 管道、FederalDataSource、Docker MySQL+Trino  

---

## 7. 分阶段实施

### 阶段 0 — 契约与依赖（本规划确认后）

- 冻结本文与 SSE 事件名（§8）  
- 引入 AgentScope + DashScope 依赖，打通「ping 通义」健康检查  
- 分支策略：`ask-agentscope` 旁路，旧 Ask 仍可开关回退  

### 阶段 1 — AskRuntime + 最小 Agent 流水线

- 实现 `AskRuntime` 门面 → AgentScope Pipeline/Agent  
- 注册 align / neighborhood / run_sql 三个工具  
- `POST /api/v1/ask` 切到 Runtime；旧 `AskService` Deprecated  
- 新问数页最小 UI（对齐证据 + SQL + 答案）  
- **验收**：有映射的种子问题能跑通 align→SPARQL 邻域→SQL→答案  

### 阶段 2 — 拆除旧编排

- 删 AiServices 主路径、ChatFlow 运行时与 Apps 编辑器入口  
- e2e 改新问数；文档淘汰 chatflow 阶段叙事为主文档  
- P3 NL 可选切 AgentScope  

### 阶段 3 — 附属能力挂回

- knowledge / feedback / prompt 以 Tool + 只读 API 挂回  
- （可选）「应用」= 发布一组 Agent 系统提示词与工具白名单，**不是** DAG 编辑器  

### 阶段 4 — L1 瘦身

- 导航只留：本体 / 问数 / 数据源 / 设置  
- Milvus compose 可选 profile  
- 清理无用 LangChain4j 依赖  

---

## 8. 新 Ask SSE 契约（草案）

```
POST /api/v1/ask   SSE
  run      { id }
  align    { status, confidence, hits[] }
  tbox     { concepts[], relations[], attributes[], sparql? }
  agent    { thought? | tool: name, args, resultSummary }  # AgentScope 可观测
  sql      { sql, engine }
  answer   { text, rows? }
  clarify  { message, candidates[] }
  error    { message }
```

废弃：旧 stage 协议（`knowledge` / `ontology` / `metadata` / `insight` 固定序列）作为稳定对外契约。

---

## 9. 风险与原则

| 风险 | 对策 |
| --- | --- |
| AgentScope 与 Spring 生命周期 | Agent/Toolkit 按请求或按会话创建；密钥不进日志 |
| 工具幻觉调写接口 | 白名单 + SqlGuard + SparqlGuard |
| ChatFlow 存量图 | 阶段 2 前导出备份；不自动迁移到 AgentScope |
| 与 Tinyflow 摇摆 | **本文冻结：不用 Tinyflow**；要画布另开 RFC |
| 通义配额 / 专有云 | `baseUrl` + 配置面预留 |

原则：

1. **一个编排器**：AgentScope；本体查询能力继续用 SPARQL API。  
2. **先旁路再删**：阶段 1 可回退旧 Ask。  
3. **有映射才 SQL**。  
4. **向量索引默认必存**不变。  

---

## 10. 与上一版规划的差异

| 项 | v1 | v2（本稿） |
| --- | --- | --- |
| 编排 | 自研 AskRuntime 步骤；ChatFlow 二期重建 | **AgentScope 做编排与工具循环** |
| 模型 | 保留 LangChain4j openai/anthropic | **DashScope 主路径** |
| Tinyflow | 未写死 | **明确不做** |
| ChatFlow | 二期用 Runtime 步骤重建 DAG | **删除；不为 DAG 重建** |
| 应用 | 绑定 Flow Version | 二期可选「Agent 配置发布」 |

---

## 11. 请确认后开工

默认执行顺序：**阶段 0 → 1 → 2**（稳健）。  

回复确认即可开工；若要改默认模型名、是否保留 OpenAI 逃生舱、知识库是否进阶段 1，一并说明。
