# 主流本体平台如何「检索本体」调研

状态：调研笔记（2026-12-05 Asia/Shanghai）  
对照本仓库问数路径：`BusinessContextBuilder` / `OntologyTools` / ADR `0001-term-embedding.md`。

先分清两类「检索」（平台文档常混在一起）：

1. **模式/术语检索（schema / semantic layer）**：按问题找到「类、属性、关系、指标」——问数前要的。
2. **实例检索（objects / ABox）**：按条件找到业务对象行——数据查询，不是术语召回。

---

## 1. Palantir Foundry Ontology

**模式侧（Ontology Manager）**  
全局搜索条可查 object type / property / link / action 等；结果标出命中字段，支持预览打开。  
来源：[Ontology Manager · Navigation](https://www.palantir.com/docs/foundry/ontology-manager/navigation)

**实例侧（Object Explorer / API）**  
- 对标记为 Searchable 的字符串属性建索引；默认 Lucene StandardAnalyzer：切词 + 小写。  
- 查询语法含短语、AND/OR、前缀等；属性需 Searchable render hint，改配置后要重索引。  
- API：`POST .../objects/{objectType}/search`，结构化过滤 + 文本算子（`containsAllTerms` 等），可选按 relevance 排序。  
来源：[Understanding text search](https://www.palantir.com/docs/foundry/object-explorer/understanding-text-search)、[Search Objects API](https://www.palantir.com/docs/foundry/api/ontologies-v2-resources/ontology-objects/search-objects)

**特征**：模式发现用产品内搜索；运行时大量是**实例倒排索引**，不是每次对 OWL 跑 SPARQL 找类名。

---

## 2. NVIDIA Auto Ontology（与本仓库最接近）

官方架构写明语义层检索工具 `retrieve`：

- **向量**：Term / Attribute / Definition（SQL attribute）等写入 **pgvector**（`EMBED`）。  
- **字面**：名称 **substring** 搜索。  
- 返回表/列描述、样例值、定义 SQL、`find_join_path` 等。  

`check_answerable`（`POST /api/question-entity-coverage`）：

1. LLM 从问题抽实体短语；  
2. 嵌入检索候选 attribute / SQL attribute / term，再经模型筛相关性；  
3. 覆盖率 = 短语落在距离阈值内（或命中存库样例值）的比例。  

来源：[auto-ontology architecture.md](https://github.com/NVIDIA/auto-ontology/blob/main/docs/architecture.md)、[semantic_search.py](https://github.com/NVIDIA/auto-ontology/blob/main/auto_ontology/retrieval/data_access/semantic_search.py)

**特征**：**问题 → 术语嵌入/子串 → 语义层对象**；不是「问题当 SPARQL 条件查本体文件」。

---

## 3. Ontotext GraphDB（经典 Semantic Web）

- **SPARQL**：模式与数据的主查询语言；NLQ 常把 **ontology/schema 整段 Turtle** 塞进 LLM，再生成 SPARQL。  
- **全文**：`?value onto:fts (query …)` 搜字面量与 IRI；另有 Connector → Lucene/ES/OpenSearch。  
- **Talk to Your Graph**：可组合 SPARQL + FTS + 向量相似 + Retrieval Connector。  

来源：[Full-text search](https://graphdb.ontotext.com/documentation/11.5/full-text-search.html)、[Talk to Your Graph](https://graphdb.ontotext.com/documentation/11.5/talk-to-graph.html)、[NLQ + LangChain](https://www.ontotext.com/blog/natural-language-querying-of-graphdb-in-langchain/)

**特征**：本体常作为 **LLM 的 schema 上下文** 或 **FTS/向量索引的文档**；精确聚合走 SPARQL。

---

## 4. Protégé / WebProtégé（编辑器）

- Desktop：`OWLEntityFinder` + rendering cache（含 `rdfs:label` 等短名）做实体查找。  
- WebProtégé：**Lucene** 索引 localName、前缀名、多语言 annotation（含 label），分词/keyword 双字段，分页高亮。  

来源：WebProtégé search/indexing 文档与实现说明（LuceneEntityDocumentTranslator 等）

**特征**：为人编辑服务的 **标签/短名全文索引**，不是 NL2SQL 流水线。

---

## 5. 对照本仓库

| 能力 | 流行做法 | 本仓库现状 |
| --- | --- | --- |
| 术语召回 | 倒排/Lucene 或 嵌入+子串 | Snapshot 词表 `indexOf` → 可选 pgvector/嵌入/n-gram（ADR 0001） |
| 可回答性 | Auto Ontology `check_answerable` | `AnswerabilityChecker` + 可选 Explorer 工具 |
| Join | 语义层 `find_join_path` | `OntologyPathFinder` 在 Snapshot 关系图上搜 |
| SPARQL 查模式 | GraphDB / NL→SPARQL | 问数主路径几乎不用；子类等少量 SPARQL |
| 实例搜索 | Palantir Object Search | 不走本体库，走联邦 SQL |

结论：面向 **NL→SQL / Agent 问数** 的流行路径，是「本体/语义层先物化或建索引，再用问题做文本/向量术语检索」，而不是「把问题编译成 SPARQL 去扫本体文件」。本仓库主路径与 Auto Ontology 同类；与 GraphDB「SPARQL 一等公民」不同产品形态。

---

## 6. 可借鉴优先级（相对本仓库）

1. 词表从全表 `indexOf` 升级为 **倒排/Lucene**（WebProtégé/Palantir 模式侧同类）。  
2. 默认强化 **嵌入 + pgvector**（已有挂钩，对齐 Auto Ontology `retrieve`）。  
3. `check_answerable`：LLM 抽短语 + 距离阈值 + 样例值命中（Auto Ontology 已演进）。  
4. 不必为问数主路径上完整 SPARQL 问答，除非产品转向 KG 实例问答。
