# ADR 0001：问数术语嵌入策略

## 状态

已采纳（2026-11-14 Asia/Shanghai）；修订（2026-12-07 Asia/Shanghai）：禁止未配 endpoint 时使用本地哈希。

## 背景

NVIDIA Auto Ontology 用 NIM embeddings + pgvector 做术语召回。本网关需在配置真实嵌入服务后具备语义召回，并允许生产接入 NIM / 智谱等 OpenAI 兼容接口。

## 决策

1. `TermEmbedder` 可插拔：配置 `federation.ask.embed-endpoint` 后用 `HttpTermEmbedder`（OpenAI 兼容，含 NIM）。**未配置 endpoint 时返回 `null`，禁止静默使用 `HashingTermEmbedder`。**
2. `HashingTermEmbedder` 仅保留作单测/显式注入工具；生产路径（`OntologyTools.termEmbedderOf`、`AskEmbedSettings`、`KnowledgeVectorIndex`、`OntologyEmbeddingIndexer`、`PgvectorTermRetriever`）均不得在缺 endpoint 时回退哈希。
3. `HttpTermEmbedder` 默认 `allowFallback=false`：HTTP 失败直接抛错，不污染向量库。
4. `OntologyEmbeddingStore` 可插拔：`file` / `jdbc` / `both`（默认 `both`）。`OntologyEmbeddingIndex` 按词表指纹缓存（内存 → JDBC `fed_ontology_embedding` → 落盘）；无 embedder 时索引为空。
5. **有 endpoint 才重建**：本体 CRUD 后发布 `OntologyMutatedEvent`，`OntologyEmbeddingIndexer` 在 embedder 非空时 `rebuild`；否则打 warn 并跳过。
6. 可选 `federation.ask.pgvector-url`：仅 ANN 加速（`<=>`）。URL 空或连接失败时自动 disabled；`embedder == null` 时 upsert/retrieve 为空操作。
7. 召回顺序：字面命中 → **pgvector（若启用且有 embedder）** → 嵌入索引 → n-gram → 编辑距离（searchEntities）。无 embedder 时仅字面 + n-gram。

## 后果

- 未配嵌入 endpoint 时问数仍可用字面/n-gram 召回，但**不会**用哈希假装语义向量。
- 生产必须配置真实嵌入服务才能启用语义检索与知识库稠密向量。
- `HashingTermEmbedder` 仍可用于离线单测（显式 `new HashingTermEmbedder()`）。
