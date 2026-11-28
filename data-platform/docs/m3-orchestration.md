# M3：V1 离线运营分析

核对日期：2026-11-28；业务基线：`7a0db25`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。

本阶段连接独立演示业务源、M1 采集、M2 指标 SQL、Airflow 任务与管理端分析页。不连接原开发业务环境，不启动实时组件。

## 初始化、查询和停止

从仓库根目录执行：

```powershell
./data-platform/scripts/m3-demo.ps1 up
./data-platform/scripts/m3-run.ps1 -Date 2026-11-21 -Wait
./data-platform/scripts/m3-run.ps1 -From 2026-08-22 -To 2026-08-28 -Wait
./data-platform/scripts/m3-demo.ps1 status
./data-platform/scripts/m3-demo.ps1 stop
```

up 在现有 M1/M2 演示库上追加迁移、创建独立角色，启动 Airflow、后端和前端，并触发一次全量链路。没有演示库时生成固定十万条数据；已有库不重新灌种子。stop 停止本阶段应用进程和演示容器，保留三库数据、Airflow 日志与分析结果。应用进程保存 PID、启动时间和可执行名称，拒绝停止被复用的 PID。

本地入口：前端 `http://localhost:15173/admin/analytics`，后端 `http://localhost:18081/api/v1`，Airflow `http://localhost:18080`，Mailpit `http://localhost:18025`。源与分析库仍为 127.0.0.1:15433/15434，Airflow 元数据库不对宿主机开放端口。端口占用报错，不自动换端口。

正式演示分为 `libseat-data`（source / warehouse / mailpit）和 `libseat-airflow`（airflow-db / api / scheduler / dag-processor）两组，镜像为 `libseat-airflow:3.4.0`，不再使用 M1/M3 展示名称。Compose 自动生成的 `-1` 为实例序号。阶段脚本和配置文件名仍保留，避免破坏已有操作入口。

旧安装首次 up 会核对旧卷的项目与用途标签，确认旧容器已停止，将原卷绑定保存到被忽略的本地环境文件，再移除旧容器和空网络并以新分组重建；不复制、删除或重新初始化数据库。迁移后物理卷名仍保留历史前缀，并作为 external 卷挂载。环境文件备份在 `.artifacts/demo-names/`。旧卷和新卷同时存在、旧卷缺失、标签不符或旧容器仍运行时拒绝迁移，不自动选择或覆盖数据。新安装使用新分组的卷名；隔离验收继续使用各自唯一项目和卷。

首次在被忽略的 `.env.m3.local` 生成演示管理员账号/密码 `M3_DEMO_ADMIN_USER/PASSWORD`、Airflow admin 密码、独立业务运行身份、编排与分析只读身份。演示管理员通过真实注册/邮件激活后授予 ADMIN。密码不写在命令行或启动输出中。脚本显式读取三个阶段的本地环境文件，不读取根目录 `.env`。

普通全量重建使用 `m3-run.ps1 -All -Wait`，保留源数据。确需删除专用演示数据时，先保持源和分析库在线，显式执行：

```powershell
./data-platform/scripts/m3-rebuild.ps1 -SourceId libseat-demo-v1 -ResetDemo
```

该命令先验证源与目标身份、四个固定用途卷的名称及项目标签，备份本地环境文件，再停止并删除 `libseat-data/libseat-airflow` 容器，显式删除这四个已验证卷并重新初始化。识别迁移后仍保留旧前缀的 external 卷；不会扫描并删除其他项目卷。此操作会清空演示业务与分析历史；不能用于原业务环境。未提供 ResetDemo 或源身份不符时不改变资源。验收不销毁持久演示库。

## 环境、身份与依赖

Airflow 固定 3.4.0 的 Python 3.12 amd64 官方镜像摘要，采用 LocalExecutor，API、scheduler、dag-processor 与独立 PostgreSQL 元数据库分开。数据工具使用单独 CPython 3.12.13 环境和原 uv.lock；运行时不安装依赖，不把 Airflow 加入原 pyproject。

各组件内存上限依次为 768/2048/512/512 MiB；源、分析库各 768 MiB，Mailpit 128 MiB。dbt 仍两线程，但 Airflow 只并发一个任务。没有 Redis、Celery、triggerer。SimpleAuthManager 用于本地演示，密码文件预生成；该组件即使没有新增用户也以 a+ 打开文件，因此仅该本地密码目录允许写入。运行容器没有源/分析 owner 凭据。

采集使用 M1 白名单角色；建模使用 M2 角色；`libseat_pipeline` 只写编排元数据；`libseat_analytics` 只读所需 DIM/DWS/ADS 及脱敏状态视图。v3 额外给采集身份授予发布日期目录的只读权限，使维度变动也能标记已发布空日／已删除事实的日期。原生后端使用专用业务 DML 角色，不拥有 schema、DDL 或建模权限。业务 JWT 和 Airflow JWT 分别生成。

容器 worker 显式设置 `M1_SOURCE_CONNECT_HOST/PORT`、`M1_TARGET_CONNECT_HOST/PORT`。这些只改变实际传输地址；原 HOST/PORT/DB/USER 继续构成逻辑指纹，不重写已有绑定。Python 与 dbt 使用同一个目标传输地址，仍核对实际源/目标不是同一数据库。宿主机配置不受影响。

运行产物位于 `.artifacts/m3/`，容器路径映射到专用本地目录；worker.env 不包含初始化账号。原始文件继续遵守 M1 白名单与归档协议，日志与 XCom 仅返回批次、状态等摘要。凭据、浏览器令牌和截图不纳入 Git。

## 调度和失败协议

`libseat_offline_daily` 使用明确的 CronDataIntervalTimetable，每天上海 03:30 调度，业务日为区间结束的上海日期减一天。catchup=false；部署起始日保存为当天上海零点，首次自动调度处理部署后的第一个完整区间，不立即补跑过去的定时任务。停机遗漏通过显式范围补算处理。

日报、全量与范围补算使用同一 DAG，max_active_runs=1、单槽池 `libseat_serial`。每个数据阶段最多重试两次，间隔一分钟；单次阶段子进程限时十分钟。全流程依次为：

1. 全量模式完整抽取；其余模式使用原增量策略，必须有全量基线。
2. 完整对账；发现差异后读取新源快照修复，再对账一次。仍不一致则失败并按重试策略重新尝试。
3. 捕获对账确认的六表一致水位。M2 获取原锁后再次核对输入批次；中间若有外部采集发布，则拒绝建模，需重新执行完整流程。
4. 日报一次构建指定业务日、脏日期和时间推进日期的并集；range 只发布指定日期；all 保留原完整范围规则。M2 单事务发布模型和版本匹配的脏日期确认。
5. 最终阶段根据真实成功建模批次确认全流程结果，不因 all_done 掩盖前置失败。客户端另核对四个任务均成功，拒绝“空任务运行成功”。

建模尝试开始前登记 UUID；进程在成功提交后退出时，后续尝试查询此前模型状态，补记成功而不重复发布。失败尝试保留阶段、尝试次数和受控错误类型，不向页面公开数据库异常正文、日志路径或密码。启动时调用 recover，仅将 Airflow 已终止或已不存在的 RUNNING 编排记录恢复为终态，活跃任务不误标中止。

M1/M2 原 CLI 仍可独立运行，但不建议在 Airflow 链路中间另行采集；批次校验会阻断这种未经核验的交接。原发布锁仍保护每次采集、对账与建模。

## 查询接口和页面口径

后端默认 `ANALYTICS_ENABLED=false`。启用时明确配置 `ANALYTICS_URL/USER/PASSWORD`，使用非默认候选的独立连接池与只读可重复读事务；不会替换业务 JPA 数据源。分析连接不可用时返回 C0002，业务请求继续工作，不回退业务库计算。

管理员 GET `/api/v1/admin/analytics/filters` 返回已发布数据的馆、楼层与区域；GET `/api/v1/admin/analytics/dashboard` 接收必填 dateFrom/dateTo（包含两端、1–366 日）及可选 libraryId/floor/area。沿用 Result 包装、现有 ADMIN 权限和应用错误码；完整字段、范围、错误及空值约定由[统一接口契约](../../docs/reference/api.md#管理员运营分析)维护，配置来源见[配置参考](../../docs/reference/configuration.md#分析连接与数据平台配置)。

dashboard 在同一数据库快照中返回 summary、daily、hours、partitions、missingDates、coverage、quality、recentRuns。过滤后先相加整数计数/秒数，再计算比例和分钟；比例八位小数，分母零为 null。时间点返回带 UTC 标识的时间，页面按上海显示。

coverage 为 COMPLETE/PARTIAL/NONE。未发布日期不补成零，已发布但无匹配事实的日期显示零；汇总仅含已发布日期。各日期保留自己的源批次、模型批次、截点和质量状态，跨日不伪称单一批次。recentRuns 是全局最近五次编排记录，不按查询日期或馆过滤；最近失败任务独立展示，不否定旧已发布数据。页面请求失败保留上次查询结果并提示。

管理端新增“运营分析”，保留原概览，提供五指标、日趋势切换、小时使用分钟热力图、馆/日期/楼层/区域筛选及逐日发布记录。默认上海昨天结束的七天。热力图不展示占座率；当前维度与 as_of 的历史限制沿用 M0/M2。

## 验收入口

```powershell
./data-platform/scripts/verify-m3.ps1
```

专用命名项目重新生成 100,022 个预约段、90 日数据，执行真实 Airflow、业务 API、分析 API 和浏览器检查，注入发布前失败与提交后进程退出，核对修复、补算与上次成功结果。受控 @once DAG 使用相同任务工厂验证真实 scheduler 触发，另在固定 Airflow 镜像中验证 03:30 和年月边界。

截图检查 1440/768/390 宽度、无整页横向溢出与运行时错误；失败与空值状态分别验证。finally 保存容器日志并删除本次容器、网络、卷和后台进程。结果及日志保存在被忽略的 `.artifacts/m3/verify/<运行编号>/`；以本次产物核对命令状态、失败原因和清理结果，资源上限见本页环境说明。
