# 用自然语言问题检索 OWL 本体仓库：主流实现调研

状态：调研笔记（2026-12-05 Asia/Shanghai）  
目标：回答「如何用问题去查 OWL 本体仓库」，对照主流产品与开源/论文做法。

## 先分清你要查的是哪一层

| 层 | 内容 | 典型查询 |
| --- | --- | --- |
| **TBox / 模式** | OWL 类、属性、公理、`rdfs:label` | 「有哪些告警相关类？」「alertLevel 的定义域？」 |
| **ABox / 实例** | 按 OWL 约束存放的业务三元组 | 「本周有多少高风险告警？」 |

主流「NL → OWL 仓库」产品，绝大多数是：**用 OWL（或其子集）当 schema，把问题翻成 SPARQL，在同一仓库里查 ABox**；真正「只查模式、不碰实例」的产品能力往往是同一套流水线的前半段（实体/类链接）或编辑器全文搜索。

下面按**实现范式**归纳，再列代表项目。

---

## 范式一：整份（或切片）OWL 塞进 Prompt → 一次生成 SPARQL

**流程**

1. 从仓库取出本体：命名图 `CONSTRUCT`，或本地 Turtle/RDF/XML。  
2. 序列化为紧凑 **Turtle**（带前缀），作为 schema 上下文。  
3. LLM：`问题 + Turtle schema` → SPARQL。  
4. 在 SPARQL 端点执行；语法错则把错误信息塞回 LLM 修复。  
5. 再用 LLM 把结果说成自然语言（可选）。

**代表**

- **LangChain `OntotextGraphDBQAChain`** + GraphDB：[Ontotext 博客](https://www.ontotext.com/blog/natural-language-querying-of-graphdb-in-langchain/)  
  - `query_ontology` 或 `local_file` 提供 OWL/schema。  
  - Prompt 明确要求「只用 schema 里出现的类和属性」。  
- **GraphDB Talk to Your Graph** 的 **SPARQL query** 方法：[文档](https://graphdb.ontotext.com/documentation/11.5/talk-to-graph.html)  
  - Agent 需配置「命名图中的本体」或「拉取本体的 CONSTRUCT」。  
  - 要求 LLM 支持 tool call、能写 SPARQL、上下文够大。

**适用**：本体中等体量（能塞进上下文）；要精确聚合/路径查询。  
**风险**：整库 OWL 过大则塞不下；噪声公理会诱导幻觉。实践上常只 CONSTRUCT `owl:Class` / ObjectProperty / DatatypeProperty 等显式三元组，排除冗余推理结果。

---

## 范式二：先「问题 → 本体元素」检索，再生成 SPARQL（推荐大型 OWL）

**流程**

1. 从问题抽关键概念/短语（LLM 或规则）。  
2. 用 **向量 / 标签索引** 把短语对齐到 OWL 类、属性（`rdfs:label`、`rdfs:comment`、同义词）。  
3. 只把命中的类/属性/层级/domain·range 片段交给 LLM。  
4. LLM 生成 SPARQL → 执行 → 汇总。

**代表**

- **Stardog Voicebox**：[官方流程](https://docs.stardog.com/voicebox/)  
  1. LLM 从问题识别语义概念；  
  2. **嵌入向量库**把概念匹配到底层 ontology/model（及 few-shot 示例）；  
  3. 匹配到的模型概念 + 示例 → LLM 生成 SPARQL；  
  4. 执行（可联邦成 SQL）→ LLM 摘要。  
  - 建模侧明确依赖：`rdfs:label` / `rdfs:comment`、`rdfs:subClassOf`、`schema:domainIncludes`/`rangeIncludes`（少用 `rdfs:domain`/`range`）；模型要精简，不要整包导入巨大上层本体。  
- **渐进揭示本体（Progressive Ontology Revealing）**，企业电信 KG（约 500 概念 / 7000+ OWL 公理）：[arXiv:2410.09244](https://arxiv.org/html/2410.09244)  
  - 近似：用自然语言版本体描述对齐问题相关概念；  
  - 精炼：外部 ontology service 按需切片 OWL，多轮给 LLM；  
  - 翻译：切片足够后生成 SPARQL。  
  - 动机：整份 OWL 塞 prompt 不可行且有害。

**这与「用问题检索 OWL 仓库」最贴近**：先检索 TBox 相关切片，再（可选）查 ABox。

---

## 范式三：Agent / ReAct 探索仓库（边查边写 SPARQL）

**流程**

LLM 持有工具，多轮：搜实体/属性 → 看样例 → 跑中间 SPARQL → 根据结果或报错改写 → 直到可答。

**代表**

- **SPINACH**（Stanford）：[论文](https://aclanthology.org/2024.findings-emnlp.938/)、[代码](https://github.com/stanford-oval/spinach)  
  - 工具如：search、get entry、get property examples、`execute_sparql`、stop。  
  - 面向 Wikidata 这类巨大、不规则 schema；不假设问题里已链好实体。  
- **ARUQULA**：在 SPINACH 思路上推广 Text2SPARQL + ReAct + KG 探索工具（[arXiv:2510.02200](https://arxiv.org/abs/2510.02200)）。  
- **GraphDB TTYG**：可组合 SPARQL + 全文 + 相似度 + Retrieval Connector；LLM 选方法并调工具。

**适用**：schema 巨大或不完整、一次性塞 prompt 失败时。  
**代价**：多轮 LLM + 多次查询，延迟与费用高。

---

## 范式四：本体路径 / 模式模板进 Prompt

**流程**

预计算或检索「类–属性–类」路径模式；按问题选出半径 ≤ r 的路径写入 prompt，再生成 SPARQL。

**代表**

- CIDOC-CRM 文化领域两阶段路径方法（[ACM](https://doi.org/10.1145/3708326)）：相对「只给类表/属性表」基线，准确率可大幅提升。  
- 制造领域 context-aware prompting（Bosch Line KG 等）：只喂相关 schema 片段优于整库（[arXiv:2507.22619](https://arxiv.org/pdf/2507.22619)）。

**适用**：事件型、长路径本体（CRM、工业模型）。

---

## 范式五：不是 NL→SPARQL，而是「编辑器式」本体全文检索

若目标是人找类名/标签（Protégé、WebProtégé）：对 localName、`rdfs:label` 等建 **Lucene**，不是把问题翻成 SPARQL。这能支撑「问题里的词对齐到 IRI」，但通常不单独完成复杂问答。

---

## 对照表

| 项目 / 工作 | OWL 角色 | 问题如何碰到本体 | 最终查什么 |
| --- | --- | --- | --- |
| LangChain + GraphDB QA Chain | Schema 全文（Turtle）进 prompt | 几乎整份 TBox 上下文 | SPARQL → ABox |
| GraphDB Talk to Your Graph | 命名图/CONSTRUCT 供 SPARQL 方法 | LLM tool + 可选 FTS/向量 | 多方法；主路径仍常是 SPARQL |
| Stardog Voicebox | 受限 OWL/RDFS 数据模型 | **向量对齐**类/属性后再生成 SPARQL | SPARQL（可联邦） |
| Progressive reveal (2410.09244) | 企业 OWL | **迭代切片**相关公理 | SPARQL |
| SPINACH / ARUQULA | 大图 schema | **工具探索** TBox/ABox | 迭代 SPARQL |
| CIDOC 路径方法 | 路径模式 | 检索相关 path patterns | SPARQL |
| Auto Ontology（NVIDIA） | **不用 OWL** | pgvector 语义层 | SQL（对照用，非本目标） |

---

## 若你要实现「问题 → OWL 本体仓库」

建议按目标二选一（可组合）：

### A. 查模式（TBox）：问题对齐到类/属性 IRI

1. 摄入 OWL → 抽取 Class / ObjectProperty / DatatypeProperty + label/comment/synonym。  
2. 建 **向量索引 + 可选 Lucene**（对齐 Stardog / WebProtégé）。  
3. 问题 →（可选 LLM 抽短语）→ 检索 top-k 本体元素 → 返回 IRI、公理邻域（`subClassOf`、domain/range）。  
4. 需要时再对仓库跑 `DESCRIBE` / 小范围 CONSTRUCT 补全。

### B. 查数据（ABox）：问题 → SPARQL

在 A 的检索结果之上：

1. 只把 **检索到的 OWL 切片**（或渐进扩大的切片）交给 LLM；  
2. 生成 SPARQL → 在 Jena/TDB2、GraphDB、Stardog 等端点执行；  
3. 失败则回传错误再修，或升级为 ReAct 探索（SPINACH 风格）。

**不要**默认把整份 OWL Turtle 塞进每次请求（企业本体常见失败点）。  
**不要**指望 Auto Ontology 路线：它是 Postgres 语义层 + SQL，不是 OWL 仓库。

### 与本仓库的关系（简要）

本仓库已有 Jena/TDB2 OWL 存储与问数侧「Snapshot 词表 / 嵌入」路径，偏向语义层召回而非 Text2SPARQL。若产品目标改为「问题查 OWL 仓库」，更接近上表 **Stardog / Progressive reveal / GraphDB TTYG**，而不是 NVIDIA Auto Ontology。

---

## 参考链接

- GraphDB Talk to Your Graph：https://graphdb.ontotext.com/documentation/11.5/talk-to-graph.html  
- Ontotext × LangChain NLQ：https://www.ontotext.com/blog/natural-language-querying-of-graphdb-in-langchain/  
- Stardog Voicebox：https://docs.stardog.com/voicebox/  
- Progressive ontology revealing：https://arxiv.org/html/2410.09244  
- SPINACH：https://aclanthology.org/2024.findings-emnlp.938/  
- ARUQULA：https://arxiv.org/abs/2510.02200  
