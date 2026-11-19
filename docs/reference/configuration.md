# 配置参考

核对日期：2026-11-19；代码基线：`7a0db25`。依据 [application.yml](../../backend/src/main/resources/application.yml)、[dev 配置](../../backend/src/main/resources/application-dev.yml)、[Compose](../../docker-compose.yml)、[Vite 配置](../../frontend/vite.config.ts)与调用代码。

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

## Compose 和端口

| 服务 | 容器内部 | 默认宿主机端口 | profile |
| --- | --- | --- | --- |
| db | PostgreSQL 5432 | 5432 | 默认 |
| mailpit | SMTP 1025 / Web 8025 | 1025 / 8025 | 默认 |
| backend | HTTP 8080，context `/api` | 8080 | prod |
| frontend | Nginx 80 | 80 | prod |

数据库卷名由 Compose 项目名和 `postgres_data` 组成；容器名写死为 `libseat-*`。DB_NAME/DB_USER/DB_PASSWORD 初始化 PostgreSQL；TZ/PGTZ 固定为 Asia/Shanghai。

当前 Compose backend 会固定 MAIL_HOST/PORT/FROM/USERNAME/PASSWORD，不能只往 `.env` 写同名变量就切换生产 SMTP，需部署专用 override 明确覆盖 backend.environment。宿主机端口同理，需要修改 Compose ports 或 override。

## 前端

| 配置 | 默认 / 当前值 | 生效时机 |
| --- | --- | --- |
| `VITE_API_BASE_URL` | `/api/v1` | Vite 启动或生产构建时，不是 Nginx 容器启动时 |
| Vite `server.proxy['/api']` | `http://localhost:8080` | 开发服务配置 |
| Docker build ARG `VITE_API_BASE_URL` | `/api/v1` | frontend/Dockerfile 构建期 |
| Nginx `/api/` | `http://backend:8080/api/` | nginx.conf 固定代理，同域部署 |

Vite 读取 frontend 目录下适用的 `.env*`；根 `.env` 不会被其自动读取。`VITE_*` 会打入公开浏览器代码，不能放服务端密钥。自定义域名优先保持前端和 API 同域，避免当前仅允许 localhost 的跨域配置。

## 测试变量

| 变量 | 默认值 | 使用方 |
| --- | --- | --- |
| `BASE_URL` | `http://localhost:8080/api/v1` | Python API 测试 |
| `PLAYWRIGHT_BASE_URL` | `http://localhost:5173` | Playwright 前端地址 |
| `E2E_API_BASE_URL` | `http://localhost:8080/api/v1` | Playwright API helper |
| `MAILPIT_BASE_URL` | `http://localhost:8025` | Python 邮件 API 用例；当前 Playwright 不读取该变量 |

这些变量只改变测试目标，不负责启动服务。操作与数据隔离见[测试指南](../guides/testing.md)。
