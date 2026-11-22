# M2 验收记录

核对日期：2026-11-22；业务基线：`7a0db25`；M1 基线：`7e3d612`。

状态：通过。以下均为 2026-11-22 本机实际运行，时间采用上海时区；最终两轮使用相同代码和独立环境。下一阶段为 M3 编排与分析服务。

## 环境与命令

Windows / PowerShell，沿用 M0/M1 独立环境：Python 3.12.13、uv 0.13.5、dbt-core 1.12.7、dbt-postgres 1.11.0、psycopg 3.3.9、pytest 9.2.0；`uv sync --frozen` 成功，未新增依赖。PostgreSQL 实测 17.12，镜像为：

```text
postgres:17-alpine@sha256:526f86d93c6ea08fd3f1fe5605650cacc781b2c6013169a0ad8f42c7d3d84f32
```

验收复用独立 Compose 配置，每库 768 MiB，源/分析端口分别为 15433/15434；dbt 两线程。命令从仓库根目录执行：

```powershell
./data-platform/scripts/verify-m0.ps1
./data-platform/scripts/verify-m2.ps1
./data-platform/scripts/verify-m2.ps1
./data-platform/scripts/verify-m1.ps1
./data-platform/scripts/m2-demo.ps1 up
./data-platform/scripts/m2-demo.ps1 dirty
./data-platform/scripts/m2-demo.ps1 stop
```

M0 回归在第一轮 M2 期间使用独立 15432 端口执行。M1 回归在两轮 M2 清理完成后执行。运行细节见 [操作协议](m2-modeling.md)。

## 两轮最终隔离验收

| 运行 ID | 结束时间 | pytest | 十万条全量建模 | 质量 |
| --- | --- | --- | --- | --- |
| `20261122-211831-542` | 21:22:35 | 47 passed / 16 skipped，232.89 秒 | 10.344 秒 | PASS |
| `20261122-212236-022` | 21:26:40 | 47 passed / 16 skipped，233.31 秒 | 9.797 秒 | PASS |

47 项为 35 项独立检查与 12 项 M2 集成测试；单项集成测试内部包含多次真实建模。16 项跳过均为另有独立环境入口的 M1 集成测试，已在后述 M1 回归执行。每个正常 dbt 构建实际完成 15 个模型、12 个数据测试；重叠用例产生预期 WARN，不视为严重错误。

两轮规模构建 ID 分别为 `8c2ef71c-09ea-435e-a060-90d18e857d8d`、`f9035d57-40a6-4f03-a28a-c1af4945fdae`。固定模拟源包含 100,022 个预约段、90 个业务日期；各轮重新生成，不复用上一轮目标卷。

每轮全部通过的黄金快照：normal、cancelled、no_show、early_checkin、early_checkout、one_renewal、two_renewals、cancel_future_renewal、waitlist_expired、waitlist_converted、unresolved、boundary_start、boundary_middle、boundary_end、mixed_attendance、late_checkin、second_precision、mixed_waitlists。均装载 M0 手工输入，运行同一生产 SQL，直接核对五个指标、分子分母和上下文数量。没有 Python 指标计算器。

其他实测覆盖：

- 原四种异常及缺失签到、缺失用户：定位质量代码并拒绝整批；旧正式结果、元数据及脏日期保留。重复主键只注入私有输入，不移除 ODS 约束。
- 重叠链合并为 5400 秒并记录 WARN；相邻区间不报警。跨小时小数秒按累计取整差分配，总秒数精确一致；零事实计数零、比例 null；1/3 和 2/3 按八位小数输出。
- 同输入重复构建业务字段一致。无源字段变化时仅推进截点 10:30→10:45，dirty 将用时从 1800 秒推进至 2700 秒。
- 模型 SQL 错误、发布事务提交前故障：外部读者继续看到全部旧正式表，事务回滚，脏日期不确认。首次非 all 构建拒绝。
- M1/M2 共用锁，竞争退出码 2；未选日期与变更版本脏日期不误删；孤立 RUNNING 恢复为 ABORTED；模拟提交确认丢失按成功批次核实，未重复发布；正常结束私有 schema 为零。
- 七日补算仅改选定事实/汇总分区，其他日期含批次元数据不变；历史完成时间减少两分钟后汇总精确减少 120 秒；源删除后旧日期清零；座位维度变化标记全部日期并重算；M1 init 识别版本 2，M2 init 幂等。
- 建模身份不能写 ODS 或采集水位；日快照按源观察日期保存，之后同日不覆盖。

两轮结束均按项目标签核对后删除本轮容器、网络和卷，无残留。日志、manifest、run_results 位于被忽略的 `.artifacts/m2/verify/<运行 ID>/`；临时数据库元数据随验收卷清理。

## 回归

| 项目 | 运行 ID | 实际结果 |
| --- | --- | --- |
| M0 | `20261122-211905-376` | 35 passed / 28 skipped；dbt debug、1 模型和 5 测试、18 快照输入计数回读通过 |
| M1 | `20261122-212646-008` | 51 passed / 12 skipped；10 万条采集与完整对账通过；真实 API 链路通过 |

M0 的 28 项跳过是 16 项 M1 和 12 项 M2 环境集成检查，已分别在其专用入口执行。M1 的 12 项跳过为上述两轮执行的 M2 集成测试。

M1 实际临时打包启动后端与 Mailpit，按合法未来业务日期 2026-11-23 完成注册、邮件激活、登录、预约创建/取消、候补转换和 ODS 对账。Maven 采用 `-DskipTests package`，未将打包视为 Java 全测试通过。M0/M1 临时资源及后端进程已清理。

## 持久演示库交付

只启动原 `libseat-data-m1` 的 warehouse；源保持停止，不重新采集。版本 1 迁移 SHA 不变：`a3fc241b4522558e36c1d39bccff356ed55460418d72096d92d39f703084f7dc`；追加版本 2：`af6d2a3a3696c0688b6744b3b67928e92d7525be444067d668ffe8a8abfa46f7`。

输入批次为 `bac00a85-27e1-41f6-bd5e-c360cc7674e8`，默认 as_of 为 `2026-11-22T11:34:00.375531+00:00`（上海 19:34）。全量构建 `cf60b696-143b-41f6-bd37-164f19230e94` 用时 9.375 秒，90 日、PASS；随后 dirty 构建 `9b151287-9ddb-4b08-9a32-960ecbc6f835` 用时 7.063 秒，1 日、PASS。该日仍有已签到状态，按时间推进策略选中，非遗漏脏日期。

| 正式关系 | 行数 |
| --- | --- |
| dim.date / library / seat / user_profile / library_rules | 90 / 3 / 218 / 1018 / 3 |
| dwd.reservation_segment / usage_session / waitlist | 100022 / 100018 / 8 |
| dws.library_day / library_hour | 270 / 6480 |
| ads.library_dashboard | 270 |
| seat_daily_snapshot / library_rule_daily_snapshot | 218 / 3 |

源观察日快照为 2026-11-22，不伪造 90 日历史快照。发布日期 90、待处理日期 0、私有 schema 0。根会话、小时和 ADS 使用秒数均为 **216,052,770**。结果已重启只读回查，明细行数与 ODS 相等。检查摘要存于被忽略的 `.artifacts/m2/demo-result.json`。

验证后两个演示容器均 Exited(0)，`libseat-data-m1_source_data` 和 `libseat-data-m1_warehouse_data` 保留供 M3 使用。

## 资源观察与失败记录

| 采样点 | 源内存 / CPU | 分析内存 / CPU |
| --- | --- | --- |
| 最终 M2 第一轮结束 | 74.31 MiB / 2.58% | 297.5 MiB / 2.27% |
| 最终 M2 第二轮结束 | 73.99 MiB / 2.34% | 182.3 MiB / 2.41% |
| M1 回归结束 | 90.08 MiB / 2.40% | 84.56 MiB / 3.01% |
| 持久库重启回查后 | 源未启动 | 69.53 MiB / 2.77% |

以上为 `docker stats --no-stream` 单点采样，不是峰值或持续吞吐；两库各上限 768 MiB，Mailpit 回归采样 26.27 MiB / 128 MiB。规模构建耗时包括私有输入复制、dbt 测试、事务发布及清理，不包含生成和 M1 采集，不是生产 SLA。

最初运行 `20261122-211121-178` 因 year/hour SQL 别名语法失败，未发布；已改为明确别名。修复后中间运行 `20261122-211230-591` 为 45 passed / 16 skipped，随后补充两项必填/引用检查及时间推进、舍入断言，最终执行以上两轮 47 项验收。原失败日志保留，资源已清理。

持久发布后的首次临时回查命令没有在调用作用域导入 PowerShell 辅助函数，命令报错；全量和 dirty 发布已成功，finally 正常停止数据库。显式导入辅助函数后重启，只读检查全部通过并再次停止；未改写或重发模型。

故障用例为可控 SQL/提交前注入、模拟断连确认和孤立任务恢复，不代表已经验证任意主机断电或网络灾难。未新增或执行 M3 调度、分析 API/页面、实时组件，也未运行无关前端/后端全量测试。`as_of` 和每日维度快照仍受 [指标契约](metrics.md) 所述历史能力限制。
