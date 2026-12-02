# 部署、升级与故障排查

2026-11-26 补充：本轮一致性修复按业务空库初始化交付，新增待审部分唯一索引；不提供历史迁移，也不重建分析库或 Airflow 元库。

核对日期：2026-11-25；业务基线：`7a0db25`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。以下业务部署命令以仓库根目录为工作目录；数据库示例使用 libseat 用户/库，自定义后替换为实际值。完整 V1 演示使用下节独立入口。

## V1 专用演示与业务部署的区别

从仓库根目录执行：

```powershell
./data-platform/scripts/m3-demo.ps1 up
./data-platform/scripts/m3-demo.ps1 status
# 根据实际发布日期选择补算日；不依赖页面默认最近七天覆盖固定历史样例。
./data-platform/scripts/m3-run.ps1 -Date 2026-11-19 -Wait
./data-platform/scripts/m3-demo.ps1 stop
```

该流程面向本地 V1：`libseat-data` 包含专用业务源、分析库、Mailpit，`libseat-airflow` 包含 Airflow 元库和三个服务；前后端由宿主机受控进程运行，不是这两组中的应用容器。脚本准备独立身份、构建应用、完成真实四阶段全量链路，读取三个阶段的忽略配置文件，不读取根 `.env`。环境、凭据位置和端口见[V1 交付说明](v1-delivery.md)。

stop 保留源、分析、Airflow 元库和日志四个卷，只停止自己登记且启动时间匹配的应用进程。旧安装先停止旧容器，再 up 即可核对标签并迁移分组，继续挂载原卷；物理卷名可保留历史前缀。外部卷不会因普通 Compose down --volumes 自动删除，不应据此尝试其他删除命令。显式 ResetDemo 是独立破坏性操作，不作为停止或升级步骤，具体边界见[M3 协议](../../data-platform/docs/m3-orchestration.md)。

下文根 Compose 的 `prod` profile **只部署业务应用**，不会启动数据平台、创建分析角色或自动传入 ANALYTICS_*。若在自定义部署启用分析，需显式提供独立只读连接，并自行部署已验证的数据链路；本仓库未交付面向生产的完整数据平台部署方案。

## Compose 应用部署

先按[首次启动](getting-started.md#2-配置本地环境)创建根 `.env`，填写密码、随机 JWT_SECRET 和浏览器实际访问的 FRONTEND_BASE_URL。容器部署本机演示设 `FRONTEND_BASE_URL=http://localhost`；正式域名应含正确协议和域名，不带末尾斜杠。

```powershell
docker compose --profile prod config --quiet
docker compose --profile prod build
docker compose --profile prod up -d
docker compose --profile prod ps
docker compose logs --tail 100 backend frontend
```

基础设施不带 profile；backend/frontend 只有 prod profile 下才启动。公开端口为前端 80、API 8080、数据库 5432、Mailpit SMTP 1025/网页 8025。backend 等数据库健康后启动，frontend 只依赖 backend 容器启动，不等待 API 就绪，刚启动可能短暂出现 502。

后端镜像用 Maven/JDK 25 构建 jar，执行 `mvn package -DskipTests`，最终使用 Temurin 25 JRE、非 root 用户 libseat。前端用 Node 22、Corepack 和固定 pnpm 安装锁文件依赖，再执行 build-only，将 dist 放到 Nginx。镜像构建没有运行完整测试，前端镜像也没有运行 vue-tsc，发布检查见[测试指南](testing.md)。

Nginx 的 `/api/` 代理至 `http://backend:8080/api/`，其他路径回退 index.html。VITE_API_BASE_URL 在构建期生效，容器启动后临时添加 VITE_* 不会改变已生成的 JS。

## 部署边界

现有 Compose 同时服务开发/演示，生产配置需要按环境补充：

- 空卷仍导入 02_seed.sql，包括公开的开发账号及历史业务数据；上线必须准备不含这些账号的初始化流程或完成相应清理和凭据替换。
- 默认 Mailpit 只用于捕获邮件，不会向真实用户邮箱投递。真实 SMTP 需要部署 override 覆盖 backend.environment 的 MAIL_HOST/PORT/USERNAME/PASSWORD/FROM 和 SMTP auth/TLS；原 Compose 将多项写成固定值，只改根 `.env` 不生效。
- 当前无 TLS 终止、自动重启、应用 healthcheck、自动迁移或备份编排；restart 为 no。公开数据库和 Mailpit 端口应由部署网络策略或 override 按需收敛。
- CORS 仅允许 http://localhost 的任意端口，正式域名优先通过同域反向代理访问 API。跨域架构需要另外调整后端配置，不能只设置 VITE_API_BASE_URL。

这些是实际部署限制，本次只同步文档，不修改业务或容器配置。

## 冒烟检查

```powershell
$apiBase = 'http://localhost/api/v1'
$result = Invoke-RestMethod "$apiBase/seats?pageSize=1"
if ($result.code -ne '00000') { throw $result.message }
Invoke-WebRequest 'http://localhost/seats' -UseBasicParsing | Select-Object StatusCode
```

新建演示库可用开发管理员登录，再请求 `/users/me` 检查角色。正式环境使用实际预置账号。健康检查不能只判断 HTTP 200，因为业务错误也使用 200。仓库没有 Actuator 健康接口，不要把 `/actuator/health` 当成现成入口。

## 数据库升级与备份

2026-11-26 的待审唯一索引修复使用当前 01_schema.sql 初始化全新业务库。测试使用独立 Compose 项目与 tmpfs，结束后删除该项目的临时数据库，不操作现有业务卷。旧卷不会自动获得 uq_user_change_requests_pending 索引；该索引未提供旧库迁移，也不自动处置重复待审申请。AI3 和 AI5 各自提供新增结构的独立迁移，见下文。

下面保留历史 20261119_api_fixes.sql 的备份和执行示例，仅说明当时的升级流程，不包含本次唯一索引，不能据此声称已完成本轮升级。以下演示把 PostgreSQL 自定义格式备份复制到仓库外，避免 PowerShell 对二进制 stdout 重定向造成损坏：

```powershell
$backupDir = Join-Path $env:USERPROFILE 'libseat-backups'
New-Item -ItemType Directory -Path $backupDir -Force | Out-Null
$backupFile = Join-Path $backupDir ("libseat-{0}.dump" -f (Get-Date -Format 'yyyyMMdd-HHmmss'))
docker compose exec -T db pg_dump -U libseat -d libseat -Fc -f /tmp/libseat-before-upgrade.dump
if ($LASTEXITCODE -ne 0) { throw '数据库备份失败' }
docker compose cp db:/tmp/libseat-before-upgrade.dump $backupFile
if ($LASTEXITCODE -ne 0) { throw '备份复制失败' }
```

停止其他本地后端和会写库的测试，再停止部署应用、执行迁移；使用 psql 的 ON_ERROR_STOP 检查 SQL 失败：

```powershell
docker compose --profile prod stop frontend backend
docker compose cp backend/sql/migrations/20261119_api_fixes.sql db:/tmp/20261119_api_fixes.sql
docker compose exec -T db psql -U libseat -d libseat -v ON_ERROR_STOP=1 -f /tmp/20261119_api_fixes.sql
if ($LASTEXITCODE -ne 0) { throw '迁移失败，保持应用停止并检查日志' }
docker compose --profile prod up -d --build
```

迁移前提及字段变化见[数据库参考](../reference/database.md#初始化与升级)。迁移成功后核对登录、座位查询、预约详情新增字段和邮件链接，再恢复外部访问。失败时保留日志，不启动新应用；事务中失败的脚本会回滚，先确认数据库实际状态再决定重试或从备份恢复。恢复应先在空的独立库验证备份可读性，禁止对未知现有库直接使用破坏性恢复命令。

AI3 新增的 `ai_actions` 表也需在已有业务库手动迁移；脚本、执行命令及重启步骤见 [AI3 升级说明](ai-actions.md#升级已有业务库)。该脚本不包含在历史 `20261119_api_fixes.sql` 中。

AI5 新增的 `ai_reports` 表同样需在已有业务库手动应用 [20261127_ai_reports.sql](../../backend/sql/migrations/20261127_ai_reports.sql)。先执行本节备份和停止应用步骤，再按 [AI5 升级说明](ai-reports.md#升级与启动)针对实际业务连接执行脚本。迁移可重复执行，保留既有业务数据及报告；失败时检查实际结构和日志后再决定重试，不把它当作由 BEGIN/COMMIT 包裹的历史迁移脚本。不要对知识库、分析库或 Airflow 元库执行，也不要用根 Compose 的目标代替 M3 的独立业务数据库。升级并重启后检查管理员周报列表、生成和 PDF 下载，已有报告在 AI 或分析关闭时仍可读取。

中英文适配需要在已有业务库执行 [20261201_i18n.sql](../../backend/sql/migrations/20261201_i18n.sql)。先按本节完成备份和停机，若缺少 `ai_reports` 表先应用 AI5 迁移，然后在同一业务库执行 i18n 脚本。

```powershell
docker compose cp backend/sql/migrations/20261201_i18n.sql db:/tmp/20261201_i18n.sql
docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -f /tmp/20261201_i18n.sql'
if ($LASTEXITCODE -ne 0) { throw '语言偏好迁移失败，检查日志后重试' }
docker compose --profile prod up -d --build
```

脚本可重复执行。旧账号语言偏好为空，旧周报标为简体中文。使用知识库的部署另外按[知识库指南](ai-knowledge.md#资料维护)同步双语索引。

空新库无需执行升级脚本。不要重复执行初始化或通过 `down --volumes` 删除现有库来完成升级。更改 `.env` 中的数据库密码也不会自动修改已存在卷内的用户密码。

## 停止与资源隔离

```powershell
docker compose --profile prod stop
docker compose --profile prod down
```

以上保留命名数据卷。只有已确认可丢弃的专用测试项目才使用 down --volumes。原 Compose 写死容器名与端口，多套环境需同时覆盖 container_name、ports、应用 URL 和数据库连接，使用独立项目名隔离网络与卷；不要直接在日常库运行破坏性测试。

## 故障排查

| 现象 | 排查 |
| --- | --- |
| Maven 构建依赖下载 403/超时 | Docker 构建拥有独立 Maven 缓存和网络，不继承本机 ~/.m2；核对仓库访问、代理或批准的镜像配置。2026-11-19 原后端 Docker 构建曾返回 403，详见已知问题；本次未重测 |
| 后端数据库认证失败 | 核对进程 DB_*、Compose .env、已有卷中的原凭据；检查 db 日志和 pg_isready，不删除已有卷 |
| 前端 502 | 查看 backend 启动日志与 Nginx upstream，等待就绪；确认容器同网、内部端口为 8080 |
| HTTP 200 但界面报错 | 读取 Result.code/message，检查令牌类型、状态、角色、时间窗口与校验 |
| 邮件链接端口或域名错误 | 修改实际生效的 FRONTEND_BASE_URL 并重启后端；APP_BASE_URL 不参与当前 EmailService 链接 |
| 邮件没有到真实邮箱 | 默认投递 Mailpit；切换真实 SMTP 必须覆盖 Compose 写死的邮件环境 |
| 新 SQL 没有执行 | 初始化只针对空数据目录；已有库走迁移，不重复导入 seed |
| 后端尝试再启动固定名 Compose | 本地后端设置 SPRING_DOCKER_COMPOSE_ENABLED=false，显式管理自己的基础设施 |
| Vite 端口漂移 / API 请求失败 | 使用 --strictPort，核对 VITE_API_PROXY_TARGET（默认 localhost:8080）与服务端口；修改 VITE_* 后重启/重建 |
| 分析返回 C0002 | 区分 ANALYTICS_ENABLED 未开启与分析连接不可用；核对独立 URL/账号，不向业务库回退；普通业务开发默认关闭 |
| Airflow 失败但页面仍有数据 | 页面显示上一成功发布；查最近任务阶段、模型批次和归档，按 M3 协议重跑，不把旧数据当本次成功 |
| 默认日期无数据或只有部分日期 | 选择逐日发布记录中的日期范围；未发布不是零，固定历史模拟数据不会自动移动到今天 |
| 命名迁移提示卷冲突或缺失 | 先核对配置绑定与项目/用途标签，保留卷和本地配置备份，不通过删除卷或改连接绕过检查 |

历史业务部署验证见[2026-11-19 测试记录](testing.md#本轮文档验收)，V1 复核见[交付说明](v1-delivery.md)。当前问题及验证边界见[已知问题](../reference/known-issues.md)；本次静态文档核对不重做这些运行验收。

## 2026-12-02 阅读时本地化增量

部署前备份并执行 `backend/sql/migrations/20261202_i18n_read_time.sql`；该迁移可重复执行，新库初始化已同步。notifications 新增可空 template_id（VARCHAR(80)）和 template_args（JSONB），reservations 新增可空 cancel_reason_type（VARCHAR(32)，USER / ADMIN / CHECKOUT_UNUSED_RENEWAL）。不回填旧文本，数据平台字段白名单保持不变。

通知接口沿用 title/content，按请求语言渲染可识别的新模板。用户和管理员预约响应增加可空 cancelReasonType，系统 cancelReason 按请求语言生成，用户输入保持原文。Excel 使用相同投影。AI 回执 error JSON 增量保存内部模板和参数，公开错误仍为 code/message/reason/details，读取不重写原始错误证据；旧记录、未知模板和缺参回退原文。接口业务分支不得解析 message。
