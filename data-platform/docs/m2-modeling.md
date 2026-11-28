# M2：离线模型、质量检查与原子发布

核对日期：2026-11-28；业务基线：`7a0db25`；M1 基线：`7e3d612`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。指标沿用[V1 契约](metrics.md)，输入来自 M1 ODS。M2 独立入口不启动业务源、后端或 Airflow；完整 V1 已由 M3 调用本模块，未引入实时组件。

## 运行入口

M1 持久演示环境已初始化后，在仓库根目录执行：

```powershell
./data-platform/scripts/m2-demo.ps1 up
./data-platform/scripts/m2-demo.ps1 dirty
./data-platform/scripts/m2-demo.ps1 stop
```

`up` 只启动 `libseat-data` 的 warehouse 服务，应用版本 2 迁移并全量建模；源库不启动。`dirty` 处理脏日期和需要推进使用时间的日期；`stop` 只停止 warehouse，保留 M1 数据卷和正式分析结果。旧项目卷按[M3 命名迁移协议](m3-orchestration.md)原地复用，不重新初始化。

脚本显式读取本机 `.env.m1.local` 的分析库地址、source_id 与初始化身份，以及被忽略的 `.env.m2.local`。后者首次随机生成 `M2_TARGET_USER/PASSWORD` 和 `M2_ARTIFACT_ROOT`。不读取根目录 `.env`，不复用采集角色写模型，不在参数中传密码。

在 `data-platform` 内独立执行：

```powershell
. ./scripts/m2-common.ps1
Import-M1Environment ./.env.m1.local
Import-M2Environment ./.env.m2.local
uv run --frozen python -m modeling init
uv run --frozen python -m modeling build --all
uv run --frozen python -m modeling build --dirty
uv run --frozen python -m modeling build --from 2026-08-22 --to 2026-08-28
uv run --frozen python -m modeling status
```

首次必须 `--all`；之后不指定范围默认为 `--dirty`。日期范围包含两端，必须同时提供 from/to，开始不晚于结束。可用 `--as-of 2026-11-19T18:00:00+08:00` 指定带时区截点，默认取输入 M1 成功批次的 source_time，不在 SQL 里用系统当天替代业务日期。

M3 增加的 `build --business-date YYYY-MM-DD` 将指定日与脏日期、时间推进日期在同一批次发布，与 `--all` / `--dirty` / `--from` 互斥；首次仍需全量建模基线。`--expected-input-run-id UUID` 在取得锁后核对已对账的输入批次，不符则拒绝建模。M3 还在调用 Runner 前登记模型尝试 ID，以恢复成功提交后的进程退出；普通 M2 CLI 不应绕过协调器独立重复发布。完整流程见[M3 协议](m3-orchestration.md)。

退出码为 0 成功（可包含告警）、1 执行错误、2 互斥锁占用、3 数据质量拒绝。`as_of` 仅裁剪使用区间，不能把 ODS 最新状态恢复成过去状态。

命令行语法错误由 argparse 在进入上述执行流程前处理，可能同样返回 2；应读取错误摘要，不能仅凭 2 判断并发占用。

## 模型与稳定查询接口

独立 dbt 项目位于 `warehouse/`，保留原 M0 `dbt/` 项目。全部 dbt 关系都写入本次 `m2_work_<UUID>` schema，不直接覆盖正式表。

| 正式关系 | 粒度与用途 |
| --- | --- |
| `dim.date` | 一个业务日期，支持明确补算范围 |
| `dim.library` / `dim.seat` / `dim.user_profile` | 当前属性；用户只含 ID、院系、角色与状态 |
| `dim.library_rules` | 每馆有效整条规则，馆级优先，缺失回退全局 |
| `dim.seat_daily_snapshot` / `dim.library_rule_daily_snapshot` | 源采集日期的首个成功整体观察 |
| `dwd.reservation_segment` | 一个预约段，保留父/根、原始状态时间、当前维度和裁剪后区间 |
| `dwd.usage_session` | 一个根预约，保留并集区间、总微秒、整数秒与根状态 |
| `dwd.waitlist` | 一个候补，保留当前状态、终态与待定标记 |
| `dws.library_day` | 馆、业务日期、楼层、区域的计数与使用秒数 |
| `dws.library_hour` | 上述粒度加 0–23 小时，含零值网格 |
| `ads.library_dashboard` | 馆、日期的五个指标及分子分母、待定数量 |

当前 DIM 不承担历史归属还原；历史事实按当前座位属性分组。M1 对维度变化保守标记全部日期，调用 dirty 即可统一重算。显式只补算部分日期时，其余日期保留原结果与批次，不暗示它们已经按新维度重算。

事实、汇总与 ADS 保留 `_model_run_id/_input_run_id/_as_of/_generated_at`。当前 DIM 业务字段未变时不重写元数据。零事实时，ADS 对目标日期和当前图书馆提供计数/时长零值，比例分母零时为 null；没有座位的馆不产生虚构区域记录。

根数、签到/爽约及候补口径见 M0。ADS 额外明确列出 `checkin_numerator/denominator`、`no_show_numerator/denominator`、`waitlist_numerator/denominator`；比例 `numeric(18,8)`，分钟 `numeric(30,8)`，展示层再转换百分比和两位小数。精确核对使用整数秒，分钟误差界为 `1e-8`。

## 区间、时间与小时分配

SQL 使用上海时区解释 date+time，动作 timestamptz 保留时间点。有效起点为预订开始与签到时间的较晚者，终点为原结束、completed_at（如有）、as_of 的较早者；非已签到状态不产生区间，空/负裁剪长度为零。

同链区间用 PostgreSQL `range_agg` 求并集，合并后的有序非重叠区间保存为 tstzmultirange。相邻区间不报警，正长度重叠保存 WARN。先汇总同根的精确微秒，再取整秒，不能逐段取整。

小时桶按同根每小时的精确微秒累计分配：

```text
hour_seconds[h] = floor(cumulative_microseconds[h] / 1000000)
                - floor(cumulative_microseconds[h-1] / 1000000)
```

例如 10:59:59.2–11:00:00.2 总共一秒，10 点桶分到零秒、11 点桶分到一秒。这样小时总和与根链/日总和严格相等；这是小数秒的确定性分配，不是传感器级物理占用计量。

日快照日期取 M1 source_time 的上海日期，而不是预约目标日期或用户传入的 as_of。`meta.dimension_snapshot_days` 记录该日首个成功批次，整批保存座位和规则，之后同日不覆盖或补加零散对象；保留 observed_at，不能解释为当天 00:00 状态。无采集观察的日期不补造快照。

## 发布协议与质量门槛

M2 全程持有与 M1 相同的会话 advisory lock。M1 并发发布返回 2；现行 M3 按“采集 → 完整对账/修复 → 建模 → 确认”编排，并核对输入批次交接。status 只读取元数据。

1. 核验 source_id，读取六个一致、指向 SUCCEEDED 的 M1 水位；捕获输入批次、源时间、截点、日期和脏日期版本。
2. 用同一目标数据库事务复制六表到私有输入表，不复制约束，保留原 ODS 不变。基础主键/引用检查在递归链计算前通过 dbt 依赖与测试阻断后续节点。
3. dbt 构建模型并验证，质量明细另存元数据。全部通过后，在单个事务更新当前 DIM、本次日期的 DWD/DWS/ADS、发布索引和成功状态。
4. 同一事务只确认本次日期且版本仍匹配的脏日期；其他日期不删除。失败不改正式表、不确认脏日期，上一成功结果继续可查询。
5. 提交确认丢失时按构建 ID 查询是否已成功，禁止误标失败或再次发布。孤立 RUNNING 下一次标 ABORTED，仅清理已登记、名称匹配且由建模身份拥有的私有 schema。

all 取源事实、待处理及已有发布日期的并集，包含源事实已删除的旧日期。dirty 取脏日期，再加 CHECKED_IN/IN_USE 所属日期以及上次截点未覆盖完整业务日的日期，避免只看字段变化而漏算时间推进。range 不改写其他事实/汇总日期。多条 SQL 读取者应使用同一读取事务获得一致发布观察。

严重问题包括重复/空主键、关键必填缺失、未知状态、关联缺失、预订时段无效、必要签到/完成时间缺失、完成早于签到、缺失父/根、成环及链内身份/日期不一致、规则作用域重复或无有效规则。基础检查覆盖全部复制输入。不得用当前账号状态或开放规则追溯性否定历史预约。

重叠使用区间仅告警并合并。合法提前签到、尚未开始的续约、开始前签退及 as_of 导致的零长度不会作为错误。表间校验覆盖段→根→日→小时→ADS，避免事实直接多对多连接造成乘法计数。

## 元数据、权限与兼容

新增 `meta.model_runs/model_run_dates/model_quality_issues/model_partitions/dimension_snapshot_days`。构建状态为 RUNNING/SUCCEEDED/REJECTED/FAILED/ABORTED，质量结果为 PASS/WARN；问题记录规则、严重程度、实体/主键、日期与必要说明。脏日期捕获版本和发布版本均可追溯。

版本 1 SQL 和哈希保持不变，版本 2 追加建模表与权限。M1 初始化识别合法版本 2，但不自动构建模型或重置旧数据。M2 init 只访问分析库，需要目标 owner；运行使用独立 `libseat_transform`，能创建私有 schema、读取 ODS 和发布模型，不能写 ODS 或采集水位。

运行时只需 `M1_SOURCE_ID`、`M1_TARGET_HOST/PORT/DB`、`M2_TARGET_USER/PASSWORD`，不需要业务源连接。init 额外使用 `M1_TARGET_ADMIN_USER/PASSWORD`。`M2_ARTIFACT_ROOT` 默认为 `.artifacts/modeling`；dbt 编译 SQL、manifest、run_results 和日志按构建 ID 隔离，均被 Git 忽略。私有 schema 正常结束即清理，数据库保存运行与质量摘要。

## 验收

`./data-platform/scripts/verify-m2.ps1` 创建专用环境。M0 的 18 个快照分别装载测试 ODS、使用各自固定截点跑同一生产 SQL，并直接与人工预期比较，不实现 Python 指标计算器。重复主键只注入无约束的私有输入表，不移除正式 ODS 主键。

其余检查包括原始四种异常、重叠告警、相邻区间、跨小时微秒、零事实、重复计算、失败回滚、版本确认、锁、孤立任务、七日补算、历史修正/删除/维度变化和十万条数据。结果、日志及 dbt 产物保存在被忽略的 `.artifacts/m2/verify/<运行编号>/`；运行后核对实际状态和清理结果。M0/M1 回归使用各自验证入口。
