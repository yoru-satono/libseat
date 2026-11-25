# 首次启动

核对日期：2026-11-25；业务基线：`7a0db25`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。

本文以下步骤用于普通业务开发：“Compose 运行业务基础设施，本机运行后端与前端”，默认不启用分析。容器运行业务应用见[部署指南](deployment.md)。命令使用 PowerShell，从仓库根目录开始。

要演示完整 V1（预约业务 + 数据采集 + 数仓 + Airflow + 运营分析），先按[V1 交付说明](v1-delivery.md#环境与启动)准备工具及依赖，再执行 `./data-platform/scripts/m3-demo.ps1 up`。它使用 `libseat-data` / `libseat-airflow` 专用环境、前端 15173/API 18081，不需要先完成本文根 Compose 的业务库启动。结束执行 `m3-demo.ps1 stop`，保留四个数据卷。两种环境的配置文件、账号、端口和种子不能混用。

## 1. 准备工具

| 工具 | 项目要求 |
| --- | --- |
| JDK | 25；Maven 编译目标为 Java 25 |
| Maven | 3.9 系列；仓库没有 Maven Wrapper |
| Node.js | `>=22.12.0`；本轮使用 24.18.0 |
| pnpm | `11.16.0`，由 frontend/package.json 的 packageManager 固定 |
| Docker | Docker Desktop 的 Linux 容器引擎及 Compose v2 |
| Python / uv | 普通 Python API 测试使用 `>=3.14`；数据平台另用 Python `3.12.13` 和自己的 uv.lock，不共用环境 |

```powershell
java -version
mvn -version
node --version
corepack enable
pnpm --version
docker compose version
docker info
```

`pnpm` 命令在 `frontend` 下会使用项目固定版本。若本机 Node 安装不含 Corepack，先安装 Corepack 再执行 `corepack enable`。不要更换锁文件或使用 npm 安装前端依赖。

## 2. 配置本地环境

仅首次创建配置时执行复制；已有 `.env` 时直接编辑，保留现有值：

```powershell
if (-not (Test-Path .env)) { Copy-Item backend/.env.example .env }
```

填写根目录 `.env`，例如：

```dotenv
DB_NAME=libseat
DB_USER=libseat
DB_PASSWORD=libseat-local-dev
JWT_SECRET=请替换为下面生成的Base64值
APP_BASE_URL=http://localhost:8080
FRONTEND_BASE_URL=http://localhost:5173
```

生成至少 32 字节的随机 JWT 密钥，将输出写入 `JWT_SECRET`：

```powershell
$jwtBytes = New-Object byte[] 48
$jwtRng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$jwtRng.GetBytes($jwtBytes)
$jwtRng.Dispose()
[Convert]::ToBase64String($jwtBytes)
```

`.env` 由 Compose 读取；Spring Boot 不自动读取这个文件。本地后端终端还要加载其值。以下加载方法适用于上面的简单 `KEY=VALUE` 格式，不支持引号、插值或多行值：

```powershell
# 工作目录：仓库根目录；仅在后端终端执行
Get-Content .env | ForEach-Object {
    $line = $_.Trim()
    if ($line -and -not $line.StartsWith('#')) {
        $pair = $line -split '=', 2
        if ($pair.Count -eq 2) {
            Set-Item -Path "Env:$($pair[0].Trim())" -Value $pair[1].Trim()
        }
    }
}
```

配置影响范围与默认值见[配置参考](../reference/configuration.md)。

## 3. 启动 PostgreSQL 和 Mailpit

```powershell
# 工作目录：仓库根目录
docker compose up -d db mailpit
docker compose ps
```

| 服务 | 地址 |
| --- | --- |
| PostgreSQL | `localhost:5432` |
| Mailpit SMTP | `localhost:1025` |
| Mailpit 网页 | `http://localhost:8025` |

首次空数据卷启动会按顺序执行 `backend/sql/init/01_schema.sql` 和 `02_seed.sql`。已存在的数据卷不会重新执行；已有旧库按[数据库迁移说明](../reference/database.md#初始化与升级)处理。

Compose 使用固定容器名 `libseat-*` 和固定宿主机端口。运行另一套环境时必须覆盖容器名、端口并使用独立 Compose 项目；只修改 `-p` 不足以隔离。

## 4. 启动后端

在已加载 `.env` 的终端执行：

```powershell
# 工作目录：仓库根目录
$env:SPRING_DOCKER_COMPOSE_ENABLED = 'false'
Set-Location backend
mvn spring-boot:run
```

这里显式关闭后端自动管理 Compose，因为基础设施已在上一步启动。默认 profile 为 `dev`，邮件发送到本机 Mailpit，API 地址为 `http://localhost:8080/api/v1`。关闭该终端前按 `Ctrl+C` 停止后端。

## 5. 启动前端

另开一个位于仓库根目录的终端：

```powershell
Set-Location frontend
pnpm install --frozen-lockfile
pnpm run dev --host 127.0.0.1 --port 5173 --strictPort
```

打开 `http://localhost:5173`。浏览器请求 `/api/v1`，Vite 将 `/api` 代理至 `http://localhost:8080`。前后端端口改变时同时检查代理、邮件链接和测试 URL。

## 6. 确认启动成功

另开终端执行：

```powershell
$apiBase = 'http://localhost:8080/api/v1'
$seats = Invoke-RestMethod "$apiBase/seats?pageSize=1"
if ($seats.code -ne '00000') { throw $seats.message }
$loginBody = @{ userNo = 'A000001'; password = 'password' } | ConvertTo-Json
$login = Invoke-RestMethod "$apiBase/auth/login" -Method Post -ContentType 'application/json' -Body $loginBody
if ($login.code -ne '00000') { throw $login.message }
Invoke-WebRequest 'http://localhost:5173' -UseBasicParsing | Select-Object StatusCode
```

新建开发库提供以下账号：

| 角色 | 账号 | 密码 |
| --- | --- | --- |
| 管理员 | `A000001` | `password` |
| 学生 | `S202401001` | `password` |

这些是开发种子账号。种子数据中的预约和邮件令牌使用 2026-05 的固定日期，不代表当前可操作的预约；运行真实 API/浏览器测试会修改数据，见[测试指南](testing.md)。

## 停止和排错

前后端分别按 `Ctrl+C`。仓库根目录执行 `docker compose stop db mailpit` 可保留数据停止基础设施。

后端不能连接数据库时，核对后端终端的 DB_* 与 `.env` 一致、数据库健康、已有卷原密码未被误改。端口冲突、邮件链接、依赖下载和容器排错见[部署指南](deployment.md#故障排查)。
