# LibSeat V1 离线运营分析：M0–M3 已完成

核对日期：2026-11-25；业务基线：`7a0db25`；M3 交付基线：`ed36554`；交付命名基线：`f1c9a62`。本目录包含指标契约、六表采集、分层 SQL 模型，以及 M3 Airflow 编排、只读分析接口和管理端运营分析。V1 功能范围冻结，收尾状态、环境要求和演示流程见 [V1 交付说明](../docs/guides/v1-delivery.md)。

## 阅读入口

- [指标契约](docs/metrics.md)：五个指标、时间、粒度、分子分母与边界。
- [架构与字段边界](docs/architecture.md)：主线架构、schema、目录、字段白名单与版本。
- [M0 验收记录](docs/m0-acceptance.md)：实际执行结果、限制与后续阶段。
- [M1 操作与采集协议](docs/m1-ingestion.md) · [M1 验收记录](docs/m1-acceptance.md)。
- [M2 操作与建模协议](docs/m2-modeling.md) · [M2 验收记录](docs/m2-acceptance.md)。
- [M3 操作与接口协议](docs/m3-orchestration.md) · [M3 验收记录](docs/m3-acceptance.md)。
- [正常样例](fixtures/cases.json) / [异常样例](fixtures/invalid.json)：固定输入与人工预期。

## M3 完整演示与验证

执行 `./data-platform/scripts/m3-demo.ps1 up` 启动专用演示环境，在 `http://localhost:15173/admin/analytics` 登录查看。Airflow 为 `http://localhost:18080`，账号凭据保存在被忽略的本地环境文件；不在日志输出。日期补算使用 `m3-run.ps1 -From 2026-08-22 -To 2026-08-28 -Wait`，停止使用 `m3-demo.ps1 stop`。完整隔离验收入口为 `verify-m3.ps1`。

## M2 演示与验证

M1 持久演示数据就绪后，从仓库根目录执行 `./data-platform/scripts/m2-demo.ps1 up`，只启动分析库并构建/发布全量模型；`dirty` 处理待重算日期，`stop` 停止分析库并保留结果。完整隔离验收入口为 `./data-platform/scripts/verify-m2.ps1`，细节见 [M2 说明](docs/m2-modeling.md)。

## M1 演示与验证

从仓库根目录执行 `./data-platform/scripts/m1-demo.ps1 up` 初始化持久演示源和分析库；`daily` 执行增量、对账及按需修复；`stop` 停止并保留数据卷。首次运行生成被忽略的 `.env.m1.local`，不修改原业务配置。

完整隔离验收使用 `./data-platform/scripts/verify-m1.ps1`，包括权限、回滚、并发快照、归档、晚提交、十万条数据和真实 HTTP 业务链路，结束后清理本次验证环境。详细 CLI、退出码、环境变量和归档保留期以 [M1 操作说明](docs/m1-ingestion.md)为准。

## M0 一次性验证

前提：Windows PowerShell 7、uv、Docker Desktop Linux 引擎；Python 3.12.13 可由 uv 安装。当前已锁定平台依赖，不使用根目录 `.env`、原 API 测试虚拟环境或业务数据库。宿主机 `127.0.0.1:15432` 必须空闲，Compose 项目 `libseat-data-m0` 必须没有已有容器。

从仓库根目录执行：

```powershell
./data-platform/scripts/verify-m0.ps1
```

流程：工具/端口检查 → `uv sync --frozen` → 确定性和质量检查、pytest → 临时 PostgreSQL → Python 载入 → dbt 连接、单模型及五项数据测试 → Python 回读 → 资源记录 → 清理本次容器。重复执行使用相同输入，数据库数据随容器退出丢弃。

脚本通过临时进程环境传入随机密码，退出后恢复原环境。只允许固定的 M0 用户、数据库、主机和端口，不提供业务 DSN 参数；发现占用不自动换端口，发现已有 M0 容器不复用或删除。失败返回非零退出码，并在启动过容器的情况下执行清理；若 Docker 失联导致清理失败，记录为验收失败，不宣称已清理。

运行证据位于 `.artifacts/<运行编号>/`，包含命令日志、dbt manifest/run_results 和 `result.json`；不纳入 Git。目录由脚本加互斥锁，防止两个验证流程同时覆盖数据库。

## 单独检查样例

在 `data-platform` 目录执行：

```powershell
uv sync --frozen
uv run --frozen python -m m0 generate --check
uv run --frozen python -m m0 validate
uv run --frozen pytest -q
```

有意修改场景后才执行 `uv run --frozen python -m m0 generate`，同时复核 JSON 人工预期和文档。生成器使用固定 UUID 命名空间、固定业务日期及手写场景，不使用随机状态或系统当天。目录的 `.gitattributes` 固定 LF，避免 Windows checkout 换行转换破坏逐字节确定性检查。

`m0` CLI 支持 `generate [--check]`、`validate`、`load`、`verify`。后两项由验证脚本调用，不应改成连接其他数据库。M0 的 dbt 单模型只验证输入计数，**不验证五个业务指标的生产 SQL**；正式指标已由 M2 模型和专用验收实现。

## 可选扩展

M3 已完成 V1 离线运营分析。原规划中的 M4 CDC/Kafka/Flink 与 M5 实时恢复验收均为可选扩展，尚未实现，不属于本版待交付任务，也不会自动启动。历史验收中的“下一阶段”描述保留当时语境，当前范围以 V1 交付说明为准。
