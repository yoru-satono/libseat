# 配置参考

AI2 的独立数据库、Ollama 地址、模型及检索配置见 [规则知识库配置](../guides/ai-knowledge.md#配置)。默认面向本机 Maven 后端；仅增加本地服务，不增加云端 API Key。AI_KNOWLEDGE_ENABLED=false 可单独关闭，业务库与分析库配置不变。

核对日期：2026-11-25；业务基线：`7a0db25`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。依据 [application.yml](../../backend/src/main/resources/application.yml)、[dev 配置](../../backend/src/main/resources/application-dev.yml)、[业务 Compose](../../docker-compose.yml)、[Vite 配置](../../frontend/vite.config.ts)及数据平台脚本；不将一种环境的默认值推广到全部环境。

## 配置加载

根 `.env` 用于 Compose 插值，不会自动成为 Maven/Java 进程环境变量；本地加载示例见[首次启动](../guides/getting-started.md#2-配置本地环境)。进程环境变量会覆盖应用配置；`dev` profile 又提供本地数据库配套、SMTP 与日志配置。修改环境变量后重启相应进程。

Compose 的 `prod` 是服务选择 profile，`SPRING_PROFILES_ACTIVE=prod` 是 Spring profile，二者分别控制 Compose 服务与应用配置。仓库没有 application-prod.yml，prod 应用使用通用配置和容器环境覆盖。

## 后端应用

| 环境变量 / 属性 | 通用配置默认值 | 开发 / Compose 差异或含义 |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | `dev` | Compose backend 设为 `prod` |
| `DB_HOST` | `localhost` | Compose backend 固定为服务名 `db` |
| `DB_PORT` | `5432` | Compose backend 固定 5432；本地自定义映射需要设置 |
| `DB_NAME` | `libseat` | Compose 无插值默认值，`.env` 应显式填写 |
| `DB_USER` | `libseat` | 同时用于 Compose 数据库初始化与应用连接 |
| `DB_PASSWORD` | 内置开发默认密码 | `.env.example` 留空，必须填写；已有卷改变量不会自动修改库内密码 |
| `JWT_SECRET` | 内置开发 Base64 值 | `.env.example` 留空；生成随机、Base64 解码后至少 32 字节的值；不在文档复用生产密钥 |
| `SERVER_PORT` | `8080` | Compose backend 固定 8080，宿主机映射仍由 ports 决定 |
| `FRONTEND_BASE_URL` | `http://localhost:5173` | 映射 app.frontend-url，实际生成激活、重置密码、换邮箱链接；Compose 未设置时默认为 `http://localhost` |
| `APP_BASE_URL` | `http://localhost:8080` | 映射 app.email.base-url；当前 EmailService 不读取它，不决定邮件链接 |
| `MAIL_HOST` | `smtp.example.com` | dev 配置为 localhost；Compose backend 固定 mailpit |
| `MAIL_PORT` | `587` | dev 与 Compose 为 1025 |
| `MAIL_USERNAME` / `MAIL_PASSWORD` | 空 | dev 与 Compose 设为空 |
| `MAIL_FROM` | `noreply@libseat.com` | Compose 固定 `noreply@libseat.local` |
| `SPRING_MAIL_PROPERTIES_MAIL_SMTP_AUTH` | `true` | dev 为 false；Compose 由 `MAIL_SMTP_AUTH` 插值，默认 false |
| `SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE` | `true` | dev 为 false；Compose 由 `MAIL_STARTTLS_ENABLE` 插值，默认 false |
| `SPRING_DOCKER_COMPOSE_ENABLED` | 框架自动配置启用 | 手动启动基础设施或隔离测试时设 false |
| `SPRING_DOCKER_COMPOSE_FILE` | dev 为 `../docker-compose.yml` | 以 backend 为工作目录；自定义环境不应误启动另一套固定名容器 |
| `APP_SCHEDULING_ENABLED` | `true` | 关闭预约/候补/令牌清理调度；可复现测试环境可设 false |

固定的应用属性也可以通过 Spring 命令行参数或标准环境变量覆盖：

| Spring 属性 | 默认值 | 标准环境变量 |
| --- | --- | --- |
| `app.jwt.access-token-expiration` | `7200` 秒 | `APP_JWT_ACCESSTOKENEXPIRATION` |
| `app.jwt.refresh-token-expiration` | `604800` 秒 | `APP_JWT_REFRESHTOKENEXPIRATION` |
| `app.email.token-expiry-hours` | `24` 小时 | `APP_EMAIL_TOKENEXPIRYHOURS` |
| `server.servlet.context-path` | `/api` | `SERVER_SERVLET_CONTEXTPATH` |
| `spring.jpa.hibernate.ddl-auto` | `none` | `SPRING_JPA_HIBERNATE_DDL_AUTO` |

使用属性命令行形式时，例如 `java -jar app.jar --app.jwt.access-token-expiration=7200`。业务时钟明确使用 `Asia/Shanghai`，不是依靠容器 TZ 实现；带偏移的响应时间戳应按实际偏移解析。

## AI 基础聊天配置

AI 保留只配置 `DEEPSEEK_API_KEY` 的启动方式，默认 `deepseek-flash` / `https://api.deepseek.com`；只配置 `GEMINI_API_KEY` 则使用 `gemini-3.5-flash-lite` / Google Developer API。两家 Key 都存在时默认 DeepSeek，可用 `AI_PROVIDER=deepseek/gemini` 明确选择，重启生效。没有 Key 时关闭；`AI_ENABLED=false` 强制关闭，不创建客户端。显式选择却缺少对应 Key、显式启用却无 Key、未知服务商都会报配置错误；显式关闭时不要求 Key，但仍拒绝未知服务商。

两家模型和地址的默认值由各自配置类提供，选中一家才实例化。原 `ai.api-key/model/base-url` 仅表示 DeepSeek；Gemini 使用 `ai.gemini.api-key/model/base-url/thinking-level`，绑定 `GEMINI_API_KEY/MODEL/BASE_URL/THINKING_LEVEL`。Gemini 默认 MINIMAL，可设 DEFAULT（不发送）、LOW、MEDIUM、HIGH；覆盖模型时需验证其参数支持。Google SDK 使用原生协议和 API Key，不使用 Vertex/ADC。完整配置与验收步骤见 [模型接入说明](../guides/ai-models.md)。

`ai.timeout=60s` 是完整生成期限，`ai.max-output-tokens=1024`，Gemini 的思考 Token 也消耗输出预算；内存会话 `ai.session-ttl=30m`、`ai.max-sessions=1000`、`ai.max-sessions-per-user=5`，全局并发 `ai.max-concurrent=4`，每用户同时一个生成。标准环境变量绑定适用，例如 `AI_TIMEOUT`。普通 Compose prod 后端透传两家的模型变量和服务商选择；M3 应用继承当前进程的模型配置，未配置 Key 时保持关闭。启动与统计见 [AI 使用说明](../guides/ai-assistant.md)。

## AI5 周报配置与存储

周报不新增模型 Key 或常驻容器，复用全局服务商、`ai.max-output-tokens` 和 `ai.timeout`。聊天与报告共用 `ai.max-concurrent`（默认4）及每用户单项生成限制；关闭页面不取消后台周报，没有后台自动重试或调度。生成须同时启用 AI 和分析连接；已有报告的读取与下载不依赖模型/分析可用性。

报告存于业务库 `ai_reports`，当前模式的分析连接仍只读。已有业务卷须手动应用 [20261127_ai_reports.sql](../../backend/sql/migrations/20261127_ai_reports.sql)，步骤见[周报指南](../guides/ai-reports.md#升级与启动)。只保存必要筛选、事实、批次、模型版本和用量，不保存密钥。当前单实例，重启将遗留任务标记为中断失败；没有自动清理，支持本人删除终态记录。

## 分析连接与数据平台配置

AI4 `/admin/ai` 复用本节分析连接及全局选择的 DeepSeek/Gemini，不需要另配运营模型 Key 或数据源。入口、缺失发布策略和已有 M3 环境用法见 [AI4 使用说明](../guides/ai-analytics.md)。

| 环境变量 | 默认值 | 生效规则 |
| --- | --- | --- |
| `ANALYTICS_ENABLED` | `false` | 为 true 才创建独立分析连接池和事务管理器；不替换业务 JPA 数据源 |
| `ANALYTICS_MODE` | `offline` | offline 沿用数仓；online 使看板、管理员 AI 与新周报统一读取业务库，只在重启后生效 |
| `ANALYTICS_SMALL_SAMPLE_THRESHOLD` | `20` | 在线比例排名的小样本提示阈值，须为正整数；不自动排除小样本 |
| `ANALYTICS_URL` | 空 | 显式提供当前模式的 JDBC URL，不自动使用 DB_*；offline 指向分析库，online 指向业务库只读连接；M3 演示脚本用 M1_TARGET_HOST/PORT/DB 构造 |
| `ANALYTICS_USER` / `ANALYTICS_PASSWORD` | 空 | 独立只读身份；演示由被忽略的 `.env.m3.local` 生成并传给应用 |

online 模式仍显式使用 ANALYTICS_URL/USER/PASSWORD，但目标改为业务库的专用只读账号，不继承业务写连接；缺少配置会拒绝启动。在线连接池最大 2、等待连接 1 秒，事务与语句超时 5 秒，并发许可 5；仅在分析连接关闭 JIT、设置 work_mem=32MB。部署权限脚本与测试方法见[在线内核指南](../guides/online-analytics-kernel.md)，三个入口、历史报告兼容和升级步骤见[在线接入指南](../guides/online-analytics.md)。根 Compose 透传全部 ANALYTICS_* 变量，默认模式及现有离线演示行为保持不变。

offline 分析池名为 `libseat-analytics`，最多 2 个连接、最小空闲 0、连接超时 3000ms、校验超时 1000ms，延迟建立连接；查询采用只读 REPEATABLE READ 事务，事务超时 10 秒。关闭功能或分析库不可用时请求返回 C0002；业务 API 继续使用自己的连接，不向业务库回退计算。实现见 [AnalyticsConfig](../../backend/src/main/java/com/libseat/config/AnalyticsConfig.java)，行为与参数见[分析接口](api.md#管理员运营分析)。

| 配置来源 | 用途与边界 |
| --- | --- |
| 根 `.env` | 普通业务 Compose；数据平台入口不读取它 |
| `data-platform/.env.m1.local` | M1_SOURCE_* / M1_TARGET_* 连接、初始化与采集身份，M1_SOURCE_ID、M1_ARCHIVE_ROOT |
| `data-platform/.env.m2.local` | M2_TARGET_USER/PASSWORD 建模身份、M2_ARTIFACT_ROOT |
| `data-platform/.env.m3.local` | M3 编排、独立业务运行身份、演示管理员、Airflow、ANALYTICS_* 凭据及运行路径；不是可公开的配置样例 |
| M1_SOURCE_CONNECT_HOST/PORT、M1_TARGET_CONNECT_HOST/PORT | 显式传输别名；容器经 host.docker.internal 访问宿主机端口，逻辑连接身份和 source_id 绑定不随之改写 |
| `M1_SOURCE_VOLUME_NAME` / `M1_SOURCE_VOLUME_EXTERNAL` | 演示源卷绑定；旧安装原卷作为 external 使用 |
| `M1_TARGET_VOLUME_NAME` / `M1_TARGET_VOLUME_EXTERNAL` | 分析库卷绑定，由演示脚本维护 |
| `M3_DATABASE_VOLUME_NAME` / `M3_DATABASE_VOLUME_EXTERNAL` | Airflow 元库卷绑定，由演示脚本维护 |
| `M3_LOGS_VOLUME_NAME` / `M3_LOGS_VOLUME_EXTERNAL` | Airflow 日志卷绑定，由演示脚本维护；四类绑定都不应手动改到其他数据库卷 |

上述本地文件均忽略，密码由脚本生成并通过环境传入；不要将密码写进命令行、VITE_* 或日志。M1/M2 Python 配置必须显式提供所需连接，不会无配置时尝试其他库。完整字段、权限、迁移与调度协议按 [M1](../../data-platform/docs/m1-ingestion.md)、[M2](../../data-platform/docs/m2-modeling.md)、[M3](../../data-platform/docs/m3-orchestration.md)维护。

## 业务 Compose 和端口

| 服务 | 容器内部 | 默认宿主机端口 | profile |
| --- | --- | --- | --- |
| db | PostgreSQL 5432 | 5432 | 默认 |
| mailpit | SMTP 1025 / Web 8025 | 1025 / 8025 | 默认 |
| backend | HTTP 8080，context `/api` | 8080 | prod |
| frontend | Nginx 80 | 80 | prod |

数据库卷名由 Compose 项目名和 `postgres_data` 组成；容器名写死为 `libseat-*`。DB_NAME/DB_USER/DB_PASSWORD 初始化 PostgreSQL；TZ/PGTZ 固定为 Asia/Shanghai。

当前 Compose backend 会固定 MAIL_HOST/PORT/FROM/USERNAME/PASSWORD，不能只往 `.env` 写同名变量就切换生产 SMTP，需部署专用 override 明确覆盖 backend.environment。宿主机端口同理，需要修改 Compose ports 或 override。

以上仅指根目录业务 Compose。完整 V1 演示另外使用 `libseat-data` 与 `libseat-airflow`：源/分析 PostgreSQL 为 15433/15434、SMTP/Web 为 11025/18025、Airflow 为 18080；宿主机后端/前端为 18081/15173。Airflow 元库不映射宿主端口。新安装使用新项目卷名，旧安装保留历史物理卷名；详情见[V1 交付说明](../guides/v1-delivery.md)。根 `prod` profile 不负责启动分析库或 Airflow，也不会自动配置分析连接。

## 前端

| 配置 | 默认 / 当前值 | 生效时机 |
| --- | --- | --- |
| `VITE_API_BASE_URL` | `/api/v1` | Vite 启动或生产构建时，不是 Nginx 容器启动时 |
| `VITE_API_PROXY_TARGET` | `http://localhost:8080` | Vite 开发代理 `/api` 的目标；M3 脚本设为 `http://localhost:18081`，不是生产 Nginx 配置 |
| `VITE_DISABLE_DEVTOOLS` | 未设置 | 值严格为字符串 `true` 时禁用 Vue DevTools 插件；M3 演示设为 true，普通开发保留插件 |
| Docker build ARG `VITE_API_BASE_URL` | `/api/v1` | frontend/Dockerfile 构建期 |
| Nginx `/api/` | `http://backend:8080/api/` | nginx.conf 固定代理，同域部署 |

Vite 读取 frontend 目录下适用的 `.env*`；根 `.env` 不会被其自动读取。`VITE_*` 属于可向客户端暴露的配置命名空间，不能放服务端密钥；代理与插件开关由 Vite 配置读取，不提供服务端身份。自定义域名优先保持前端和 API 同域，避免当前仅允许 localhost 的跨域配置。

## 测试变量

| 变量 | 默认值 | 使用方 |
| --- | --- | --- |
| `BASE_URL` | `http://localhost:8080/api/v1` | Python API 测试 |
| `PLAYWRIGHT_BASE_URL` | `http://localhost:5173` | Playwright 前端地址 |
| `E2E_API_BASE_URL` | `http://localhost:8080/api/v1` | Playwright API helper |
| `MAILPIT_BASE_URL` | `http://localhost:8025` | Python 业务邮件 API 用例；M3 探针有自己的专用入口 |
| `PLAYWRIGHT_M3` | 未设置 | 专用 M3 验证器设为 1，才运行 analytics-m3.spec.ts |
| `PLAYWRIGHT_M3_AUTH_FILE` / `PLAYWRIGHT_M3_ARTIFACT_ROOT` | 无 | M3 生成的忽略令牌文件和截图目录；不能用过期令牌或公开种子账号替代 |

这些变量只改变测试目标，不负责启动服务。操作与数据隔离见[测试指南](../guides/testing.md)。
