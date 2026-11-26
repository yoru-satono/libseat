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

AI0 只需配置 `DEEPSEEK_API_KEY`：未指定或留空 `AI_ENABLED` 时，按密钥是否非空白自动启用；没有密钥则保持关闭。可选 `AI_ENABLED=false` 强制关闭；显式 true 但无密钥会拒绝启动。模型默认 `deepseek-flash`，地址默认 `https://api.deepseek.com`，`DEEPSEEK_MODEL` 和 `DEEPSEEK_BASE_URL` 都是可选覆盖。关闭时不创建模型客户端，密钥仅在后端使用。

模型和地址在未指定或全为空白时，由 `DeepSeekModelConfiguration` 提供默认值；application.yml 与 Compose 只传递原环境变量，通用 AiProperties 不包含服务商默认值。平铺的 ai.api-key、ai.model、ai.base-url 仍支持直接属性覆盖。当前只装配一个 ChatModel，没有新增 AI_PROVIDER 或第二家 SDK；通用 SpringAiGateway 与服务商配置分别维护。

`ai.timeout=60s` 是完整生成期限，`ai.max-output-tokens=1024`；内存会话 `ai.session-ttl=30m`、`ai.max-sessions=1000`、`ai.max-sessions-per-user=5`，全局并发 `ai.max-concurrent=4`，每用户同时一个生成。标准环境变量绑定适用，例如 `AI_TIMEOUT`。启动、历史和统计说明见 [AI0 使用说明](../guides/ai-assistant.md)。普通 Compose prod 后端显式传递上述四个启用/模型变量；数据平台阶段演示环境仍默认关闭 AI。

## 分析连接与数据平台配置

AI4 `/admin/ai` 复用本节分析连接及原 `DEEPSEEK_API_KEY`，没有新增外部密钥或数据源配置。入口、缺失发布策略和已有 M3 环境用法见 [AI4 使用说明](../guides/ai-analytics.md)。

| 环境变量 | 默认值 | 生效规则 |
| --- | --- | --- |
| `ANALYTICS_ENABLED` | `false` | 为 true 才创建独立分析连接池和事务管理器；不替换业务 JPA 数据源 |
| `ANALYTICS_URL` | 空 | 启用时显式提供分析库 JDBC URL，不自动使用 DB_*；M3 演示脚本用 M1_TARGET_HOST/PORT/DB 构造 |
| `ANALYTICS_USER` / `ANALYTICS_PASSWORD` | 空 | 独立只读身份；演示由被忽略的 `.env.m3.local` 生成并传给应用 |

分析池名为 `libseat-analytics`，最多 2 个连接、最小空闲 0、连接超时 3000ms、校验超时 1000ms，延迟建立连接；查询采用只读 REPEATABLE READ 事务，事务超时 10 秒。关闭功能或分析库不可用时请求返回 C0002；业务 API 继续使用自己的连接，不向业务库回退计算。实现见 [AnalyticsConfig](../../backend/src/main/java/com/libseat/config/AnalyticsConfig.java)，行为与参数见[分析接口](api.md#管理员运营分析)。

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
