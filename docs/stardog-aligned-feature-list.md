# Stardog 对齐：本体构造 → 查询功能清单

状态：功能清单（2026-12-05 Asia/Shanghai）  
依据：Stardog Designer / Explorer / Voicebox 官方文档；本仓库将**废弃**旧「表起草 → Snapshot 五种实体 → indexOf 词表」主路径，按本清单重做。  
存储仍用进程内 Jena TDB2（OWL/RDFS），产品形态对齐 Stardog，不引入 Stardog 商业服务依赖。

---

## 1. Stardog 怎么做（调研摘要）

### 1.1 Designer（构造）

| 能力 | 做法 |
| --- | --- |
| 模型元素 | **Class**、**Attribute**（`owl:DatatypeProperty`）、**Relationship**（`owl:ObjectProperty`） |
| 视图 | 默认 **Graph** 画布；**List** 视图分 Tabs：Classes / Relationships / Attributes |
| 编辑 | 工具栏新建；右侧 detail drawer；类上挂父子、关系、属性；关系可拖拽改端点 |
| 规则 | Toolbar **Rules**：If…Then… 推理规则（本清单映射为「公理」子菜单的一部分） |
| 映射 | 独立 Mapping 视图：资源 → 类（主键）→ 属性/关系列映射 |
| AI | Voicebox for Designer：用例描述 + 问题 + 数据源 → 建议类/关系/属性与映射 |
| 标签 | `rdfs:label` / `rdfs:comment`；属性挂接优先 `schema:domainIncludes`/`rangeIncludes` |

### 1.2 Explorer（浏览/查询 UI）

| 能力 | 做法 |
| --- | --- |
| 文本搜 | 主要扫 label/comment/skos prefLabel·definition |
| Query Builder | 按类选可用关系与属性，可视化拼路径 |
| 模型可视化 | 无搜索条件时可 Visualize 整个 model |

### 1.3 Voicebox（问数）

| 步骤 | 做法 |
| --- | --- |
| 1 | LLM 从问题抽出语义概念 |
| 2 | **嵌入向量**对齐到 ontology 元素（label/comment）+ few-shot |
| 3 | 命中概念进 prompt → 生成结构化查询（Stardog 为 SPARQL；本产品落地为 **SQL 联邦**，见 §4） |
| 4 | 执行 → LLM 摘要；找不到则明确拒答 |

**与 Stardog 配置差异（本仓库产品约定）：**  
Stardog 用 `voicebox.enabled` / `search.semantic.enabled` 控制是否建语义索引。  
**本项目默认必存**：类/属性/关系等的 label、comment、alias 在本体变更时写入术语向量库（`embed-store=both`：联邦库 JDBC + 落盘），**不设语义索引开关**。可选 `pgvector-url` 只是 ANN 加速，未配置不影响必存路径。

---

## 2. 控制台信息架构（按你的菜单要求）

侧栏 **本体** 为一级模块，下挂子菜单：

| 子菜单 key | 标签 | 展示内容 |
| --- | --- | --- |
| `ontology-overview` | 全貌 | Graph 视图：类节点 + 关系边；图例；搜索高亮；点选打开详情 |
| `ontology-classes` | 类 | List：全部 Class（label、父类、映射表、审定）；新建/编辑 drawer |
| `ontology-attributes` | 属性 | List：全部 DatatypeProperty（domain、数据类型、映射列、标识、枚举） |
| `ontology-relationships` | 关系 | List：全部 ObjectProperty（domain/range、join、逆、传递、函数） |
| `ontology-axioms` | 公理 | List：子类、等价类/限制、不相交、属性特性、（预留）If-Then 规则 |

不再使用旧树：「概念 / 属性 / 关系 / 码值 / 派生概念」五段混排。  
码值并入**属性**的枚举值编辑，不占顶级子菜单。

---

## 3. 功能清单（构造）

### F1 模型 CRUD

- [ ] F1.1 类：name、labelZh/En、aliases、comment、parent、color（可选）、subject、certified、映射表/时间列/大表标记  
- [ ] F1.2 属性：domain、datatype（xsd）、column、unit、identifier、枚举值列表  
- [ ] F1.3 关系：domain、range、joinFrom/To、inverse、transitive、functional  
- [ ] F1.4 公理：类型 ∈ {`subClassOf`,`equivalentClass`,`disjointWith`,`propertyCharacteristic`,`rule`}；载荷按类型（父类、条件集、对立类、特性名、If-Then 文本）  
- [ ] F1.5 删除级联策略：删类时提示挂载属性/关系/公理  

### F2 视图

- [ ] F2.1 全貌 Graph（力导向/层级）  
- [ ] F2.2 各类 List + 关键字过滤  
- [ ] F2.3 详情 drawer（双击/编辑）  
- [ ] F2.4 Turtle 导出；版本快照/恢复；健康检查  

### F3 映射（对齐 Designer Mapping）

- [ ] F3.1 类 ↔ 表主键映射  
- [ ] F3.2 属性 ↔ 列；关系 ↔ 两端关联列  
- [ ] F3.3 映射完整度进入健康分  

### F4 从用例生成（对齐 Voicebox for Designer，替代旧「勾表起草」）

- [ ] F4.1 输入：项目描述、示例问题、可选数据源/表  
- [ ] F4.2 输出：建议类/属性/关系/公理，人审后写入  
- [ ] F4.3 **移除**旧 SSE「按表多阶段起草」为主入口  

### F5 OWL 落地

- [ ] F5.1 Class / DatatypeProperty / ObjectProperty + label/comment  
- [ ] F5.2 domainIncludes/rangeIncludes（写入时同步 rdfs domain/range 兼容）  
- [ ] F5.3 公理 → `subClassOf` / `equivalentClass`+Restriction / `disjointWith` / 属性类型  
- [ ] F5.4 TDB2 断言图 + 推理图；`POST /reason`  

---

## 4. 功能清单（查询 / 问数）

**主路径（对齐 Stardog Voicebox + OWL 仓库）：**

```
问题
 → 概念对齐（嵌入 + label/alias）
 → SPARQL 查 TDB2 OWL（类邻域 / 属性 / 关系 / 公理）
 → 带映射的元素编译为 BusinessContext
 → 联邦 SQL 查业务数据（ABox 不在 OWL 里）
```

### F6 概念对齐（进 SPARQL 之前）

- [x] F6.1 元素索引：label+comment+aliases+kind（Snapshot 词表 → 向量文档）  
- [x] F6.1b **默认必存**：本体 mutate 后 `OntologyEmbeddingIndexer` 重建并写入 JDBC/落盘；无 `search.semantic.enabled` 类开关  
- [ ] F6.2 问题 → LLM 抽概念短语（可选增强，不影响向量落库）  
- [x] F6.3 嵌入检索 + 字面优先合并（`BusinessContextBuilder`）  
- [ ] F6.4 覆盖率：短语距离阈值 / 样例值（check_answerable 强化）  

### F7 用 SPARQL 查本体仓库（TBox）

- [x] F7.1 `OntologyQueryService` SELECT-only 执行器（已有）  
- [x] F7.2 模板：`OntologySparqlTemplates`（类层级 / 类属性 / 类关系）  
- [x] F7.3 `POST /api/v1/ontology/sparql` 调试与 Agent 调用（P1）  
- [x] F7.3b `POST /api/v1/ontology/query-builder`（P2）  
- [x] F7.3c `POST /api/v1/ontology/nl-query`（P3；LLM 或模板）  
- [x] F7.4 问数主路径：命中种子后用 SPARQL 扩邻域（`BusinessContextBuilder`）  
- [x] F7.5 邻域模板：`classHierarchy` / `classRelationships` / `classAttributes` / `classNeighborhood`  
- [x] F7.6 受限 SPARQL 校验：`OntologySparqlGuard`  

### F8 上下文 → 联邦 SQL（数据面）

- [ ] F8.1 SPARQL 邻域结果 + `fed:mappedTable/Column` → `BusinessContext`  
- [ ] F8.2 无映射元素不得进 SQL  
- [ ] F8.3 拒答：覆盖不足则澄清  

### F9 废弃

- [x] F9.1 废弃「先全表 indexOf、没有才嵌入」  
- [x] F9.2 废弃表起草控制台入口；DraftService `@Deprecated`  
- [ ] F9.3 Snapshot 字段更名；码值并入属性枚举 UI  

---

## 5. API 形态（目标）

```
GET  /api/v1/ontology                 → 全貌 Snapshot
POST /api/v1/ontology/sparql          → { query, withInference? } → SPARQL SELECT 结果（查 OWL）
POST /api/v1/ontology/retrieve        → 概念对齐试跑（调试）
POST /api/v1/ontology/generate        → 用例生成（SSE）
GET  /api/v1/ontology/health
GET  /api/v1/ontology/versions …
… classes / attributes / relationships / axioms CRUD …
```

---

## 6. 最终实施规划（本轮）

对齐 Stardog 的三条查法 + 本仓库「向量默认必存」约定。本轮只做可验收骨架，不铺开 F4 用例生成 UI。

### 目标架构

```
构造面：类/属性/关系/公理 CRUD → Jena TDB2 OWL
         └─ mutate → OntologyEmbeddingIndexer 必写向量（label/comment/alias）

查询面（三条路径，均默认 withInference）：
  P1 手写 SPARQL     POST /api/v1/ontology/sparql
  P2 Query Builder   POST /api/v1/ontology/query-builder  → 系统拼 SPARQL → 执行
  P3 NL → SPARQL     POST /api/v1/ontology/nl-query
                     → 嵌入对齐概念 →（LLM 或模板）生成受限 SPARQL → 白名单校验 → 执行

问数主路径：
  问题 → 概念对齐（字面+向量）→ SPARQL 扩 TBox 邻域 → BusinessContext → 联邦 SQL
```

### 本轮步骤

| 步 | 内容 | 完成标准 |
| --- | --- | --- |
| A | 语义向量默认必存 | mutate 后 JDBC/落盘必有索引；无 enable 开关；单测绿 |
| B | P1 手写 SPARQL | `/sparql` + `withInference`；公理推理可查出等价/逆属性类查询 |
| C | P2 Query Builder | 入参 seedClass + relations/attributes → 生成 SELECT 并执行 |
| D | P3 NL 查询 | 概念对齐 + 受限 SPARQL 生成（有 LLM 用 LLM，否则模板降级）+ 校验执行 |
| E | 问数扩邻域 | 命中种子后用 SPARQL 模板取层级/关系/属性，编入 BusinessContext |
| F | 提交 PR | 测试日志 + handoff；功能清单勾选本轮项 |

### 明确不做（后续迭代）

- F4 用例生成替换起草主入口  
- Snapshot JSON 字段大规模更名  
- 完整 Designer 画布重写  
- 外挂商业 Stardog  

---

## 7. 实施顺序与进度

1. [x] 本清单 + 侧栏子菜单壳  
2. [ ] Snapshot 更名 classes/relationships/axioms（后续）  
3. [x] 概念对齐：嵌入 + 字面优先；向量默认必存  
4. [x] SPARQL 查本体：模板 + `/sparql` API（P1）  
5. [x] P2 Query Builder API（`POST /query-builder`）  
6. [x] P3 NL → SPARQL API（`POST /nl-query`）  
7. [x] 问数主路径命中种子后 SPARQL 扩邻域  
8. [ ] F4 用例生成（后续）  

验收目标：三条路径都能对 OWL 跑 SELECT（默认可推理）；问业务数据仍用 SQL；向量索引默认必存。

本体以外的问数/编排重建见 **`docs/non-ontology-rebuild-plan.md`（AgentScope 编排版）**：用 AgentScope Java + DashScope 替换 LangChain4j AiServices 与自研 ChatFlow；不上 Tinyflow。
