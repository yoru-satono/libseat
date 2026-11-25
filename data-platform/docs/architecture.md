# V1 数据架构与环境边界

核对日期：2026-11-25；业务基线：`7a0db25`；M3 交付基线：`ed36554`；交付命名基线：`f1c9a62`。M0–M3 均已实现，构成 V1。本文维护当前架构、字段白名单和环境边界；阶段操作分别见 [M1](m1-ingestion.md)、[M2](m2-modeling.md)、[M3](m3-orchestration.md)，完整交付见 [V1 说明](../../docs/guides/v1-delivery.md)。

## 主线架构

```mermaid
flowchart LR
    U[Vue 预约业务端] --> S[Spring Boot 业务 API]
    S --> B[专用演示业务 PostgreSQL]
    B -->|M1 Python 白名单只读抽取| O[独立分析库 ODS]
    O -->|M2 dbt| D[DIM / DWD / DWS / ADS]
    A[M3 Airflow] --> O
    A --> D
    D --> API[M3 Spring Boot 分析只读接口]
    API --> UI[Vue 运营分析页]
    X[M0 固定脱敏样例] --> P[M0 Python 装载]
    P --> M[临时 PostgreSQL m0]
    M --> DBT[M0 dbt 单模型]
    DBT --> V[M0 Python 回读]
```

M1 每批使用同一源快照，预约增量回看 48 小时，其余五表全量；完整对账发现窗口外历史改写和删除后，重新取快照修复。M2 用 15 个模型构建维度、预约段、续约链会话、候补及汇总，12 项 dbt 测试通过后原子发布。M3 串行编排抽取、对账/修复、建模和结果确认，每天上海 03:30 处理前一业务日及相关历史日期，也支持显式补算。分析 API 采用独立只读身份，不回退业务库计算。

M0 是独立验证支路：不连接业务源、不启动原 Compose，只使用一个内存文件系统 PostgreSQL 容器。其 dbt 模型输出 `case_id, reservation_segment_count, root_reservation_count, waitlist_count`，避免预约与候补直接连接造成乘法计数；五个业务指标的正式 SQL 在 M2。

## 已实现 schema 分工

| Schema | 阶段 | 责任 |
| --- | --- | --- |
| `m0` | M0 | 仅样例输入与兼容性模型，随容器退出丢弃 |
| `ods` | M1 | 源表必要字段最新态、来源/批次，非完整变更历史 |
| `meta` | M1–M3 | 运行批次、水位、对账、脏日期、模型发布及编排恢复记录 |
| `dim` | M2 | 日期、馆、座位当前维度，开始采集后的日快照 |
| `dwd` | M2 | 预约段、根链会话、候补明细和质量状态 |
| `dws` | M2 | 馆日与馆小时汇总，保留分子分母 |
| `ads` | M2/M3 | 面向运营分析的可发布批次结果 |

当前属性用于 V1 的历史记录分组，不能据此宣称发生时的院系、开放规则或座位状态。每日快照也不能还原日内任意时刻。

可选设想：原 M4/M5 规划的 Debezium → Kafka → Flink → 分析库 `rt` 与恢复实验均未实现，不属于 V1 主架构或待交付清单。若未来明确启动，需另做兼容性、资源和数据一致性验收；当前不创建 `rt` schema。

## 源字段白名单

以下为当前 M1 源字段白名单，采集角色仅有对应列级 SELECT 权限；不使用 `SELECT *`。源结构见 [01_schema.sql](../../backend/sql/init/01_schema.sql)。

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
  compose.m0.yml                            M0 临时验证数据库
  compose.m1.yml                            持久演示源、分析库及 Mailpit
  compose.m3.yml / airflow/                 Airflow 元库、DAG 和独立镜像
  README.md                                一键入口和阶段边界
  docs/                                    指标、架构、实际验收
  fixtures/                                提交的固定 JSON 和黄金预期
  m0/                                      样例生成、质量检查、连接与回读
  dbt/                                     仅 M0 单模型及环境变量 profile
  ingestion/                               六表采集、归档、对账与修复
  modeling/ / warehouse/                   模型控制、SQL、质量测试与原子发布
  orchestration/                           编排元数据、客户端、恢复及演示身份
  scripts/                                 各阶段演示与隔离验证入口
  tests/                                   契约、故障恢复与专用集成场景
  .artifacts/ / .venv/                      本机产物，不提交
```

M0–M3 使用独立 Python 环境；Airflow 与数据工具解释器分别隔离。分析服务和管理页面位于原 `backend/`、`frontend/`，默认关闭分析连接；原业务 API 测试仍使用 `test/` 自己的环境。没有 Flink 工程或实时运行组件。持久演示项目展示为 `libseat-data` / `libseat-airflow`，文件与脚本中的阶段编号保留作历史入口；旧卷复用与命名迁移见 M3 说明。

## 环境版本与隔离

完整 V1 使用 PostgreSQL 17.12、数据 Python 3.12.13、dbt Core 1.12.7 / postgres 1.11.0，以及固定摘要的 Airflow 3.4.0（镜像 Python 3.12.16）。源/分析库为 15433/15434，Airflow 为 18080，专用后端/前端为 18081/15173。V1 两套持久 Compose 项目（M1/M3）和卷的归属、各角色权限及内存上限以 [M3 说明](m3-orchestration.md)为准，镜像摘要和实测资源见 [M3 验收](m3-acceptance.md)。

以下保留 M0 临时验证环境的固定配置，不能用于描述整个 V1 的资源需求：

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

原验收机器约 15.8GiB 物理内存，Docker 引擎内存约 7.66GiB。M0 不需要启动原业务应用；V1 的资源观察见 M3 验收，不把 M0 预算当作全平台需求。若启动可选实时扩展，需重新评估资源。

M0 profile 通过环境变量读取密码，dbt 使用统计上报关闭。配置依据 [dbt PostgreSQL 文档](https://docs.getdbt.com/docs/local/connect-data-platform/postgres-setup)；驱动安装方式依据 [psycopg 文档](https://www.psycopg.org/psycopg3/docs/basic/install.html)。真实兼容结果以验收记录为准，不能仅凭依赖解析成功判定环境通过。
