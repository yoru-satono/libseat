# M1：快照采集、对账与修复

核对日期：2026-11-25；业务基线：`7a0db25`；M0 基线：`51df481`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。本文描述 M1 最新态采集子系统，不承担指标计算或任务调度；V1 已另由 M2 建模、M3 编排，CDC 不属于本版。

## 环境与入口

固定沿用 CPython 3.12.13、psycopg binary 3.3.9、PostgreSQL 17.12 镜像摘要以及原 `uv.lock`。不引入其他计算框架。Compose 定义见 [compose.m1.yml](../compose.m1.yml)。

| 项目 | 演示配置 |
| --- | --- |
| Compose 项目 | `libseat-data`，与 M0、原业务项目隔离；早期名称为 `libseat-data-m1` |
| 业务源 | `127.0.0.1:15433/libseat_demo`，768MiB，独立持久卷 |
| 分析库 | `127.0.0.1:15434/libseat_warehouse`，768MiB，独立持久卷 |
| 抽取身份 | `libseat_extract`，源端仅六表白名单列 SELECT |
| 运行身份 | `libseat_loader`，目标端 ODS/运行元数据写入与临时表权限 |
| 初始化身份 | 独立 source/target owner，仅初始化与专用测试使用 |
| API 验收 | 本机后端 18081，Mailpit SMTP 11025 / HTTP 18025；M1 入口只在隔离验收启动，完整 M3 演示也使用这些专用端口 |

从仓库根目录执行：

```powershell
# 首次生成本机凭据，启动两个库、幂等初始化、生成十万条模拟预约并全量同步。
./data-platform/scripts/m1-demo.ps1 up

# M1 独立入口无后台计划任务；完整 V1 调度由 M3 Airflow 管理。
# 手动增量 → 全量对账 → 有差异则新快照修复。
./data-platform/scripts/m1-demo.ps1 daily

# 停止容器，保留源数据、ODS、元数据和持久卷。
./data-platform/scripts/m1-demo.ps1 stop
```

`up` 在固定端口被占用时拒绝执行，不停止其他服务；再次启动已停止的演示环境会复用持久卷和原本机凭据。固定种子数据采用主键幂等插入，已有业务修改不会被种子覆盖。`up` 的全量同步是有意执行的采集批次。

本机凭据放在 `data-platform/.env.m1.local`，被 Git 忽略。Compose 显式指定该文件，不读取根目录 `.env`。不得把密码放在 CLI 参数或报告中；原始文件同样不能包含敏感字段。删除或更改凭据文件不会自动修改已有 PostgreSQL 卷的密码。

M1/M2/M3 的持久演示共享该专用源与分析库。原 `libseat-data-m1` 的已停止容器首次 up 时迁移到 `libseat-data`，保留原卷；相关脚本、绑定变量、拒绝条件及恢复边界以[M3 协议](m3-orchestration.md)为准。隔离验证仍使用本次唯一项目和卷，不能用持久配置文件替代测试配置。

在 `data-platform` 下单独使用 CLI：

```powershell
. ./scripts/m1-common.ps1
Import-M1Environment ./.env.m1.local
uv run --frozen python -m ingestion status
uv run --frozen python -m ingestion run --mode incremental
uv run --frozen python -m ingestion reconcile
# 上一条退出 3 表示发现数据差异；执行修复时重新读取源快照。
uv run --frozen python -m ingestion repair
uv run --frozen python -m ingestion prune
```

CLI 还有 `init`（仅初始化时需目标 owner 环境）和 `run --mode full`。退出码：0 成功、1 错误、2 并发占用、3 对账发现差异。日常 `daily` 会处理 3，但不吞掉连接或执行错误。

上述为命令执行结果；命令行语法错误也可能由 argparse 直接返回 2，应结合 stderr 区分，不能将任意退出码 2 都当作锁占用。

## 配置与接入其他开发源

必须明确设置 `M1_SOURCE_ID`，以及 `M1_SOURCE_HOST/PORT/DB/USER/PASSWORD`、`M1_TARGET_HOST/PORT/DB/USER/PASSWORD`。可用 `M1_ARCHIVE_ROOT` 指定原始归档根目录。配置缺失没有默认业务库回退；source_id 只能含字母、数字、下划线与连字符，最长 64 字符。

目标 `init` 额外读取 `M1_TARGET_ADMIN_USER/PASSWORD`。演示管理工具额外读取 `M1_SOURCE_ADMIN_USER/PASSWORD`，并强制限制到本机 15433 的 `libseat_demo`，不能用于重置其他开发库。采集引擎本身支持显式配置的其他源，但需要由该库管理员事先授予白名单列读取权限。

初始化后绑定 `source_id` 与源 host/port/db/user 的 SHA-256 指纹，不含密码。换来源身份必须使用独立分析库；不自动清空或改绑。它是逻辑连接身份检查，不能检测同一连接地址后被人为替换成另一个数据库实例。运行时另检查实际数据库身份，拒绝源与目标指向同一物理数据库。

目标迁移版本和 SQL 校验和写入 `meta.schema_migrations`，重复初始化不重建数据；未知版本或已变更的迁移 SQL直接拒绝。M0 `m0` schema 和原业务数据库不会被迁移。

## 数据结构与权限

源字段和业务类型沿用 [M0 字段白名单](architecture.md#源字段白名单)，代码在 `ingestion.contract.TABLES` 固定列出。枚举转为 text；date/time 保留业务本地值，timestamptz 按 UTC 传输。禁止 `SELECT *` 抽取与密码散列、姓名、邮箱、电话、QR token、邮件令牌、取消自由文本归档。

ODS 六表保留源主键和白名单字段，增加 `_source_id`、`_row_hash`、`_last_changed_run_id`、`_loaded_at`。无字段变化时这些变更元数据也不重写。ODS 不复制业务外键；增量模式的历史删除可能滞后到日级对账，不能把 ODS 当作业务事务数据库使用。

| 元数据表 | 用途 |
| --- | --- |
| `schema_migrations` / `source_binding` | 迁移版本与唯一源身份，运行身份不可改写 |
| `pipeline_runs` | 命令/模式、RUNNING/SUCCEEDED/FAILED/ABORTED、起止时间、源时间、快照、清单与错误 |
| `table_runs` | 各表抽取量、新增/修改/删除数量；对账命令中为差异数量 |
| `extract_watermarks` | 六表最近发布源截点与批次，预约增量使用其中 reservations 水位 |
| `reconciliation_differences` | 每条差异主键、MISSING_IN_ODS/ONLY_IN_ODS/FIELD_MISMATCH 及哈希 |
| `dirty_dates` | 最近变更批次影响的日期，供 M2 按批次消费；M1 不删除队列 |

M1 初始化只预留 `dim/dwd/dws/ads` schema；完整 V1 已由 M2 建立正式模型，M3 追加编排元数据及只读视图。`rt` 未创建，仅属可选实时规划。源抽取角色的只读设置以列级授权为实际边界，即使关闭 default_transaction_read_only，仍不能写表或读敏感列；源数据库 PUBLIC 的临时表权限也被演示初始化收回。

## 采集与发布协议

1. 在目标持有固定会话 advisory lock，保证采集/对账/修复/清理互斥。获取不到立即返回 2。新采集发现已无持锁工作者的 RUNNING，标为 ABORTED；`status` 可在运行时读取，不夺锁。
2. 创建 RUNNING 批次。源开启一个 `REPEATABLE READ READ ONLY` 事务，第一条读取记录源数据库事务时间和快照标识；六张表共享该快照。
3. 每表按主键排序，用服务端游标每次获取 1000 行。全量读取六表；增量仅 reservations 筛选 `[上次成功水位-48小时, 本次源时间]`，其余五表仍全量。无成功基线的首次增量拒绝运行，源时间倒退也拒绝。
4. 先完成六个原始文件，再在目标事务中 COPY 到临时表，验证主键、行数和类型往返后的内容哈希。同时重新计算 ODS 实际字段哈希，不能只信任存储的 `_row_hash`。
5. 根据差异生成脏日期。预约和候补保留新旧日期；维度/规则变更保守标记全部已有日期。全量删除源快照不存在的主键，增量预约不推测删除；其他小表全量删除缺失记录。
6. 在一个目标事务中提交六表变更、水位、脏日期、表级统计和成功状态。水位取源时间而非最大 updated_at；空结果也可以推进成功截点。

源快照保证内部一致，但增量水位不能捕获所有超过窗口的晚提交和回填。源 `updated_at` 的触发器使用事务时间，不能将它误解为提交顺序。需要跨多条查询读取一致 ODS 的消费者也应使用同一目标快照。

任一发布前异常均回滚 ODS 和水位；失败摘要与完成的文件清单单独留存。提交确认丢失时重新查询该 run_id：已成功则不改标 FAILED、不重复发布；若目标仍不可达，保持未知结果供下一次查询确认，不推测回滚。进程退出会释放会话锁，临时表随事务或连接清理。

## 对账、归档与保留期

`reconcile` 读取完整新源快照，在互斥锁下比较稳定 ODS 的主键与全部白名单字段，记录差异而不写 ODS/水位。它还检查存储哈希与实际字段不一致的损坏。`repair` 无条件重新读取完整源快照，不使用之前的差异清单直接打补丁。

归档目录为 `<归档根>/<source_id>/<run_id>/<表>.jsonl.gz`。每行固定字段排序、UTF-8、紧凑 JSON、末尾 LF；UUID 小写，date 为 ISO，time 固定微秒格式，时间点统一 UTC 带偏移。哈希覆盖规范化 JSON 行（包含 LF）；gzip 文件名头为空、mtime=0，行按主键排序，因此相同输入压缩文件也一致。清单含压缩 SHA-256、未压缩内容 SHA-256、字节数、行数、获取批次数、窗口、快照和契约版本。

文件先写 `.partial`，flush/fsync 完成后原子改名；普通异常删除本次未完成文件，硬中断残留由已 ABORTED 批次的保留期清理处理。文件系统与数据库不组成分布式事务，可能留下未发布原始文件，但不能留下半发布 ODS。

`prune` 只清理已结束超过七天、未清理且非 RUNNING 的批次。清理前解析绝对路径并验证在配置根目录内；仅逐个删除六表的已知文件/partial，不递归删除其他目录。数据库摘要继续保留，标记 `archive_purged_at`。原始文件不是完整 CDC 历史，也不保证七天后的文件级重放。

## 验收

从仓库根目录运行 `./data-platform/scripts/verify-m1.ps1`。它创建独立命名的源、分析库、Mailpit 和卷；使用小样进行故障检查，随后扩大到十万条/九十天；从源代码离线构建并临时启动后端，执行注册激活、预约取消及候补转换，再核对 ODS。最后只清理本次归属的进程、容器、网络和卷。

原始日志和敏感测试环境均位于被忽略的 `.artifacts/m1/verify/<运行编号>/`；不能提交。实际结果、失败和资源记录见 [M1 验收记录](m1-acceptance.md)。
