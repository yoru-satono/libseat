# 全新业务库安装

`scripts/install.sh java` 和 `scripts/install.sh dotnet` 使用同一个 Compose 配置和同源 Vue 地址。准备 Docker Compose、BuildKit 和相邻的 LibSeat Java/Vue 源码，源码版本固定为 `86ea67f67c5c9d44f7c400984aa4026e0ef992c4`。其他目录可通过 `LIBSEAT_BASELINE_DIR` 指定。每种后端有独立的 Compose 项目及数据库卷。

在各自的环境文件中设置以下变量。数据库及分析密码可使用 `openssl rand -hex 24`，签名密钥可使用 `openssl rand -base64 32`。将环境文件保存在版本控制之外。

| 变量 | 用途 |
| --- | --- |
| `LIBSEAT_DB_PASSWORD` | 业务库口令 |
| `LIBSEAT_JWT_SECRET` | 当前后端的独立签名密钥 |
| `LIBSEAT_HTTP_PORT` | 本机 HTTP 端口，默认 18080 |
| `LIBSEAT_FRONTEND_URL` | 用户访问的同源地址，用于邮件链接 |
| `LIBSEAT_SMTP_HOST`、`LIBSEAT_SMTP_PORT` | SMTP 地址和端口，端口默认 587 |
| `LIBSEAT_SMTP_USER`、`LIBSEAT_SMTP_PASSWORD`、`LIBSEAT_SMTP_FROM` | SMTP 登录和发件人 |
| `LIBSEAT_SMTP_AUTH`、`LIBSEAT_SMTP_STARTTLS` | 默认开启 SMTP 认证和 STARTTLS |

例如分别用两个环境文件运行。若同时启动，设置不同端口与前端地址。

```sh
scripts/install.sh java --env-file /path/to/java.env up -d --build --wait
scripts/install.sh dotnet --env-file /path/to/dotnet.env up -d --build --wait
```

仅 Nginx 的回环端口对宿主机可见。本安装方式按同源回环地址验收。使用正式域名时还需核对 HTTPS 代理和 Java 基线的请求来源配置。初始化只创建空业务结构和全局规则。通过页面注册、激活并确认账号归属后，由业务库操作员提升该账号。以 .NET 安装为例。

```sh
scripts/install.sh dotnet --env-file /path/to/dotnet.env exec -T db \
  psql -U libseat -d libseat -v ON_ERROR_STOP=1 -v admin_no=YOUR_VERIFIED_USER_NO <<'SQL'
UPDATE users SET role='ADMIN' WHERE user_no=:'admin_no' AND status='ACTIVE' RETURNING user_no;
SQL
```

确认返回一条记录，再重新登录管理界面。一次性演示使用 `scripts/install-smoke.sh java` 或 `scripts/install-smoke.sh dotnet`，由脚本建立随机命名的临时库、Mailpit 和本机模型替身。需要 UV、Node、已安装锁文件依赖的 Vue 源码和 Playwright Chromium。

## 功能开关和维护

在线分析、AI 聊天与知识库默认关闭。在业务库执行只读授权 SQL，将角色授予独立登录，配置 `LIBSEAT_ANALYTICS_ENABLED=true`、`LIBSEAT_ANALYTICS_USER` 和 `LIBSEAT_ANALYTICS_PASSWORD`，再运行 `up -d --wait`。聊天通过 `AI_ENABLED`、`AI_PROVIDER` 和相应模型密钥控制。知识库启用后，`AI_KNOWLEDGE_URL` 和 Ollama 地址须从后端容器可达。

升级已有业务库前制作备份，然后执行适用的业务 SQL 迁移。重启并检查 Vue 上的功能状态。数据库和知识库分开维护。使用 `ps`、`logs --tail 100` 检查运行情况，使用 `down` 停止安装并保留业务卷。

```sh
scripts/install.sh dotnet --env-file /path/to/dotnet.env exec -T db \
  pg_dump -U libseat -Fc libseat > libseat.dump
scripts/install.sh dotnet --env-file /path/to/dotnet.env down
```
