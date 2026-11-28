# LibSeat V1 交付与演示

核对日期：2026-11-28；业务基线：`7a0db25`；M3 交付基线：`ed36554`；交付命名基线：`f1c9a62`。

本文说明现有离线运营分析的功能、启动、演示与验证方式。指标、采集、建模及编排协议见[数据平台入口](../../data-platform/README.md)。

## 交付范围

LibSeat 定位为**图书馆预约业务与离线运营分析平台**。现有数据链路包含样例验证、采集、建模和任务编排四部分。

业务端覆盖预约、签到、签退、续约、候补及账号管理；数据端从独立演示业务源读取六张白名单表，经 Python 采集、PostgreSQL ODS、dbt 分层模型、Airflow 编排，向管理员提供只读分析接口和运营分析页。已具备全量/增量、原始归档、对账修复、原子发布、失败重试与日期补算能力。

五项指标为根预约数、签到率、爽约率、系统记录使用分钟数、候补记录转化率。完整公式、分子分母、续约链与截点规则只在[指标契约](../../data-platform/docs/metrics.md)维护；架构和源字段白名单见[数据架构](../../data-platform/docs/architecture.md)。

## 环境与启动

本地演示使用 Windows PowerShell 7、Docker Desktop Linux 引擎、uv、Java 25 / Maven、Node.js（至少 22.12）和 pnpm 11.16.0。数据工具由 uv 使用独立 Python 3.12.13 和冻结的 uv.lock；Airflow 使用固定镜像中的 Python 3.12.16，不与业务测试环境混用。固定依赖见 [uv.lock](../../data-platform/uv.lock)，Airflow 镜像摘要见 [Dockerfile](../../data-platform/airflow/Dockerfile)，容器配置见[编排说明](../../data-platform/docs/m3-orchestration.md#环境身份与依赖)。

先按[业务首次启动指南](getting-started.md)准备本机工具，并在 `frontend` 执行 `pnpm install --frozen-lockfile`、在 `data-platform` 执行 `uv sync --frozen`。后端启动脚本使用 Maven 离线缓存构建，因此需要事先完成 Maven 依赖准备。各组件有独立内存限制，启动前核对当前机器的可用资源。启动前关闭不需要的演示或测试环境。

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

Docker Desktop 中正式显示为 `libseat-data` 与 `libseat-airflow` 两组，Airflow 镜像为 `libseat-airflow:3.4.0`；`-1` 是 Compose 的正常实例序号。旧安装停止后直接 up，会在核对归属后重建容器并继续使用原四个卷，物理卷的历史名字保留以避免搬动数据。若发现新旧卷冲突、缺失或归属异常，脚本停止并要求先排查。迁移与安全边界见 [M3 操作说明](../../data-platform/docs/m3-orchestration.md)。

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

发布前回滚、提交后进程退出恢复及故障注入使用独立验证环境，入口见下节。需要在持久演示中展示错误提示时，仅在浏览器拦截查询响应，并明确标注这是页面行为模拟。

演示结束：

```powershell
./data-platform/scripts/m3-demo.ps1 stop
```

停止保留源、分析结果、Airflow 元数据库及日志四个持久卷。不要执行卷删除或 ResetDemo 作为普通退出步骤；再次演示仍用 `up`。本地证据、日志和截图放在被忽略的 `data-platform/.artifacts/`，不提交到 Git。

## 运行验证

从仓库根目录执行 `./data-platform/scripts/verify-m3.ps1`，在独立源库、分析库、Airflow 和临时应用中检查任务链路、补算、失败恢复、只读接口及浏览器。基础样例、独立采集和建模的验证分别使用 `verify-m0.ps1`、`verify-m1.ps1`、`verify-m2.ps1`，详细命令及数据隔离见[测试指南](testing.md#分析与数据平台验证)。

验证产物保存在被忽略的 `data-platform/.artifacts/` 下，按本次运行号检查日志、结果和清理情况。持久演示启动成功不代表已执行完整故障验证。

## 功能边界

当前使用合成数据验证链路。`as_of` 裁剪计算时间，不还原源表过去状态；维度采用当前归属和开始采集后的日快照。分析分钟数来自系统记录，不等于物理占座时长，热力图不表示座位利用率。

接口不可用时不回退业务库计算；未发布日期不等于零。业务已知问题和生产部署限制见[已知问题](../reference/known-issues.md)。
