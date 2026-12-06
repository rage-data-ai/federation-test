# 联邦问数

跨源联邦查询网关上的对话式问数（AgentScope 编排）。

## Language

**AskRuntime（问数运行时）**:
问数门面：概念对齐 → TBox 邻域 → AgentScope 工具循环 → 答案/澄清；对外 SSE 契约见 `docs/non-ontology-rebuild-plan.md`。
_Avoid_: ChatFlow, AskService（已拆除）, pipeline

**AgentScope**:
阿里 AgentScope Java；本仓库用 `ReActAgent` + DashScope 模型与白名单工具做问数编排。
_Avoid_: Tinyflow, LangChain4j（已移除，模型客户端一律 AgentScope）

**Align（对齐）**:
把自然语言问题命中到本体类/属性/关系（含必存术语向量）。
_Avoid_: retrieve-only, RAG-only

**TBox 邻域**:
以种子类为中心的 SPARQL 扩邻域（层级/关系/属性）。

**Run（问数回合）**:
一次用户提问及其流水线结果；可归入 Conversation。

**Conversation（对话）**:
同一用户的多轮问数序列，用 conversationId 串联。

**本体（Ontology）**:
类 / 属性 / 关系 / 公理；控制台与 SPARQL P1/P2/P3 路径。

**数据源（Catalog）**:
联邦可查询的外部库连接配置。
