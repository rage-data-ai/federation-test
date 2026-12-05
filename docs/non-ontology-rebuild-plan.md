# 本体以外：删除 / 重构规划

状态：规划稿（2026-12-05 Asia/Shanghai）  
前提：`docs/stardog-aligned-feature-list.md` 已定本体构造→三条 SPARQL 路径→问数扩邻域。  
本规划只谈**本体包以外**怎么拆、删、重建；**不在本轮执行删除**，确认后按阶段开 PR。

---

## 1. 一句话结论

**本体留下当产品核；其余不要「原地打补丁」，按「平台薄层 + 问数新编排」重做。**  
不能把数据源 / SQL 执行 / 鉴权也整库删掉——没有它们，本体对齐后的联邦 SQL 问数无法落地。

| 层级 | 范围 | 策略 |
| --- | --- | --- |
| L0 本体核 | `ontology/**`、本体控制台、P1/P2/P3 SPARQL | **保留**（已在重建） |
| L1 平台薄层 | 鉴权、数据源、元数据、Query 执行、LLM、联邦配置库 | **瘦身保留骨架，接口重划** |
| L2 旧产品面 | 旧 AskService 巨石、ChatFlow/Apps、知识库/反馈/提示词拼盘、表起草入口 | **删除后按新契约重建** |
| L3 可选/死码 | Spark 501、Demo 弱令牌、旧五段本体树文案、Deprecated Draft 主入口 | **直接删** |

---

## 2. 现状盘点（本体以外）

| 模块 | 体量（约） | 作用 | 与本体耦合 | 规划标签 |
| --- | --- | --- | --- | --- |
| `security` + `account` | ~29 Java | 登录/角色/ACL/配额 | 无 | L1 瘦身保留 |
| `catalog` + Datasource UI | ~10 Java + 大 UI | 数据源注册、Trino catalog | 无（起草消费它） | L1 保留 |
| `metadata` | ~7 Java | 表列快照 | 问数校验消费 | L1 保留 |
| `engine` / `router` / `sql` / `QueryService` | ~15 Java | 分析→路由→JDBC/Trino | 无 | L1 保留 |
| `llm` | ~5 Java | 大模型客户端 | P3/问数调用 | L1 保留 |
| `store` / `cache` / `vector` | ~13 Java | federal DDL、缓存、Milvus | 松（含 embedding 表） | L1 保留；Milvus 可后置 |
| `ask/*`（含 knowledge/feedback/prompt/embed） | ~49 Java | 问数编排巨石 | **紧**（OntologyTools） | **L2 删除重建** |
| `chatflow` + Apps UI | ~18 Java + Flow 编辑器 | DAG / 应用发布 | 松（调 Ask 节点） | **L2 删除重建**（二期） |
| 控制台 Ask/Knowledge/Apps/Plaza | 多 Vue | 旧产品壳 | 松 | **L2 随后端重建** |
| `ontology/draft` Deprecated | 已标废 | 按表起草 | 紧 | **L3 删入口与主路径** |

控制台模块现状：`AskView` / `DatasourceView` / `KnowledgeView` / `AppsView` / `PublishedAppsView` / `UsersView` / `SetupView` / `LoginView` / 本体壳。  
规划后 MVP 壳：**登录/Setup + 数据源 + 本体 + 新问数**；Apps/ChatFlow/Knowledge 广场二期再回。

---

## 3. 目标架构（重建后）

```
                    ┌──────────── 控制台 ────────────┐
                    │ 本体（已有） │ 新问数 │ 数据源 │
                    └──────┬───────┴────┬────┴───┬───┘
                           │            │        │
         P1/P2/P3 SPARQL ──┘            │        │
                                        ▼        ▼
              ┌────────────── 新 Ask Runtime（薄） ──────────────┐
              │ 1 概念对齐（向量必存 + 字面）                      │
              │ 2 SPARQL 扩 TBox 邻域                             │
              │ 3 映射 → BusinessContext                          │
              │ 4 联邦 SQL（QueryService）                        │
              │ 5 （可选）知识短路 / LLM 摘要                     │
              └──────────────────────────────────────────────────┘
                                        │
         L1：Auth · Catalog · Metadata · LLM · Trino/JDBC · federal DB
```

与旧 Ask 的差别：

- **不再**以「知识库 → 本体工具 Agent → 元数据 → Insight」硬编码巨石为主叙事。  
- **以本体 SPARQL 邻域为骨架**，SQL 只消费有映射的元素。  
- ChatFlow 若回归：只编排「新 Ask Runtime」节点，不复刻旧 BuiltinAsk 四段耦合。

---

## 4. 删除清单（L2 / L3）

确认执行时按包删除或整目录退役（测试与 e2e 同步删）：

### 4.1 立刻可删（L3）

- 控制台「按表起草」主入口与相关 SSE 文案（`OntologyDraftService` 已 `@Deprecated`，删入口后可移出主包或进 `legacy/` 再清）  
- Spark 未实现 501 路径（若无调用方）  
- Demo / 不安全默认令牌（若仍存在于配置示例且非文档需要）  
- 旧本体五段树（概念/码值/派生）前端残留文案与路由  

### 4.2 第一期删除并重建（L2-Ask）

| 删 | 重建为 |
| --- | --- |
| `AskService` 巨石编排 | `AskRuntime`：对齐 → SPARQL 邻域 → Context → SQL → 摘要 |
| 旧 SSE stage 语义与前端强绑定 | 精简事件：`run` / `align` / `sparql` / `sql` / `answer` / `clarify` |
| 散落 `InsightSession` 工具 Agent 主路径 | 工具 Agent **降级为可选澄清**，非主路径 |
| Ask 前端 `AskView` 阶段 UI | 新问数页：对齐结果 + SPARQL 解释 + SQL + 答案 |

**暂缓删、可挂起**：`ask/knowledge`、`ask/feedback`、`ask/prompt`——第一期可 **API 只读冻结或整模块移出路由**，避免一边删一边修评价链路；二期按新 Runtime 再接。

### 4.3 第二期删除并重建（L2-ChatFlow）

| 删 | 重建为 |
| --- | --- |
| `chatflow/*` 旧 BuiltinAsk 图与 migrator | 新 Flow：节点类型对齐 AskRuntime 步骤 |
| Apps / Plaza / 重 Flow 编辑器 | 先 **API-only 发布** 或极简线性流程；编辑器后补 |

### 4.4 明确不删（L1）

- `security` / `account` / Login / Setup / Users（Users 可二期简化）  
- `catalog` + Datasource  
- `metadata`  
- `QueryService` + engine/router/sql  
- `llm`  
- `store.FederalDataSource`（含 `fed_ontology_embedding`）  
- Docker：MySQL + Trino（Milvus 可标 optional）

---

## 5. 分阶段实施

### 阶段 0 — 冻结与契约（0.5～1 PR）

- 写清新 Ask API 契约（本文件 §6）  
- 功能开关或分支：`legacy-ask` vs `ask-v2`（默认新）  
- CI 保住本体 + L1 测试  

### 阶段 1 — 抽 AskRuntime，旧 Ask 旁路

- 新建 `ask/runtime/*`，复用现有 `BusinessContextBuilder`、SPARQL 模板、`QueryService`  
- `POST /api/v1/ask` 切到 Runtime；旧 `AskService` 标 Deprecated  
- 新问数页最小 UI  
- **验收**：同一本体种子问题上，能出 SPARQL 邻域证据 + 可执行 SQL（有映射时）  

### 阶段 2 — 删除旧 Ask 巨石与无用前端

- 删 `AskService` 主路径、旧 stage 组件、无引用测试  
- knowledge/feedback/prompt：**移出默认菜单**或只读  
- e2e 改为新问数路径  

### 阶段 3 — ChatFlow / Apps 清场重建

- 删旧 chatflow 运行时与 Apps UI  
- 用 AskRuntime 步骤做默认线性「应用」  
- 需要 DAG 再开编辑器  

### 阶段 4 — L1 瘦身

- ACL/配额/审计按生产需要裁剪配置面  
- Milvus：无知识短路则 compose 标 profile  
- `App.vue` 导航只留：本体 / 问数 / 数据源 / 设置  

---

## 6. 新 Ask API 契约（草案）

```
POST /api/v1/ask          SSE
  events:
    run        { id }
    align      { status, confidence, hits[] }      # 概念对齐
    tbox       { sparql?, concepts[], relations[], attributes[] }
    sql        { sql, engine }                     # 可选多轮
    answer     { text, rows? }
    clarify    { message, candidates[] }
    error      { message }

GET  /api/v1/ask/runs/{id}   保留精简字段（问题、对齐、SPARQL、SQL、答案）
```

废弃对外承诺：旧 stage 名（`knowledge`/`ontology`/`metadata`/`insight` 硬序列）不再作为协议稳定面。

---

## 7. 风险与原则

| 风险 | 对策 |
| --- | --- |
| 误删 L1 导致无法联邦 SQL | 删除 PR 禁止动 `engine/catalog/security` 除非独立瘦身 PR |
| 评价/知识历史数据 | 表保留；应用层先只读，二期再接 Runtime |
| ChatFlow 用户资产 | 阶段 3 前导出/公告；迁移脚本只迁「能映射到 Runtime 步骤」的图 |
| 范围膨胀 | 每阶段一 PR；不与本体 F4 用例生成绑同一 PR |

原则：

1. **本体契约稳定**：P1/P2/P3、向量必存、SPARQL 扩邻域不回退。  
2. **先旁路再建、再删**：禁止「先删光再想 API」。  
3. **有映射才 SQL**：无 `fed:mapped*` 的元素不得进查询。  

---

## 8. 建议你拍板的选项

| 选项 | 含义 | 建议 |
| --- | --- | --- |
| **A 激进** | 阶段 1–2 连续做完；ChatFlow/知识库整模块先消失 | 适合内测、可接受功能回退 |
| **B 稳健（推荐）** | 阶段 1 旁路上线 → 阶段 2 删旧 Ask → 阶段 3 再动 ChatFlow | 风险可控 |
| **C 只拆 Ask** | ChatFlow/Apps 原样挂旧 Ask 适配器 | 最快见问数新链路，债务留下 |

默认按 **B** 执行；你回复 A/B/C（或改优先级）后，从**阶段 0 契约 + 阶段 1 AskRuntime 旁路**开工。

---

## 9. 本规划不包含

- 重写 Jena / 换 Stardog 商业引擎  
- 本体菜单再改信息架构  
- 生产发版与数据迁移演练细节（阶段 3 单开）  
