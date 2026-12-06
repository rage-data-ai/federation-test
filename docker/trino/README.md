# Trino

本仓库**不再**在本机 Docker Compose 启动 Trino，也不再维护本地 `catalog/` / `kafka/` 样例文件。

## 部署

使用 [`trinok8s.yaml`](./trinok8s.yaml)：

```bash
kubectl apply -f docker/trino/trinok8s.yaml
# 集群外：http://<节点IP>:30081
# JDBC：jdbc:trino://<节点IP>:30081
```

## Catalog

权威定义在联邦库 MySQL（`fed_catalog`）。网关保存或启动时对 Trino 执行 `CREATE/DROP CATALOG`，不写网关本地文件。

Trino 476 的 `catalog.store=file` 只落在集群 PVC（`trino-catalog`），与网关解耦。Kafka SASL 属性内联进 catalog properties 并自引用该路径。

网关连接示例：

```bash
export TRINO_JDBC_URL=jdbc:trino://<节点IP>:30081
export TRINO_USER=federation
```
