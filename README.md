# LibSeat ASP.NET Core

LibSeat 的 .NET 10 后端。支持账号和邮件流程、馆座查询、预约和候补、站内通知，以及管理员的用户、馆座、预约、资料审核、系统规则和审计操作。本人和管理员可将预约记录导出为 Excel。路径参数使用标准的带连字符 UUID。同一套 HTTP 契约用例对照 Java `86ea67f` 和 ASP.NET Core 两套实现。

## 启动测试数据库

准备 .NET 10 SDK、ASP.NET Core 10.0.16 或更新的 .NET 10 运行时、JDK 25、Maven、Docker Compose、OpenSSL、uv 和 Python 3.14。以下命令在 `libseat-cs` 根目录执行。数据库仅绑定本机，Java 使用 `15441`，.NET 使用 `15442`。两库各自从 `backend/sql/init` 初始化，停止容器会清空测试数据。Mailpit 在本机端口 `11025` 接收 SMTP 邮件，收件箱在 `http://127.0.0.1:18025`。

```sh
export LIBSEAT_CONTRACT_DB_PASSWORD="$(openssl rand -hex 24)"
docker compose -f compose.contract.yml up -d --wait
```

后续终端使用同一个 `LIBSEAT_CONTRACT_DB_PASSWORD` 值。

## 启动两个后端

在一个终端构建并运行 Java 基线。相邻 `../libseat` 工作区应对应提交 `86ea67f`。

```sh
cd ../libseat/backend
mvn -B -DskipTests package
SPRING_DOCKER_COMPOSE_ENABLED=false APP_SCHEDULING_ENABLED=false \
  ANALYTICS_ENABLED=false AI_ENABLED=false AI_KNOWLEDGE_ENABLED=false \
  DB_HOST=127.0.0.1 DB_PORT=15441 DB_NAME=libseat DB_USER=libseat \
  DB_PASSWORD="$LIBSEAT_CONTRACT_DB_PASSWORD" JWT_SECRET="$(openssl rand -base64 32)" \
  APP_JWT_ACCESS_TOKEN_EXPIRATION=8 APP_JWT_REFRESH_TOKEN_EXPIRATION=20 \
  SPRING_MAIL_HOST=127.0.0.1 SPRING_MAIL_PORT=11025 FRONTEND_BASE_URL=http://localhost:15171 \
  SERVER_PORT=18081 SERVER_ADDRESS=127.0.0.1 \
  java -jar target/backend-0.0.1-SNAPSHOT.jar
```

在另一个终端从 `libseat-cs` 根目录构建并运行 .NET 后端。

```sh
dotnet build backend/LibSeat.Api.csproj
ConnectionStrings__LibSeat="Host=127.0.0.1;Port=15442;Database=libseat;Username=libseat;Password=$LIBSEAT_CONTRACT_DB_PASSWORD" \
  Jwt__Secret="$(openssl rand -base64 32)" Jwt__AccessTokenExpirationSeconds=8 Jwt__RefreshTokenExpirationSeconds=20 \
  Reservations__ExpiryEnabled=false Waitlists__ExpiryEnabled=false \
  Mail__Host=127.0.0.1 Mail__Port=11025 Mail__StartTls=false Mail__CleanupEnabled=false \
  Mail__FrontendBaseUrl=http://localhost:15172 \
  dotnet run --project backend/LibSeat.Api.csproj --no-build -- --urls http://127.0.0.1:18082
```

以上是契约测试专用的短令牌期限。常规运行时 .NET 默认为 7200 秒访问令牌和 604800 秒刷新令牌。每套部署使用自己的签名密钥。预约和候补到期任务默认启用，启动后各扫描一次，每轮结束后分别等待五分钟和一分钟。

部署时通过 `Mail__Host`、`Mail__Port`、`Mail__Username`、`Mail__Password` 配置 SMTP，通过 `Mail__From` 和 `Mail__FrontendBaseUrl` 配置发件人和邮件链接的前端地址。SMTP 默认使用端口 587 并要求 STARTTLS，`Mail__TokenExpiryHours` 默认 24。令牌清理默认每天上海时间 03:00 运行。.NET 在 SMTP 故障时回滚本次改动。密码重置请求仍返回通用成功响应，发送失败会写入服务日志。

## 运行契约测试

两个后端都已监听各自的端口后，从 `libseat-cs` 根目录执行以下命令。契约用例对照 Java 和 .NET，覆盖馆座查询、鉴权、预约、候补、通知、账号邮件、管理端和 Excel 导出。用例会修改 Compose 创建的临时测试库。可以通过 `MAILPIT_BASE_URL` 指定收件箱地址。

```sh
LIBSEAT_JAVA_BASE_URL=http://127.0.0.1:18081/api/v1 \
  LIBSEAT_DOTNET_BASE_URL=http://127.0.0.1:18082/api/v1 \
  uv run --locked --project test pytest test/tests
```

固定时钟验收使用独立的 `15443` 测试库，验证预约状态流转、爽约通知、候补截止和递补、邮件令牌清理及 SMTP 失败时的事务回滚。

```sh
docker compose -f compose.contract.yml --profile fixed-clock up -d --wait fixed-clock-db
dotnet run --project test/ReservationChecks/ReservationChecks.csproj
```

## 验证现有 Vue 前端

在 `../libseat/frontend` 安装依赖及浏览器后，在两个终端分别运行以下 Vite 命令。两个 Vite 实例使用同一份前端源码。

```sh
pnpm install --frozen-lockfile
pnpm exec playwright install chromium
```

```sh
VITE_API_PROXY_TARGET=http://127.0.0.1:18081 pnpm exec vite --host 127.0.0.1 --port 15171 --strictPort
VITE_API_PROXY_TARGET=http://127.0.0.1:18082 pnpm exec vite --host 127.0.0.1 --port 15172 --strictPort
```

在 `libseat-cs` 根目录运行以下浏览器用例。用例通过 `localhost` 打开 Vite，以满足 Java 基线的来源配置，并写入两套临时测试数据库。可以通过 `CHROMIUM_EXECUTABLE_PATH` 使用本机已有的 Chromium。

| 命令 | 验收内容 |
| --- | --- |
| `node test/browser/auth-smoke.mjs` | 登录及令牌刷新 |
| `node test/browser/booking-smoke.mjs` | 座位筛选和创建 |
| `node test/browser/reservation-smoke.mjs` | 预约列表、详情、取消和状态刷新 |
| `node test/browser/waitlist-notification-smoke.mjs` | 候补确认和通知未读数 |
| `node test/browser/account-mail-smoke.mjs` | 从 Mailpit 打开真实链接，激活账号、重置密码并确认新邮箱 |
| `node test/browser/admin-export-smoke.mjs` | 管理页面、管理操作、本人及管理员 Excel 下载 |

验收后按 `Ctrl+C` 停止 Vite 和后端，再运行 `docker compose -f compose.contract.yml --profile fixed-clock down` 清理本次测试数据库。
