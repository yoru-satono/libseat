# 全新业务库安装

`scripts/install.sh java` 和 `scripts/install.sh dotnet` 使用同一个 Compose 配置和同源 Vue 地址。准备 Docker Compose 和 BuildKit，然后在仓库根目录运行安装命令。两种后端和 Vue 前端都从本仓库构建。每种后端有独立的 Compose 项目及数据库卷。

为每种后端准备独立的环境文件。必须设置业务库口令、签名密钥、前端访问地址和 SMTP 主机。数据库及分析密码可使用 `openssl rand -hex 24`，签名密钥可使用 `openssl rand -base64 32`。将环境文件保存在版本控制之外。

| 变量 | 用途 |
| --- | --- |
| `LIBSEAT_DB_PASSWORD` | 业务库口令 |
| `LIBSEAT_JWT_SECRET` | 当前后端的独立签名密钥 |
| `LIBSEAT_HTTP_PORT` | 本机 HTTP 端口，默认 18080 |
| `LIBSEAT_FRONTEND_URL` | 用户访问的同源地址，用于邮件链接 |
| `LIBSEAT_SMTP_HOST`、`LIBSEAT_SMTP_PORT` | SMTP 地址和端口，端口默认 587 |
| `LIBSEAT_SMTP_USER`、`LIBSEAT_SMTP_PASSWORD`、`LIBSEAT_SMTP_FROM` | SMTP 登录和发件人 |
| `LIBSEAT_SMTP_AUTH` | Spring Boot 的 SMTP 认证开关，默认开启。ASP.NET Core 在提供 SMTP 用户名时执行认证 |
| `LIBSEAT_SMTP_STARTTLS` | 两套后端的 STARTTLS 配置，默认开启 |

例如分别用两个环境文件运行。若同时启动，设置不同端口与前端地址。

```sh
scripts/install.sh java --env-file /path/to/java.env up -d --build --wait
scripts/install.sh dotnet --env-file /path/to/dotnet.env up -d --build --wait
```

常规安装在宿主机回环地址发布 Nginx 端口。本安装方式按同源回环地址验收。使用正式域名时还需核对 HTTPS 代理和 Spring Boot 的请求来源配置。初始化只创建空业务结构和全局规则。通过页面注册、激活并确认账号归属后，由业务库操作员提升该账号。以 .NET 安装为例。

```sh
scripts/install.sh dotnet --env-file /path/to/dotnet.env exec -T db \
  psql -U libseat -d libseat -v ON_ERROR_STOP=1 -v admin_no=YOUR_VERIFIED_USER_NO <<'SQL'
UPDATE users SET role='ADMIN' WHERE user_no=:'admin_no' AND status='ACTIVE' RETURNING user_no;
SQL
```

确认返回一条记录，再重新登录管理界面。一次性演示使用 `scripts/install-smoke.sh java` 或 `scripts/install-smoke.sh dotnet`，由脚本建立随机命名的临时库、Mailpit 和本机模型替身。需要 uv、Python 3.14、Node 24、在 `frontend/` 按锁文件安装好的依赖及 Playwright Chromium。

## 功能开关和维护

Compose 安装默认关闭以下功能。修改所选后端的环境文件后，重新运行安装命令中的 `up -d --wait`。

- **在线分析**。在业务库执行 [只读授权 SQL](../backend/sql/analytics/01_reader.sql)，将角色授予独立登录，再配置 `LIBSEAT_ANALYTICS_ENABLED=true`、`LIBSEAT_ANALYTICS_USER` 和 `LIBSEAT_ANALYTICS_PASSWORD`。
- **AI 聊天**。设置 `AI_ENABLED=true`，按 `AI_PROVIDER` 选择配置 `DEEPSEEK_API_KEY` 或 `GEMINI_API_KEY`。
- **知识库**。先按 [知识库指南](../README.md#启用双语规则知识库) 初始化并发布索引。安装环境文件中设置 `AI_KNOWLEDGE_ENABLED=true` 和 `AI_KNOWLEDGE_READER_PASSWORD`。两套容器都从该变量获取只读密码。设置后端容器可达的 `AI_KNOWLEDGE_URL`，使用 `jdbc:postgresql://主机:端口/库名` 格式。Ollama 模式还需配置容器可达的 `OLLAMA_BASE_URL`。

升级已有业务库前制作备份，然后执行适用的业务 SQL 迁移。重启并检查 Vue 上的功能状态。数据库和知识库分开维护。使用 `ps`、`logs --tail 100` 检查运行情况，使用 `down` 停止安装并保留业务卷。

```sh
scripts/install.sh dotnet --env-file /path/to/dotnet.env exec -T db \
  pg_dump -U libseat -Fc libseat > libseat.dump
scripts/install.sh dotnet --env-file /path/to/dotnet.env down
```
