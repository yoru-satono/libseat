# M0 架构与环境基线

核对日期：2026-11-22；业务代码基线：`7a0db25`。本文保留 M0 架构契约；已实现的 M1 采集与运行边界见 [M1 说明](m1-ingestion.md)。M0 仅实现图中隔离验证支路。

## 主线架构

```mermaid
flowchart LR
    B[业务 PostgreSQL] -->|M1 Python 只读抽取| O[独立分析库 ODS]
    O -->|M2 dbt| D[DIM / DWD / DWS / ADS]
    A[M3 Airflow] --> O
    A --> D
    D --> API[M3 Spring Boot 分析只读接口]
    API --> UI[Vue 运营分析页]
    B -->|M4 Debezium / Connect| K[Kafka]
    K --> F[Flink]
    F --> RT[分析库 RT]
    RT --> API
    X[M0 固定脱敏样例] --> P[M0 Python 装载]
    P --> M[临时 PostgreSQL m0]
    M --> DBT[M0 dbt 单模型]
    DBT --> V[M0 Python 回读]
```

M0 不连接图中的业务源，不启动原 Compose；只有一个内存文件系统 PostgreSQL 容器，使用单独 Compose 项目与数据库身份。dbt 模型输出 `case_id, reservation_segment_count, root_reservation_count, waitlist_count`，避免同时连接预约和候补明细造成多对多乘法计数。

## 后续 schema 分工

| Schema | 阶段 | 责任 |
| --- | --- | --- |
| `m0` | M0 | 仅样例输入与兼容性模型，随容器退出丢弃 |
| `ods` | M1 | 源表必要字段最新态、来源/批次，非完整变更历史 |
| `meta` | M1 | 运行批次、水位、核对与失败记录 |
| `dim` | M2 | 日期、馆、座位当前维度，开始采集后的日快照 |
| `dwd` | M2 | 预约段、根链会话、候补明细和质量状态 |
| `dws` | M2 | 馆日与馆小时汇总，保留分子分母 |
| `ads` | M2/M3 | 面向运营分析的可发布批次结果 |
| `rt` | M4 | CDC 最新态及实时结果，与离线表隔离 |

当前属性用于 V1 的历史记录分组，不能据此宣称发生时的院系、开放规则或座位状态。每日快照也不能还原日内任意时刻。

## 源字段白名单

以下为 M1 抽取上限，实际实施时按需求进一步缩减；不使用 `SELECT *`。源结构见 [01_schema.sql](../../backend/sql/init/01_schema.sql)。

| 表 | 允许字段 |
| --- | --- |
| `libraries` | `library_id, name, created_at` |
| `seats` | `seat_id, library_id, seat_no, floor, area, has_computer, has_power, has_window, status, created_at, updated_at` |
| `users` | `user_id, department, role, status, created_at, updated_at` |
| `reservations` | `reservation_id, user_id, seat_id, date, start_time, end_time, status, parent_id, checkin_at, cancelled_at, completed_at, created_at, updated_at` |
| `waitlists` | `waitlist_id, user_id, seat_id, date, start_time, end_time, status, offered_start_time, offered_end_time, notified_at, expires_at, created_at` |
| `system_rules` | `rule_id, library_id, open_time_start, open_time_end, advance_days_max, single_min_minutes, single_max_hours, daily_max_hours, checkin_early_minutes, checkin_late_minutes, no_show_threshold, suspend_days, updated_at` |

排除真实姓名、学工号、电话、邮箱、密码散列、QR token、邮件令牌、JWT、取消自由文本、管理员 IP 和审计自由文本。`user_id` 只用于内部关联，不作为公开身份展示。M0 所有 ID 都是固定生成的虚构标识。

`waitlists` 无 `updated_at`，不能照搬预约水位策略。预约表更新时间由触发器在事务内写入，不能把最大更新时间当作提交顺序；回看窗口、每日对账和修复属于 M1。馆规则采用整条馆级覆盖、缺失回退全局，不做逐字段合并。

## 目录分工

```text
data-platform/
  .python-version / pyproject.toml / uv.lock  独立锁定的 Python 环境
  compose.m0.yml                            仅临时数据库
  README.md                                一键入口和阶段边界
  docs/                                    指标、架构、实际验收
  fixtures/                                提交的固定 JSON 和黄金预期
  m0/                                      样例生成、质量检查、连接与回读
  dbt/                                     仅 M0 单模型及环境变量 profile
  scripts/                                 PowerShell 验证编排
  tests/                                   确定性、格式与异常场景
  .artifacts/ / .venv/                      本机产物，不提交
```

M0 自身不包含抽取或生产迁移；M1 在同目录新增独立 `ingestion/` 与演示/验证入口。尚未创建 Airflow DAG 或 Flink 工程。原 `backend/`、`frontend/`、`test/` 的运行依赖保持原有边界。

## 固定版本、端口和预算

| 项目 | 固定值 |
| --- | --- |
| Python | CPython 3.12.13，使用 uv 独立 `.venv` |
| dbt | Core 1.12.7 / postgres adapter 1.11.0，完整依赖见 `uv.lock` |
| Python 数据驱动 | psycopg binary 3.3.9；dbt 自身的 psycopg2 依赖由锁文件隔离管理 |
| 测试 | pytest 9.2.0 |
| PostgreSQL | 17.12，`postgres:17-alpine@sha256:526f86d93c6ea08fd3f1fe5605650cacc781b2c6013169a0ad8f42c7d3d84f32` |
| 数据库身份 | `libseat_m0` 用户 / `libseat_m0` 数据库；密码每次生成，只存在进程/容器环境 |
| 地址 | `127.0.0.1:15432`，不覆盖宿主机 5432 |
| Compose 项目 | `libseat-data-m0`，不设置全局固定 container_name |
| 存储 | PGDATA 使用 tmpfs，无持久数据卷；内存上限 768MiB |
| 并发 | dbt threads=2；同时只运行一套 M0 |
| 资源预算 | 数据库硬上限 768MiB，Python/dbt 预留约 1.5GiB（预算值，非测量保证） |

本机约 15.8GiB 物理内存；检查时 Docker 引擎内存约 7.66GiB。M0 不需要启动原业务应用。M4 重新测量资源，再决定实时组件的运行主机，不在 M0 安装它们。

M0 profile 通过环境变量读取密码，dbt 使用统计上报关闭。配置依据 [dbt PostgreSQL 文档](https://docs.getdbt.com/docs/local/connect-data-platform/postgres-setup)；驱动安装方式依据 [psycopg 文档](https://www.psycopg.org/psycopg3/docs/basic/install.html)。真实兼容结果以验收记录为准，不能仅凭依赖解析成功判定环境通过。
