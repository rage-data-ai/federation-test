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

### F6 Voicebox 式检索（替换 indexOf 词表主路径）

- [ ] F6.1 构建元素索引：每个 Class/Attribute/Relationship/Axiom 一条文档（label+comment+aliases+kind）  
- [ ] F6.2 问题 → LLM 抽概念短语（可关）  
- [ ] F6.3 嵌入检索 top-k 元素（pgvector 或本地向量）；字面匹配仅作补充  
- [ ] F6.4 命中后扩展：类的属性/关系邻域、相关公理  
- [ ] F6.5 覆盖率：短语是否落在距离阈值内（对齐 check_answerable）  

### F7 上下文 → SQL（本产品差异点）

Stardog 生成 SPARQL；本仓库数据在联邦 SQL：

- [ ] F7.1 检索结果编译为 `BusinessContext`（表、列、join、条件、度量）  
- [ ] F7.2 无映射的元素不得进入 SQL  
- [ ] F7.3 Explorer 工具改为：`searchModel` / `describeClass` / `findRelationships` / `checkAnswerable`  
- [ ] F7.4 拒答策略：覆盖不足时澄清，不编造谓词  

### F8 废弃

- [ ] F8.1 废弃「Snapshot 五种实体 + 全表 indexOf」作为主召回  
- [ ] F8.2 废弃码值顶级实体与「派生概念」菜单名（能力并入属性枚举与公理）  
- [ ] F8.3 废弃表勾选多阶段 draft 主入口  

---

## 5. API 形态（目标）

```
GET  /api/v1/ontology                 → 全貌 Snapshot { classes, attributes, relationships, axioms }
GET  /api/v1/ontology/classes
GET  /api/v1/ontology/attributes
GET  /api/v1/ontology/relationships
GET  /api/v1/ontology/axioms
PUT  /api/v1/ontology/classes/{name}  …
PUT  /api/v1/ontology/attributes/{name}
PUT  /api/v1/ontology/relationships/{name}
PUT  /api/v1/ontology/axioms/{name}
DELETE /api/v1/ontology/entities/{name}
POST /api/v1/ontology/generate        → 用例生成（SSE）
POST /api/v1/ontology/retrieve        → Voicebox 式检索试跑（调试）
GET  /api/v1/ontology/health
GET  /api/v1/ontology/versions …
```

过渡期可读旧字段名做一次迁移读入，写入只写新模型。

---

## 6. 实施顺序与进度

1. [x] 本清单入库；侧栏子菜单 + 全貌/四 List 壳（`App.vue` / `OntologyShell` / `OntologyView` panel）  
2. [ ] 后端 Snapshot 改名为 classes/relationships/axioms；迁移 RdfIO（过渡期 API 仍用 concepts/relations/definedConcepts）  
3. [x] Voicebox 检索：嵌入候选 + 字面优先合并（`BusinessContextBuilder`）；废弃「先全表 indexOf」  
4. [x] 控制台移除表起草主入口；`OntologyDraftService` 标 `@Deprecated`；用例生成 API 待 F4  
5. [x] e2e 子菜单用例；单测置信度断言对齐新召回  

验收（当前）：控制台可按全貌/类/属性/关系/公理浏览编辑；问数召回已 Voicebox 化（字面优先 + 嵌入补充）。完整 Snapshot 更名与用例生成仍待办。
