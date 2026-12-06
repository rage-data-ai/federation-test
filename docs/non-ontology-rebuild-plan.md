# 本体以外：AgentScope 问数重构 — 完整规划（v3）

状态：**阶段 0–2 已合入 `main`（#71 / #72，2026-12-06 Asia/Shanghai）**；本文规定**剩余全部工作**直至产品闭环，无「二期再说」开口。  
前提：

- 本体核：`docs/stardog-aligned-feature-list.md`（类/属性/关系/公理、P1/P2/P3、术语向量默认必存）
- 编排：**AgentScope Java 2.x + DashScope**；**不上 Tinyflow**；ChatFlow / LangChain4j `AiServices` 问数主路径**已删**

执行依据：按本文 §5 → §6 → §7 顺序开 PR，直至 §8「整项完成定义」全部勾选。**本文闭合范围外的需求另开 RFC，不塞进本轨。**

---

## 1. 一句话结论

**本体是产品核；问数只经 `AskRuntime` + AgentScope；平台薄层保留并工具化；知识 / 提示词 / 反馈挂回工具与运营闭环；栈与仓库瘦到可维护。**

| 层级 | 范围 | 本轨终态 |
| --- | --- | --- |
| L0 本体核 | `ontology/**`、P1/P2/P3、术语向量 | 保留（已落地） |
| L1 平台 | 鉴权、数据源、元数据、Query/Trino、federal | 保留；元数据与 SQL 经白名单 Tool |
| L2 问数编排 | `ask/runtime/**` | 唯一编排面；含落库、完整 SqlGuard、SSE 契约 |
| L2b 附属 | knowledge / prompt / feedback | API + AgentScope Tool + 问数页内入口；**无独立侧栏巨石、无 DAG 应用** |
| L3 | 起草、Spark、ChatFlow、死 UI | **已删或本轨清零** |

冻结：不上 Tinyflow；不重建 ChatFlow DAG；不把「应用广场」做成流程图。

---

## 2. 已完成（勿重复做）

| 项 | 证据 |
| --- | --- |
| 本体 Stardog 对齐菜单 / P1–P3 / 向量必存 | #71 → `main` |
| AgentScope 依赖、`AskRuntime`、`AskAgentTools` | #72 |
| `/ask` 仅 AskRuntime；去掉 legacy orchestrator | #72 |
| 删除 `chatflow/**`、Apps/Plaza、`AskService`、InsightSession、起草实现、Spark 桩、vue-flow | #72 |
| 侧栏：数据源 · 本体 · 问数 · 用户 | #72 |

当前缺口（本轨必须关掉）：

1. 新问数**不落** `AskRunRecorder` → 历史/评价空转  
2. SQL 仅 `assertReadOnly` → 无表白名单 / 大表时间列  
3. knowledge / prompt **未**进 Toolkit；反馈闭环断  
4. 前端仍偏旧 stage 事件；死文件（如 `KnowledgeView.vue`）残留  
5. LangChain4j 仍在 `LlmClient` / 依赖树；Milvus 全家桶默认偏重  
6. 规划/README 仍夹带 ChatFlow 叙事  

---

## 3. 目标架构（终态）

```
控制台：登录/Setup · 数据源 · 本体 · 智能问数（含历史/建议/知识与提示词管理入口）
                │
         POST /api/v1/ask  SSE
                ▼
         AskRuntime（门面）
           · AskRunRecorder 包一层 listener（必落库）
           · align → tbox → ReActAgent(+Toolkit) → answer | clarify
                │
         Toolkit 白名单
           · align_question / class_neighborhood / sparql_select
           · verify_metadata（从 MetadataService 重建薄工具，非旧 MetadataVerifier 类名亦可）
           · run_readonly_sql（SqlGuard.inspect + QueryService）
           · search_knowledge（AskKnowledgeService，只读）
           · list_prompts（AskPromptService，只读；系统提示另注入）
                │
         L1：Auth · Catalog · Metadata · QueryService · Federal · （可选）Milvus
```

**固定流水线（代码配置，非拖拽）：**

1. align — 字面 + 必存术语向量  
2. tbox — `OntologySparqlTemplates` 邻域  
3. Agent 工具循环 — 生成/修订只读 SQL；可检索知识  
4. sql — `SqlGuard.inspect(Scope)` + 执行  
5. answer / clarify — 禁止无工具编造数字  

P1/P2 SPARQL 仍可走控制台直查；P3 NL 在本轨改为 AgentScope 生成受限 SPARQL（见 §7.3），模板仅作降级。

---

## 4. SSE 契约（冻结，对外稳定）

```
POST /api/v1/ask   SSE
  run      { runId, conversationId?, orchestrator: "agentscope" }
  align    { status, confidence, hits[] }
  tbox     { concepts[], relations[], attributes[], sparql?, rowCount? }
  agent    { thought? } | { tool, args?, resultSummary }
  knowledge { hits[] }          # 有命中时
  sql      { sql, engine, rowCount?, error? }
  answer   { text, columns?, rows?, partial? }
  clarify  { message, candidates[], gaps? }
  error    { message }
  done     {}                   # 控制器收尾
```

废弃：`stage` / `ontology` / `metadata` / `insight` / `vars` / `node_start` / `node_finish` 作为稳定契约。  
`useAskStream` **必须**按上表渲染；兼容旧事件仅允许临时分支并在本轨删掉。

`POST /api/v1/ask/answerable`：继续走 `AskRuntime.answerability`（含 uncovered 短语）。

---

## 5. 阶段 A — 问数可运营（必须先做完）

目标：有映射的种子问题全链路可演示，且**可审计、可评价**。

### 5.1 落库

| 任务 | 做法 |
| --- | --- |
| 接入 Recorder | `AskRuntime.ask` 用 `AskRunRecorder` 包装 listener；成功 `finish`、异常 `failed`、写入 `AskFeedbackStore` |
| 证据字段 | recorder 已认 `align`/`tbox`/`sql`/`answer.text`；补 `conversationId` 回写 SSE `run` |
| 历史 API | 现有 `/ask/conversations`、`/ask/runs`、评价/建议 **无需新表**；验收时必有新 run |

### 5.2 SqlGuard 完整路径

| 任务 | 做法 |
| --- | --- |
| Scope | 从当前 `BusinessContext` 映射表集合 + 大表时间列构造 `SqlGuard.Scope` |
| 工具 | `run_readonly_sql`：先 `inspect(sql, scope)`，再 `QueryService`；失败 SSE `sql.error` |
| 无映射 | 不允许执行 SQL；发 `clarify` |

### 5.3 元数据工具

| 任务 | 做法 |
| --- | --- |
| `verify_metadata` | 基于现 `MetadataStore`/`MetadataService` 新建只读工具（旧 `MetadataVerifier` 已删，按能力重建，勿复活 ChatFlow） |
| Agent 提示 | 写 SQL 前须核实表列存在 |

### 5.4 前端问数页

| 任务 | 做法 |
| --- | --- |
| `useAskStream` | 主路径只处理 §4 事件；展示 align / tbox / sql / answer |
| 过程面板 | 去掉对 nodeRuns / 旧 stage 的依赖 |
| e2e | 冒烟：发问 → 见 answer 或 clarify；有 run 则历史可点开 |

### 5.5 阶段 A 完成定义

- [ ] 配置 DashScope 后，种子问题能 align→tbox→sql→answer（或合理 clarify）  
- [ ] 每次正式 `/ask` 在 `fed_ask_run` 有记录；评价 up/down 可用  
- [ ] 无概念映射时不跑 SQL  
- [ ] `mvn test` 与问数相关 e2e 绿  

交付：一个 PR（建议标题含「AskRuntime 落库与 SqlGuard」）。

---

## 6. 阶段 B — 附属能力挂回（必须做完，无「可选挂回」）

目标：知识 / 提示词 / 反馈再次进入产品闭环，且**只挂在 AgentScope + 问数页**。

### 6.1 AgentScope Tools

| Tool | 实现 | 约束 |
| --- | --- | --- |
| `search_knowledge` | `AskKnowledgeService` 召回 | 只读；命中经 SSE `knowledge`；由 Agent 决定是否短路作答 |
| `list_prompts` | `AskPromptService` 列表 | 只读；**正式注入**走 Runtime 拼系统提示（全局 + 当前用户），不靠模型「记得去调」 |

删除或永不恢复：旧 `KnowledgeTools` / `PreferenceTools` 的 LangChain4j `@Tool` 形态。

### 6.2 Runtime 行为

| 任务 | 做法 |
| --- | --- |
| 系统提示 | 拼接全局/个人 `AskPrompt`（已发布）+ 固定问数规则 |
| 知识短路 | 高分命中时允许直接 `answer`（规则阈值可配置，默认保守） |
| 好评入库 | 保持 `AskFeedbackService`：up → 待审知识；建议采纳 → 知识/提示词 |

### 6.3 UI

| 任务 | 做法 |
| --- | --- |
| 问数页 | 「对话 / 建议」保留；「提示词」「知识」作为问数页内 Tab 或抽屉（**不**恢复侧栏「知识库」「应用广场」） |
| 删除死文件 | `KnowledgeView.vue` 及无引用组件；`AskPrompts`/`AskKnowledge` 挂到问数页 |
| API | 保留现有 knowledge/prompt/feedback REST；不新建第二套 |

### 6.4 「应用」终态（本轨一次性定死）

**不做**流程图应用。若需要「可发布问数配置」，仅允许：

- 名称 + 说明 + 系统提示覆盖 + 工具白名单子集（align/tbox/sql/knowledge）  
- 存储：一张简单配置表或复用 prompt 作用域；**禁止** nodes/edges  

本轨默认：**先不做独立「应用」实体**；问数页 Tab 足够。若产品强要配置发布，在阶段 B 同一 PR 集用上表最小模型，仍禁止 DAG。

### 6.5 阶段 B 完成定义

- [ ] Toolkit 含 knowledge / prompts 注入；单测覆盖工具注册与只读  
- [ ] 问数页可管理提示词与知识（管理员），建议流可用  
- [ ] 侧栏仍无广场/编排/独立知识巨石  
- [ ] 无 LangChain4j `@Tool` 问数残留  

交付：一个或两个 PR（工具+Runtime / UI）。

---

## 7. 阶段 C — 仓库与平台瘦身（必须做完）

### 7.1 文档与叙事

| 任务 | 做法 |
| --- | --- |
| README / CONTRIBUTING / GLOSSARY | 只描述 AgentScope 问数；删除 ChatFlow/Apps 表述 |
| 本文件 | 阶段勾选更新为「已完成」；保留作史实 |
| `docs/chatflow*` | 已删则勿恢复 |

### 7.2 依赖与模型栈

| 任务 | 做法 |
| --- | --- |
| LangChain4j | 问数路径零引用后：若 `LlmClient` 仍用其 OpenAI/Anthropic 客户端，**保留最小依赖作逃生舱**；否则从 pom 移除 AiServices 相关 |
| 配置默认 | `protocol=dashscope`、`model=qwen-plus`（已基本如此）；文档写明逃生舱用法 |
| 健康检查 | `/llm/test` 对 DashScope 可用；AgentScope ping 与控制台「模型」一致 |

### 7.3 本体 P3

| 任务 | 做法 |
| --- | --- |
| `/ontology/nl-query` | 改为 AgentScope（或同一 DashScope 模型）生成**经 Guard 的** SPARQL；失败回落模板/澄清 |
| 验收 | 与 P1/P2 并存；问数主路径仍走 SQL 联邦，不混用 |

### 7.4 Compose / Milvus

| 任务 | 做法 |
| --- | --- |
| Profile | `docker-compose`：Milvus（及仅为其存在的服务）放入 `profile: milvus`；默认 `up` 只需 MySQL+Trino+网关 |
| 配置 | `MILVUS_URI` 空则知识向量降级策略写清（单测内存 / 显式关闭）；禁止静默假命中 |
| 文档 | README 表格更新启动命令 |

### 7.5 残渣清扫清单（本轨必须清空）

- [ ] `web/src/KnowledgeView.vue`（若仍游离）  
- [ ] 任何 `chatflow` / `FlowGraph` / `appId` 发布逻辑残留引用  
- [ ] `FederalDataSource` 不再 `ensureChatflowSchema`（已停则确认无死代码注释误导）  
- [ ] 测试与 e2e 不再断言「知识库」侧栏、「提示词」旧独立模块路径（以问数页为准）  
- [ ] Spotless / CI 全绿  

### 7.6 阶段 C 完成定义

- [ ] 默认 compose 无强依赖 Milvus  
- [ ] 文档与代码叙事一致  
- [ ] P3 NL 经 AgentScope 或明确降级路径  
- [ ] pom 无 AiServices；逃生舱策略写进 README  

交付：一个 PR（瘦身）+ 必要时 P3 独立小 PR。

---

## 8. 整项完成定义（本规划关闭条件）

同时满足即可宣布「本体以外 AgentScope 重构」关闭，**不再留下一阶段开口**：

1. **编排唯一**：生产默认仅 `AskRuntime`；仓库无 ChatFlow/AskService/AiServices 问数主路径。  
2. **可运营**：问数落库、历史、评价、建议闭环可用。  
3. **安全 SQL**：生产路径 `SqlGuard.inspect` + 无映射不执行。  
4. **附属挂回**：知识检索 Tool + 提示词注入 + 问数页管理入口齐备。  
5. **平台瘦**：默认依赖轻；文档干净；P3 有明确 AgentScope/降级行为。  
6. **质量**：`mvn test`、前端 build、相关 e2e 绿；本文件 §5–§7 勾选全部完成。  

关闭后若要「拖拽画布 / Tinyflow / 多 Agent 协作」，**新开 RFC**，不回写本文开口。

---

## 9. PR 切片与顺序（强制）

| 顺序 | 内容 | 基线 |
| --- | --- | --- |
| PR-A | §5 落库 + SqlGuard + 元数据工具 + 前端 SSE | `main` |
| PR-B | §6 Tools + 提示词注入 + 问数页 UI + 删死文件 | PR-A 合入后 |
| PR-C | §7 文档/依赖/compose/P3 | PR-B 合入后 |

禁止：在 PR-A 未合前做大规模 UI「应用」；禁止并行恢复 ChatFlow。

---

## 10. 风险与原则

| 风险 | 对策 |
| --- | --- |
| Agent 幻觉写 SQL | Scope 白名单 + Guard + 无映射澄清 |
| 落库失败 | 记录 warn，不阻断 SSE answer；单测覆盖 store |
| Milvus 缺省 | profile + 显式降级；禁止假阳性召回 |
| 逃生舱与 DashScope 双栈 | README 写主路径；CI 不依赖真实 Key（无 Key → partial/clarify 已有） |

原则：

1. 一个编排器：AgentScope。  
2. 有映射才 SQL。  
3. 术语向量默认必存不变。  
4. 本文件范围闭合；做完即停。  

---

## 11. 与 v2 的差异

| 项 | v2 | v3（本稿） |
| --- | --- | --- |
| 阶段 0–2 | 待执行 | **已合 main** |
| 阶段 3/4 | 「可选」「二期」 | **全部必做**，写入完成定义 |
| 应用 | 可选 Agent 配置 | 默认不做实体；若做则禁止 DAG |
| 文末 | 「请确认后开工」 | **直接按 §9 开 PR 直至 §8** |
| MetadataVerifier | 清单曾列删 | 能力以新 Tool 重建 |
| P3 | 含糊 | 纳入阶段 C 必做 |

---

## 12. 史实索引

- #71 本体对齐 → `main`  
- #72 AgentScope + 拆 ChatFlow → `main`（`0a8f5c3`）  
- 本文替代 v2 作为**剩余工作唯一执行清单**
