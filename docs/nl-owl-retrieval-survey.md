# 用自然语言问题检索 OWL 本体仓库：主流实现调研（加深版）

状态：调研笔记加深版（2026-12-05 Asia/Shanghai）  
目标：回答「如何用问题去查 OWL 本体仓库」——机制、索引字段、失败模式与可落地方案。  
范围：真正走 **OWL/RDFS/SHACL + SPARQL 端点** 的产品与论文；**不包括** NVIDIA Auto Ontology（Postgres 语义层 + SQL，不用 OWL）。

---

## 0. 你要查的是哪一层

| 层 | 内容 | 典型问法 | 主流怎么答 |
| --- | --- | --- | --- |
| **TBox** | 类、属性、公理、label | 「有哪些告警类？」「某属性定义域？」 | 向量/全文对齐 IRI，或 DESCRIBE/小 CONSTRUCT |
| **ABox** | 业务实例三元组 | 「本周高风险告警有多少？」 | Text2SPARQL 后在仓库执行 |
| **混合** | 模式 + 数据 | 「告警和工单怎么关联？」 | 先摸 TBox 路径，再写 SPARQL |

产品话术里的「问知识图谱」，通常是：**OWL（或其工程子集）当 schema → 问题翻成 SPARQL → 查 ABox**。  
「问题检索本体仓库」若只指 TBox，则往往是同一流水线的**前半段**（概念链接 / schema 切片），或编辑器 Lucene。

---

## 1. 五条主流流水线（加深）

### 1.1 整份 / 命名图 OWL → Prompt → 一次 SPARQL

```
问题
 + Turtle(schema)     ← CONSTRUCT 命名图 或 本地 .ttl
      ↓ LLM
   SPARQL
      ↓ 端点执行（失败则 error + schema 再修）
   结果行
      ↓ LLM（可选）
   自然语言答案
```

**GraphDB + LangChain `OntotextGraphDBQAChain`**

- Schema 来源：`query_ontology`（推荐命名图 CONSTRUCT）或 `local_file`（Turtle/RDF/XML/…）。  
- 喂给模型的形态：**Turtle + 前缀**（紧凑、易记 IRI）。  
- Prompt 约束：只用 schema 里显式出现的类/属性；禁止编造。  
- 修复环：缺前缀、语法错 → 把 `error_message` + schema + 坏查询再喂模型。  
- 实践建议：schema 要含 **类、属性、domain/domainIncludes、重要 taxonomy 个体**；去掉冗长注释与无关导入。

**GraphDB Talk to Your Graph（TTYG）· SPARQL 方法**

- Agent 必配本体：命名图 IRI，或 CONSTRUCT；可 `Auto-add missing namespaces`。  
- 特殊 hint：`onto:use:schema.org` / `foaf` / `wikidata` 等告诉模型用哪套公共本体。  
- LLM 要求：function calling、多轮、能写 SPARQL、大上下文。  
- 官方建议：SPARQL（封闭/聚合）+ FTS 或相似度（开放文本题）组合；小本地模型写 SPARQL 往往差。

**CONSTRUCT 本体时常见过滤（伙伴实践）**

- 只取 `owl:Class` / `ObjectProperty` / `DatatypeProperty` / `AnnotationProperty`。  
- 用 `onto:explicit` 一类图，**排除推理膨胀**（如 `X subClassOf X`）。  
- 去掉噪声命名空间，避免 prompt 爆 token。

**适用 / 失败**

- 适用：本体能进上下文（大约小到中等；数百类需精剪）。  
- 失败：整库 OWL 塞不下；噪声公理会诱导用错属性；类属性与实例属性同名易混。

---

### 1.2 问题 → 本体元素检索 → 再 Text2SPARQL（大型 OWL 首选）

```
问题
  → LLM 抽语义概念（可选）
  → 向量/标签 对齐到 类·属性 IRI（TBox 检索）
  → 只把命中片段 + few-shot 交给 LLM
  → SPARQL → 执行 → 摘要
```

#### Stardog Voicebox（产品级「概念向量对齐」）

官方步骤：

1. 用户自然语言提问。  
2. LLM 从文本识别关键语义概念。  
3. **嵌入向量库**把概念匹配到底层 ontology/model，并拉用户 few-shot 示例。  
4. 模型概念 + 示例 → LLM 生成 SPARQL。  
5. SPARQL 可经映射联邦成 SQL 查源系统。  
6. 结果用 LLM 摘要；答不出则明确说找不到（降低幻觉）。

**Voicebox 实际读的建模信息（开发者指南）**

| 字段 | 用途 |
| --- | --- |
| `rdfs:label` / `rdfs:comment` | schema 元素的唯一标签/说明通道（schema 侧不受 `label.properties` 影响） |
| `rdfs:subClassOf` | 类层级 |
| `schema:domainIncludes` / `rangeIncludes` | 属性挂接（**优先于** `rdfs:domain`/`range`，避免多定义域推理副作用） |
| 唯一前缀 | 防 IRI 歧义 |

建模纪律：模型要**精简**；避免整包导入巨大上层本体；属性尽量用 IRI 关系而非字面量；示例查询必须是测过的 SELECT、返回 IRI 便于回链。

#### Progressive Ontology Revealing（RelationalAI / 电信企业 OWL）

[arXiv:2410.09244](https://arxiv.org/html/2410.09244)：约 **500 概念 / 1000 关系 / 7000+ OWL 公理**，TB 级 KG。

| 阶段 | 谁做什么 | 输入/输出 |
| --- | --- | --- |
| **Approximation** | LLM：自然语言任务 | 自然语言版「概念/关系名单」↔ 问题 → 相关概念粗选 |
| **Refinement** | 外部 ontology service 切片 + LLM | 切片不够则 LLM 列出 **missing concepts / missing links**；service 用**寻路**补路径，扩大切片；连续两步无变化则放弃 |
| **Translation** | LLM | 在最终切片上产出 SPARQL |

要点：

- **不用向量库**做检索；用 LLM + 形式化切片服务。  
- 强调：整份 OWL 进 prompt **既不可行又有害**（幻觉↑）。  
- 与朴素 RAG 的差别：检索由 LLM「缺什么」驱动，切片是**按需形式化**的公理子图。

#### AllegroGraph NLQ / GraphTalker（SHACL + 向量示例库）

两条相关能力：

1. **NLQ VDB**：存「自然语言问句 ↔ SPARQL」对的向量库；近邻召回相似问法作模板。  
2. **SHACL → Terse CPT Schema**：把 shapes 压成紧凑 JSON（`prefixes` + `classes` 上的属性路径与类型），专为 **省 token** 喂 LLM；比完整 SHACL RDF 文本短得多。  
3. **GraphTalker**：看 SHACL / CPT、读仓库 context 文件（ontology 说明、SPARQL 模式）、迭代生成并执行 SPARQL（Claude 引导）。

启示：工业界常把「可查询结构」从完整 OWL 公理**投影**成 **label 图 / SHACL / CPT**，而不是每次把全部 OWL DL 公理塞给模型。

---

### 1.3 Agent / ReAct：边探索仓库边写 SPARQL

```
Thought → Action(工具) → Observation → …
工具：搜实体/属性、看样例、execute_sparql、stop
```

#### SPINACH（Stanford，开源可复现）

Controller 工具集（源码 prompt）：

| 工具 | 作用 |
| --- | --- |
| `search_wikidata(string)` | 按字符串搜实体或属性 |
| `get_wikidata_entry(QID)` | 取实体出边（链、属性、限定符） |
| `get_property_examples(PID)` | 属性用法样例 |
| `execute_sparql(SPARQL)` | 跑查询，结果截断返回 |
| `stop()` | 以最后一次 SPARQL 为答案 |

策略：先写**极简片段**并执行验证 → 确认结构假设 → **一块一块**加长查询；禁止重复同一 Action；最终投影要实体不只 label；True/False 用 `ASK`。

与「整份 schema 进 prompt」对比：状态是**完整轨迹**，不是子图快照；不假设问题里已链好实体；探索与写 SPARQL 交织。

#### ARUQULA

在 SPINACH 思路上推广：ReAct + KG 探索工具的 Text2SPARQL（[arXiv:2510.02200](https://arxiv.org/abs/2510.02200)）。

#### GraphDB TTYG 多方法 Agent

同一 Agent 可挂：

| 方法 | 擅长 | 弱项 |
| --- | --- | --- |
| SPARQL（需本体） | 封闭题、聚合 | 依赖好 schema |
| Full-text | 开放文本、字面量/IRI | 聚合差 |
| Semantic similarity / ES·OS 向量字段 | 开放语义 | 聚合差 |
| ChatGPT Retrieval Connector | RDF 切块向量 | 聚合差 |
| Autocomplete / labels FTS（IRI discovery） | 补全不完整查询里的 IRI | 辅助 |

另有隐藏 **Now** 工具处理相对时间。Explain 可展示每轮用了哪方法、哪条查询。

**适用 / 代价**：schema 巨大或不规则时几乎刚需；多轮 LLM + 多次查询，延迟与费用高。

---

### 1.4 本体路径模式进 Prompt

面向 **CIDOC-CRM** 等「事件中心、长路径」本体：

1. 预计算或检索半径 ≤ r 的 **类–属性–类** path patterns。  
2. 两阶段：先预测相关路径，再把路径写入 prompt 生成 SPARQL。  
3. 相对「只给类表+属性表」基线，公开实验约 **0.19 → 0.66** 量级提升（ChatGPT-3.5、专用 benchmark）。

制造领域（Bosch Line KG 等）同类结论：**只喂相关 schema 片段**优于整库。

---

### 1.5 编辑器式 TBox 全文（不写 SPARQL）

WebProtégé / Protégé：Lucene 或 rendering cache 索引 localName、`rdfs:label` 等多语言 annotation。  
适合人找类；可作 NL 流水线的 **IRI 发现后端**，单独不足以做复杂问答。

---

## 2. 「问题如何碰到 OWL」——机制对照

| 系统 | TBox 如何进模型 | 有无独立「本体元素检索」 | ABox 如何查 |
| --- | --- | --- | --- |
| LangChain GraphDB QA | 整份/CONSTRUCT Turtle | 弱（一次塞入） | 生成的 SPARQL |
| GraphDB TTYG SPARQL | 命名图/CONSTRUCT + IRI discovery 工具 | 中（autocomplete/labels） | SPARQL + 可选 FTS/向量 |
| Stardog Voicebox | **向量匹配** label/comment 等 | **强** | SPARQL（可联邦） |
| Progressive reveal | LLM 粗选 + service **寻路切片** | **强**（非向量） | SPARQL |
| AllegroGraph NLQ | SHACL/CPT + **问句–SPARQL 向量对** | 强（示例检索） | SPARQL |
| GraphTalker | SHACL + context 文件 + 迭代执行 | 中强 | 迭代 SPARQL |
| SPINACH | 工具现场搜 schema/实例 | **强**（探索） | 迭代 SPARQL |
| CIDOC 路径法 | 检索 path patterns | 强（路径级） | SPARQL |

---

## 3. 建议索引 / 物化什么（实现清单）

若自建「问题 → OWL 仓库」检索层，主流 implicitly 依赖这些物化：

### 3.1 元素级文档（供向量或 Lucene）

每条文档对应一个 IRI，建议字段：

- `iri`, `kind` ∈ {Class, ObjectProperty, DatatypeProperty, Individual?}  
- `localName`, `prefix`  
- `labels[]`（`rdfs:label` 多语言）, `comments[]`  
- `synonyms[]` / `skos:altLabel`（若有）  
- `superClasses[]` / `subClasses[]`（一层或有限深度）  
- `domainIncludes[]`, `rangeIncludes[]`（或精简后的 domain/range）  
- `embedding_text` = 拼接 label + comment + 所属层级短路径  

Stardog：schema 侧几乎只信 label/comment。  
AllegroGraph：另建 **NLQ 示例库**（问句向量 → 金牌 SPARQL）。

### 3.2 结构切片 API（供精炼阶段）

给定种子 IRI 集合，返回：

- 邻接公理：`subClassOf`、等价、属性定义域/值域、restriction 摘要  
- 类间最短路径（Progressive reveal 的 missing links）  
- 可选：属性用法样例三元组（SPINACH `get_property_examples`）  
- 序列化：优先 **Turtle 子集** 或 **CPT/JSON**（控 token）

### 3.3 仓库侧能力

- 命名图隔离 TBox / ABox  
- SPARQL 端点 + 清晰错误信息（供修复环）  
- 可选：FTS、autocomplete、推理开关（TTYG 常用 **显式** 本体，避免推理噪声）

---

## 4. 推荐落地方案（按目标拆）

### 目标 A：只用问题检索 OWL（TBox）

```
问题
 →（可选）LLM 抽短语
 → 向量 + 关键字 检索 3.1 索引
 → top-k IRI
 → 切片 API 拉公理邻域
 → 返回：元素卡片 + Turtle/JSON 切片
```

对齐：**Stardog 前半段 + WebProtégé 检索 + Progressive 的切片思想**。  
不强制生成 SPARQL。

### 目标 B：问题查仓库里的实例（ABox），OWL 当 schema

在 A 之上：

```
切片足够？
  否 → 按 missing links 扩片 / 或升级 ReAct 工具
  是 → LLM 生成 SPARQL → 执行 → 修错 ≤ N 次 → 摘要
```

对齐：**Voicebox 全链路** 或 **TTYG SPARQL**；大本体用 Progressive / SPINACH。

### 目标 C：企业大 OWL（数百类以上）

优先顺序：

1. **禁止**默认整库 Turtle 进每次请求。  
2. **必须有**元素检索或渐进切片（向量 **或** LLM+寻路）。  
3. 复杂/不规则再用 ReAct（SPINACH 风格工具：search / describe / execute）。  
4. 沉淀 few-shot / NLQ VDB（AllegroGraph 路线）提升稳定问法。  
5. 用 SHACL 或自研 CPT 表达「可查询形状」，完整 OWL DL 仅作校验与推理，不进主 prompt。

---

## 5. 常见失败模式

| 现象 | 常见原因 | 主流对策 |
| --- | --- | --- |
| 生成不存在的谓词 | schema 过大或过少、噪声公理 | 切片；Prompt 白名单；执行校验 |
| 聚合题答成聊天 | 只用了 FTS/向量方法 | TTYG：SPARQL 方法必开 |
| 大小写/同名职业等 fragile | 字面量与 IRI 不一致 | 示例库校正；保存订正后的 NL↔SPARQL |
| 路径题连不上 | 缺中间桥类 | Progressive missing links + 寻路；CIDOC 路径模式 |
| 上下文爆 | 整 OWL / 推理闭包 | explicit only；CPT；top-k 邻域 |
| 小模型写不出合法 SPARQL | 能力不足 | 换模型；多修错轮；Agent 拆步 |

---

## 6. 与本仓库

- 已有 **Jena/TDB2 OWL** 与问数侧 Snapshot/嵌入，偏 **语义层词表召回 → SQL**，不是 Text2SPARQL。  
- 若产品要「问题查 OWL 仓库」，应新开能力：  
  - **TBox 索引**（label/comment 向量 + 可选 Lucene）；  
  - **切片 CONSTRUCT**；  
  - 可选 **SPARQL 生成 + 执行修复环** 或 ReAct。  
- 对标优先级：**Stardog Voicebox 概念对齐** ≈ 你们若已有嵌入基建最快对齐；大本体加 **Progressive 切片**；难例加 **SPINACH 工具**。  
- **不要**用 Auto Ontology 当 OWL 方案参考实现。

---

## 7. 参考

- GraphDB TTYG：https://graphdb.ontotext.com/documentation/11.5/talk-to-graph.html  
- Ontotext × LangChain NLQ：https://www.ontotext.com/blog/natural-language-querying-of-graphdb-in-langchain/  
- Stardog Voicebox：https://docs.stardog.com/voicebox/  
- Stardog Voicebox 建模指南：https://docs.stardog.com/voicebox/voicebox-dev-guide/  
- Progressive ontology revealing：https://arxiv.org/html/2410.09244  
- SPINACH 论文：https://aclanthology.org/2024.findings-emnlp.938/  
- SPINACH 工具 prompt：https://github.com/stanford-oval/spinach/blob/main/spinach_agent/prompts/controller.prompt  
- ARUQULA：https://arxiv.org/abs/2510.02200  
- AllegroGraph NLQ：https://franz.com/agraph/support/documentation/natural-language-sparql-queries.html  
- AllegroGraph GraphTalker：https://franz.com/agraph/support/documentation/graphtalker.html  
- CIDOC 路径 + LLM：https://doi.org/10.1145/3708326  
