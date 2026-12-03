# 本体能力成熟度对照与改进

对照对象：Palantir Ontology / Ontology Manager、NVIDIA Auto Ontology（以及同类「语义层 + 治理」商业方案）的公开能力与常见落地路径。本仓库目标不是复刻 Foundry，而是把问数前的**可验证语义层**补齐到可运维水准。

## 现状（本仓库已有）

| 能力 | 状态 |
| --- | --- |
| OWL/TDB2 本体存储、Turtle 导出 | 有 |
| 概念/属性/关系/码值/派生概念 + 物理映射 | 有 |
| LLM 起草、主题域、审定（certified） | 有 |
| 版本快照与回滚 | 有 |
| 术语嵌入检索、ChatFlow 问数 DAG | 有 |
| 联邦 SQL / 多源目录 | 有 |

## 相对商业平台的主要差距

1. **Validate / 健康度**：商业侧在发布前有覆盖率、断链、映射一致性检查；本仓库此前主要靠人工看控制台树与孤儿高亮。
2. **变更影响预览**：版本可回滚，但缺少「相对当前改了什么」的实体级 diff。
3. **对象动作 / 工作流绑定**：Palantir 将 Action 挂在 Object Type 上；本仓库侧重问数与联邦查询，暂不纳入本迭代。
4. **全量血缘与权限细粒度到对象属性**：超出当前联邦网关范围，后续再议。

## 本迭代已落地

1. `GET /api/v1/ontology/health`：对照元数据输出 score + error/warn/info（缺表/缺列、大表无时间列、孤儿属性、断关系、未审定派生等），控制台「健康检查」面板。
2. `GET /api/v1/ontology/versions/{id}/diff`：版本相对当前工作本体的 added/removed/changed，控制台版本弹窗「对比」。

## 建议后续优先级

1. Turtle/OWL 导入（现仅导出）+ dry-run diff，对接 Protégé 等工具链。
2. 起草提案门禁：SSE 草稿先落 pending/version，控制台确认后再 apply（避免起草即生效）。
3. 问数反馈 `disposition=ontology` → 可一键应用的改本体工单（现仅记录）。
4. 已审定派生概念带 `sqlExpression` 的 analytics 快路径（设计 §7.7，绕过自由规划）。
5. 健康检查一键跳转编辑；error 级问题可阻断「推荐问数」；按主题域覆盖率仪表。
