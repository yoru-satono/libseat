# LibSeat V1 交付与演示

核对日期：2026-11-25；业务基线：`7a0db25`；M3 交付基线：`ed36554`。

## 交付范围

LibSeat 定位为**图书馆预约业务与离线运营分析平台**。V1 已完成 M0–M3，功能冻结；原 M4/M5 实时链路及其恢复实验仅为可选扩展，尚未实施，不属于当前待交付任务。

业务端覆盖预约、签到、签退、续约、候补及账号管理；数据端从独立演示业务源读取六张白名单表，经 Python 采集、PostgreSQL ODS、dbt 分层模型、Airflow 编排，向管理员提供只读分析接口和运营分析页。已具备全量/增量、原始归档、对账修复、原子发布、失败重试与日期补算能力。

五项指标为根预约数、签到率、爽约率、系统记录使用分钟数、候补记录转化率。完整公式、分子分母、续约链与截点规则只在[指标契约](../../data-platform/docs/metrics.md)维护；架构和源字段白名单见[数据架构](../../data-platform/docs/architecture.md)。

## 环境与启动

本地演示使用 Windows PowerShell 7、Docker Desktop Linux 引擎、uv、Java 25 / Maven、Node.js（至少 22.12）和 pnpm 11.16.0。数据工具由 uv 使用独立 Python 3.12.13 和冻结的 uv.lock；Airflow 使用固定镜像中的 Python 3.12.16，不与业务测试环境混用。精确版本与镜像摘要见 [M3 验收](../../data-platform/docs/m3-acceptance.md)。

先按[业务首次启动指南](getting-started.md)准备本机工具，并在 `frontend` 执行 `pnpm install --frozen-lockfile`、在 `data-platform` 执行 `uv sync --frozen`。后端启动脚本使用 Maven 离线缓存构建，因此需要事先完成 Maven 依赖准备。旧验收机器约 15.8 GiB 内存、Docker 约 7.66 GiB；这是实测环境，不能据此保证任意机器性能。启动前关闭不需要的演示或测试环境。

从仓库根目录执行，等命令成功退出后再开始演示：

```powershell
./data-platform/scripts/m3-demo.ps1 up
```

此入口会构建并启动专用服务，完成一次全量采集、对账和模型发布；首次构建和任务运行不计入五分钟讲解。已有演示库不重新灌种子；没有演示库时初始化固定模拟数据。启动失败先检查忽略目录中的日志，不通过删除数据卷排错。

| 服务 | 本地入口 |
| --- | --- |
| 运营分析 | `http://localhost:15173/admin/analytics` |
| 专用业务 API | `http://localhost:18081/api/v1` |
| Airflow | `http://localhost:18080` |
| Mailpit | `http://localhost:18025` |
| 演示源 / 分析 PostgreSQL | `127.0.0.1:15433` / `127.0.0.1:15434` |

这些服务与根目录 Compose 的业务开发环境分开；端口占用时拒绝启动，不自动换端口。分析功能在普通业务配置下默认关闭。编排计划为上海时间每日 03:30，停机期间不会自动补齐所有历史日期，需显式补算。

演示管理员使用被忽略的 `data-platform/.env.m3.local` 中 `M3_DEMO_ADMIN_USER` / `M3_DEMO_ADMIN_PASSWORD`；Airflow 用户为 `admin`，密码为该文件的 `M3_AIRFLOW_PASSWORD`。在本机编辑器内查看并登录，不把文件、密码、令牌复制进演示文档或截图。初始化还使用 `.env.m1.local` / `.env.m2.local`，脚本不读取根目录 `.env`。账号通过真实注册、激活和授予管理员权限准备，不使用公开固定演示密码。

## 五分钟演示流程

1. **约 1 分钟：业务与链路。** 说明预约系统产生业务事实，分析库承担查询；在页面打开逐日发布记录，从实际已发布、有数据的日期中选择连续七天。页面默认最近七天，固定历史样例可能不在默认范围内，不能把未发布日期当作零。
2. **约 1 分钟：指标。** 查看五项指标及分子分母，切换馆、楼层和区域，演示日趋势切换和小时热力图。强调根预约不重复计算续约、使用分钟来自记录区间、空分母显示暂无可判定数据。
3. **约 1 分钟：任务。** 在 Airflow 打开 `libseat_offline_daily` 最新成功运行，展示 extract → reconcile → model → finish 四阶段，解释发现历史差异时重新取源快照修复；失败时不会发布半批结果。
4. **约 1–2 分钟：补算与核对。** 将下方日期替换为刚才选定范围内的一天，运行后刷新页面，核对该日期的新模型批次、截点和质量状态。命令耗时随机器变化，讲解可先触发再说明设计，不将五分钟作为性能承诺。

```powershell
# 示例日期仅用于展示语法；演示前换成实际已发布日期。
./data-platform/scripts/m3-run.ps1 -Date 2026-11-19 -Wait
./data-platform/scripts/m3-demo.ps1 status
```

范围补算使用 `m3-run.ps1 -From YYYY-MM-DD -To YYYY-MM-DD -Wait`。日报还会处理相关历史脏日期；跨日结果各有自己的源批次和截点，不应表述为统一历史快照。任务协议、接口参数和失败恢复细节见 [M3 操作说明](../../data-platform/docs/m3-orchestration.md)。

失败恢复展示引用已有验收报告中的发布前回滚、成功提交后进程退出恢复和页面保留旧结果证据；不在持久库注入破坏性故障。需要演示错误提示时仅在浏览器拦截查询响应，并明确标注这是页面行为模拟。

演示结束：

```powershell
./data-platform/scripts/m3-demo.ps1 stop
```

停止保留源、分析结果、Airflow 元数据库及日志四个持久卷。不要执行卷删除或 ResetDemo 作为普通退出步骤；再次演示仍用 `up`。本地证据、日志和截图放在被忽略的 `data-platform/.artifacts/`，不提交到 Git。

## 验收证据与限制

2026-11-22 的阶段验收记录保持原样：[M0](../../data-platform/docs/m0-acceptance.md)、[M1](../../data-platform/docs/m1-acceptance.md)、[M2](../../data-platform/docs/m2-acceptance.md)、[M3](../../data-platform/docs/m3-acceptance.md)。M3 最后两轮隔离环境各 7 项集成和 4 项浏览器检查通过，且当时完成 M0–M2 回归；这是历史结果。

当前版使用合成数据验证链路和可靠性，不代表真实用户规模或生产 SLA。`as_of` 裁剪计算时间，不承诺还原源表过去状态；维度采用当前归属和开始采集后的日快照。分析分钟数不等于物理占座时长，热力图不代表座位利用率。

业务已知问题（更新空名称、并发待审申请去重等）和生产部署限制仍见[已知问题](../reference/known-issues.md)。本版交付用于本地演示与能力展示，不宣称生产就绪，也未新增实时、湖仓或机器学习组件。

### 2026-11-25 收尾复核

本轮采用文档收敛与持久演示复核，结果通过。未重跑 M0–M3 全套隔离验收、无关业务全量测试、生产部署或破坏性恢复实验；这些项目不沿用历史数量计入本轮结果。未修改 API、数据库结构、依赖或产品代码。

| 本轮实际检查 | 命令或操作 | 结果 |
| --- | --- | --- |
| 确定性和异常样例 | `uv run --frozen python -m m0 generate --check`、`python -m m0 validate`（均在 uv 环境） | 18 正常快照一致，4 异常明确拒绝 |
| 数据平台非集成测试 | 在 `data-platform` 执行 `uv run --frozen pytest -q` | 40 passed，35 专用集成项按计划 skipped |
| 前端单元、类型和生产构建 | 在 `frontend` 执行 `pnpm exec vitest run`、`pnpm build` | 9 文件 / 93 项通过，类型检查与构建通过 |
| 后端分析控制器和服务 | 在 `backend` 执行 `mvn -o -q "-Dtest=AnalyticsControllerTest,AnalyticsServiceTest" test` | 4 + 3 项通过，无失败或跳过 |
| 持久环境全链路 | `m3-demo.ps1 up` | 四阶段成功，15 模型 + 12 dbt 测试通过 |
| 日期补算 | `m3-run.ps1 -Date 2026-08-22 -Wait` | 四阶段成功，15 模型 + 12 dbt 测试通过 |
| 数据与真实接口 | 重新登录管理员，核对 2026-08-22 至 08-28 | 根预约 7,777，使用 19,998,000 秒；数据库、接口汇总、每日与小时相等 |
| 浏览器复核 | 本地 Playwright，1440 / 390 宽度 | 五指标、馆/楼层/区域筛选、趋势、168 热力单元、发布批次通过；无整页横向溢出或页面运行错误；模拟查询失败保留旧结果 |
| 文档 | 核对 5 份变更文档的相对路径 | 75 个本地链接存在，差异空白检查通过 |

全量运行 `manual__libseat_289ec015cfcb44e8b0541ca796350fb9` 对应模型 `5c9307c0-537a-49af-9ae3-98a8165712af`；补算运行 `manual__libseat_f2c4094d432e43dbbfc640ab7c3e9769` 对应模型 `e0f7044a-2803-4bc6-a8b3-66febae628a7`。两次均核对 extract/reconcile/model/finish 真实成功，质量为 PASS，最终待处理日期和私有工作 schema 均为零。

最终 ODS/DWD 仍为 100,022 段、100,018 个根会话，发布日期 93 个。较旧验收的 92 日增加一天，是恢复调度后成功处理 2026-11-24 空日报的结果，不代表新增真实业务记录。筛选到 M1 Library 0 / 1 楼 / 安静区后，该七日根预约为 3,892，页面与真实响应一致。

开始时 Docker Desktop 未启动，启动后链路正常。首轮临时浏览器脚本对包装标签使用精确文本匹配，未找到筛选框而超时；改用表单控件定位后两个尺寸全部通过，未改变产品代码。截图已人工复查；本轮不重复测量资源峰值或吞吐。

最终使用 `m3-demo.ps1 stop`，7 个专用容器全部正常退出，前后端进程已停止、专用端口已释放；源、分析、Airflow 元库和日志四个卷保留。运行摘要、临时复核脚本、dbt 产物和截图位于忽略目录 `data-platform/.artifacts/v1-closeout-20261125/` 及原 M3 产物目录，凭据与令牌未纳入版本管理。
