# 配置参考

AI2 的独立数据库、Ollama/Gemini 嵌入选择、模型及检索配置见 [规则知识库配置](../guides/ai-knowledge.md#配置)。默认面向本机 Maven 后端；默认使用本地 Ollama；选择 Gemini 使用 GEMINI_API_KEY，启动时生效，不自动回退。Gemini 不启动或下载本地模型，仍需 pgvector。AI_KNOWLEDGE_ENABLED=false 可单独关闭，业务库与分析库配置不变。

核对日期：2026-11-25；业务基线：`7a0db25`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。依据 [application.yml](../../backend/src/main/resources/application.yml)、[dev 配置](../../backend/src/main/resources/application-dev.yml)、[业务 Compose](../../docker-compose.yml)、[Vite 配置](../../frontend/vite.config.ts)及在线分析连接配置；不将一种环境的默认值推广到全部环境。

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

`ai.timeout=60s` 是完整生成期限，`ai.max-output-tokens=1024`，Gemini 的思考 Token 也消耗输出预算；内存会话 `ai.session-ttl=30m`、`ai.max-sessions=1000`、`ai.max-sessions-per-user=5`，全局并发 `ai.max-concurrent=4`，每用户同时一个生成。标准环境变量绑定适用，例如 `AI_TIMEOUT`。普通 Compose prod 后端透传两家的模型变量和服务商选择；本地后端继承启动进程的模型配置，未配置 Key 时保持关闭。启动与统计见 [AI 使用说明](../guides/ai-assistant.md)。

## AI5 周报配置与存储

周报不新增模型 Key 或常驻容器，复用全局服务商、`ai.max-output-tokens` 和 `ai.timeout`。聊天与报告共用 `ai.max-concurrent`（默认4）及每用户单项生成限制；关闭页面不取消后台周报，没有后台自动重试或调度。生成须同时启用 AI 和分析连接；已有报告的读取与下载不依赖模型/分析可用性。

报告存于业务库 `ai_reports`，当前模式的分析连接仍只读。已有业务卷须手动应用 [20261127_ai_reports.sql](../../backend/sql/migrations/20261127_ai_reports.sql)，步骤见[周报指南](../guides/ai-reports.md#升级与启动)。只保存必要筛选、事实、批次、模型版本和用量，不保存密钥。当前单实例，重启将遗留任务标记为中断失败；没有自动清理，支持本人删除终态记录。

## 分析连接与数据平台配置

AI4 `/admin/ai` 复用本节分析连接及全局选择的 DeepSeek/Gemini，不需要另配运营模型 Key 或数据源。入口、在线状态及启用方法见 [AI4 使用说明](../guides/ai-analytics.md)。

| 环境变量 | 默认值 | 生效规则 |
| --- | --- | --- |
| `ANALYTICS_ENABLED` | `false` | 为 true 才创建独立分析连接池和事务管理器；不替换业务 JPA 数据源 |
| `ANALYTICS_MODE` | `online` | 唯一支持的分析来源；显式 offline 或其他值启动失败 |
| `ANALYTICS_SMALL_SAMPLE_THRESHOLD` | `20` | 在线比例排名的小样本提示阈值，须为正整数；不自动排除小样本 |
| `ANALYTICS_URL` | 空 | 显式提供业务库JDBC URL，使用专用只读身份，不继承DB_* |
| `ANALYTICS_USER` / `ANALYTICS_PASSWORD` | 空 | 独立只读身份；演示由被忽略的 `.env.m3.local` 生成并传给应用 |

分析连接使用独立只读业务库身份，不继承业务写连接；启用时缺少配置拒绝启动。池最大2、等待连接1秒、事务/语句5秒、在途5；jit=off、work_mem=32MB、force_custom_plan，事务局部recursive_worktable_factor=1。实现见[在线连接配置](../../backend/src/main/java/com/libseat/analytics/online/OnlineAnalyticsConfiguration.java)，配置与试用见[接入指南](../guides/online-analytics.md)。不再提供数仓、采集或Airflow配置。
