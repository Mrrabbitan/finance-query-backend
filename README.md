# 财数智查后端

根据实施方案 V0.5 实现的本地初版。以资产原值为切入点，验证可信身份、发布版本、准入、参数化查询以及结果和证据追溯。

## 本地启动

需要 Docker Desktop、Docker Compose、curl、jq 和 OpenSSL。首次运行会准备容器镜像和 Maven 依赖。

```bash
./start.sh
./demo.sh
./check.sh
```

服务默认监听 `127.0.0.1:18083`，健康地址为 `/actuator/health`。首次启动会在项目的 `.env` 中生成本地令牌及数据库凭据。重复启动复用同一份配置和同一个持久化卷。停止服务用 `./stop.sh`。

`demo.sh` 用普通分析员身份查询账簿 `L001`、期间 `2025-06` 下资产 `A001` 的原值。返回任务标识、取数值、发布版本和字段证据。全部业务行均为模拟数据。

`check.sh` 验证金额分支、条件澄清、相同请求重复提交、越账簿拒绝和业务库的对象级只读授权。

## HTTP 接口

| 路径 | 用途 |
|---|---|
| `GET /actuator/health` | 检查应用和控制库是否就绪 |
| `GET /api/v1/me` | 查看本地身份及其获准账簿 |
| `GET /api/v1/catalog/releases/active` | 查看当前发布的演示口径及其证据 |
| `GET /api/v1/catalog/releases/{releaseId}` | 回看指定的发布版本 |
| `GET /api/v1/governance/catalog/evidence/pending` | 治理人员查看待核证据 |
| `POST /api/v1/queries` | 提交查询，需要 `Idempotency-Key` |
| `GET /api/v1/queries/{id}` | 查询本人任务及当时使用的口径和证据 |

请求使用 `Authorization: Bearer …`，账簿授权由服务端身份决定。请求体字段为 `question`、`ledger`、`period`、`assetCode` 和可选 `kind`。当前支持问题 `资产原值`，默认通道为 `READ_ONLY`。选择 `ASSET_CARD_TASK` 将收到明确的未接入状态。发送新的查询条件时需要新的幂等键。

每次 HTTP 响应带有 `X-Request-Id`，查询任务的 `id` 用于回读及持久化关联。原系统、4A、塔娃和运行遥测通过后续联调接入，当前本地身份和模拟数据足以独立演示。

[后端架构与技术选型](docs/后端架构与技术选型.md)
