# LibSeat ASP.NET Core

LibSeat 的 .NET 10 后端。支持账号和邮件流程、馆座查询、预约和候补、站内通知，以及管理员的用户、馆座、预约、资料审核、系统规则和审计操作。本人和管理员可将预约记录导出为 Excel。在线分析支持八项指标、周期比较、馆级排名、候补过程及明细下钻。个人 AI 助手支持 DeepSeek 和 Gemini，可查询馆座、规则及本人的预约和候补。路径参数使用标准的带连字符 UUID。同一套 HTTP 契约用例对照 Java `86ea67f` 和 ASP.NET Core 两套实现。

后端项目文件为 `backend/LibSeat.Api.csproj`。源码和嵌入资源位于 `backend/src/`，启动入口为 `backend/src/Program.cs`。`Accounts` 管理账号、个人资料和邮件，`Catalog` 管理馆座，`Reservations` 管理预约、候补和导出，`Rules`、`Notifications`、`Audit` 和 `Analytics` 分别维护规则、通知、审计和分析。管理员接口随所属业务模块放置。`Ai` 下按对话、模型接入、操作、运营助手、知识库和周报划分，共用的 HTTP 和数据库、时区代码分别在 `Http` 和 `Infrastructure`。

## 容器安装

选择 Java 或 .NET 作为同一份 Vue 前端的 API 上游。首次安装、管理员初始化、功能开关和备份步骤见 [容器安装指南](deploy/install.md)。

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
  AI_ENABLED=false \
  Jwt__Secret="$(openssl rand -base64 32)" Jwt__AccessTokenExpirationSeconds=8 Jwt__RefreshTokenExpirationSeconds=20 \
  Reservations__ExpiryEnabled=false Waitlists__ExpiryEnabled=false \
  Mail__Host=127.0.0.1 Mail__Port=11025 Mail__StartTls=false Mail__CleanupEnabled=false \
  Mail__FrontendBaseUrl=http://localhost:15172 \
  dotnet run --project backend/LibSeat.Api.csproj --no-build -- --urls http://127.0.0.1:18082
```

以上是契约测试专用的短令牌期限。常规运行时 .NET 默认为 7200 秒访问令牌和 604800 秒刷新令牌。每套部署使用自己的签名密钥。预约和候补到期任务默认启用，启动后各扫描一次，每轮结束后分别等待五分钟和一分钟。

部署时通过 `Mail__Host`、`Mail__Port`、`Mail__Username`、`Mail__Password` 配置 SMTP，通过 `Mail__From` 和 `Mail__FrontendBaseUrl` 配置发件人和邮件链接的前端地址。SMTP 默认使用端口 587 并要求 STARTTLS，`Mail__TokenExpiryHours` 默认 24。令牌清理默认每天上海时间 03:00 运行。.NET 在 SMTP 故障时回滚本次改动。密码重置请求仍返回通用成功响应，发送失败会写入服务日志。

## 运行契约测试

本地和 GitHub Actions 使用同一个入口。先安装 .NET 10 SDK 与 ASP.NET Core 10.0.16 或更新的 .NET 10 运行时、JDK 25、Maven、Node 24、uv 与 Python 3.14、Docker Compose 和 Poppler，并在固定版本的 Vue 工作区运行 `pnpm install --frozen-lockfile` 和 `pnpm exec playwright install chromium`。如仓库位置不同，设置 `LIBSEAT_BASELINE_DIR`。

```sh
scripts/regression.sh java
scripts/regression.sh dotnet
# 或者在一个本地临时环境中依次对照两个后端
scripts/regression.sh both
```

入口创建临时数据库、Mailpit、模型替身和知识夹具，运行 HTTP 契约、Vue 浏览器、报告重启恢复、旧业务库升级和容器首装检查。.NET 任务还运行预约、分析和 AI 固定夹具。日志目录由脚本打印，也可用 `LIBSEAT_REGRESSION_LOG_DIR` 指定。CI 为每个后端上传各自日志，并列出条件性跳过的原因。[GitHub Actions 工作流](.github/workflows/contracts.yml)

共享 HTTP 契约维护在 [test/tests](test/tests)，浏览器验收维护在 [test/browser](test/browser)。新装及契约库使用 [业务初始化 SQL](backend/sql/init/01_schema.sql)，契约库另载入开发种子数据。已有业务库使用 [迁移脚本](backend/sql/migrations)。修改这些契约或 SQL 时，同步对照 Java `86ea67f`；更新基线版本时同时更新安装入口、回归入口和 CI 检出版本。

以下命令适用于已手工启动的测试环境。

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

## 启用在线分析

在线分析默认关闭。启用时由业务库所有者执行 [只读授权脚本](backend/sql/analytics/01_reader.sql)，创建独立登录并授予 `libseat_analytics_reader`。在 .NET 启动配置中设置 `Analytics__Enabled=true` 和 `ConnectionStrings__Analytics`，连接字符串指向当前业务库并使用该独立登录。连接池按需连接。可通过 `Analytics__SmallSampleThreshold` 设置排名和趋势事实的小样本阈值，默认 20。

在临时契约环境中，可为 Java、.NET 和固定时钟数据库配置同一个测试登录。

```sh
export LIBSEAT_CONTRACT_READER_PASSWORD="$(openssl rand -hex 24)"
docker compose -f compose.contract.yml --profile fixed-clock up -d --wait
for backend in java dotnet fixed-clock; do
  container="libseat-contract-${backend}-db"
  docker exec -i "$container" psql -U libseat -d libseat -Xq -v ON_ERROR_STOP=1 \
    < backend/sql/analytics/01_reader.sql
  docker exec -i -e LIBSEAT_CONTRACT_READER_PASSWORD "$container" \
    psql -U libseat -d libseat -Xq -v ON_ERROR_STOP=1 <<'SQL'
\getenv password LIBSEAT_CONTRACT_READER_PASSWORD
CREATE ROLE libseat_contract_reader LOGIN PASSWORD :'password';
GRANT libseat_analytics_reader TO libseat_contract_reader;
SQL
done
```

在前面的 Java 启动命令中改用 `ANALYTICS_ENABLED=true`，并设置 `ANALYTICS_URL=jdbc:postgresql://127.0.0.1:15441/libseat`、`ANALYTICS_USER=libseat_contract_reader` 和 `ANALYTICS_PASSWORD="$LIBSEAT_CONTRACT_READER_PASSWORD"`。在 .NET 启动命令中设置 `Analytics__Enabled=true` 和 `ConnectionStrings__Analytics="Host=127.0.0.1;Port=15442;Database=libseat;Username=libseat_contract_reader;Password=$LIBSEAT_CONTRACT_READER_PASSWORD"`。

设置 `LIBSEAT_ANALYTICS_ENABLED=true` 后运行契约测试，覆盖已启用的接口、权限变化和故障恢复。分析固定时钟用例通过 `dotnet run --project test/AnalyticsChecks/AnalyticsChecks.csproj` 验证，夹具及原始预期取自 Java 基线的 `test/fixtures/analytics`。预约和分析两套固定时钟用例共用 `15443`，依次运行。

## 启用个人 AI 助手

通过部署环境配置 `DEEPSEEK_API_KEY` 或 `GEMINI_API_KEY`。配置两把密钥时默认使用 DeepSeek，可用 `AI_PROVIDER=gemini` 明确选择 Gemini。没有密钥时默认关闭，`AI_ENABLED=false` 可显式关闭。默认模型为 `deepseek-flash` 和 `gemini-3.5-flash-lite`，可分别通过 `DEEPSEEK_MODEL` 和 `GEMINI_MODEL` 覆盖。Gemini 默认以 `MINIMAL` 思考级别运行，可通过 `GEMINI_THINKING_LEVEL` 调整。会话保存在进程内，空闲 30 分钟后过期，最多保留最近 10 轮完整对话。生成超时默认 60 秒。

契约测试使用本机模型替身。启动替身后，在两套后端的启动命令中将 `AI_ENABLED=false` 改为以下配置，Java 保留 `AI_KNOWLEDGE_ENABLED=false`。

```sh
python3 test/ai/model_stub.py 18090
```

```sh
AI_ENABLED=true AI_PROVIDER=deepseek DEEPSEEK_API_KEY=local-fixture \
  DEEPSEEK_BASE_URL=http://127.0.0.1:18090 AI_TIMEOUT=6s
```

运行契约测试时增加 `LIBSEAT_AI_CONTRACT_ENABLED=true`。可另起一个 .NET 进程，将对应模型配置替换为 `AI_PROVIDER=gemini`、`GEMINI_API_KEY=local-fixture` 和 `GEMINI_BASE_URL=http://127.0.0.1:18090`，监听 `18085`，并用 `LIBSEAT_DOTNET_GEMINI_BASE_URL=http://127.0.0.1:18085/api/v1` 启用 Gemini 协议用例。运行 `dotnet run --project test/AiChecks/AiChecks.csproj` 可验证会话上限、过期、角色变化和历史保留。

## 启用预约确认

个人助手可以根据真实的空位和本人预约查询准备确认卡。卡片等待确认五分钟，从用户点击时才重查条件并提交预约或取消。连接中断时可用同一个操作编号读取回执或继续确认。

新库的初始化脚本已包含所需表。已有业务库在启动阶段 12 后端前执行 [预约操作迁移](backend/sql/migrations/20261126_ai_actions.sql)。脚本可重复执行，应用到业务库。

启动模型替身后，运行契约测试时增加 `LIBSEAT_AI_ACTION_CONTRACT_ENABLED=true`，验证预约和取消、并发确认及回执写入故障回滚。

## 启用管理员运营助手

同时启用在线分析和 AI 聊天后，管理员可从 Vue 的 `/admin/ai` 入口查询指标、周期比较、馆级排名、候补过程与趋势。运营助手使用同一套在线分析只读连接，但有独立于个人助手的会话。数字正文与结果卡片来自服务端已验证的查询，切换账号或失去管理员权限后会停止交付运营结果。

使用同一模型替身和在线分析夹具，运行契约测试时增加 `LIBSEAT_AI_ANALYTICS_CONTRACT_ENABLED=true`。可启动一套关闭分析、保留 AI 的 .NET 后端，并用 `LIBSEAT_AI_ANALYTICS_DISABLED_BASE_URL` 指向其 `/api/v1`，验证禁用时的错误与会话恢复。

## 启用运营周报

同时启用 AI 聊天和在线分析后，管理员可从 `/admin/ai/reports` 生成已结束周的报告。请求编号可用于恢复同一次生成，报告和 PDF 使用首次选择的语言。当前格式的已保存报告在生成服务关闭后仍可打开和导出。每个业务库运行一个后端实例，重启会将遗留的生成任务标为 `INTERRUPTED`。

新库已包含周报表。已有业务库先核对并应用 [周报表迁移](backend/sql/migrations/20261127_ai_reports.sql) 和 [语言字段迁移](backend/sql/migrations/20261201_i18n.sql)。启用周报还需要 [候补过程迁移](backend/sql/migrations/20261207_waitlist_process.sql)、[分析索引迁移](backend/sql/migrations/20261207_online_analytics_indexes.sql) 与在线分析只读授权。迁移在业务库执行，保留现有报告。

运行模型替身和分析夹具后，用 `LIBSEAT_AI_REPORT_CONTRACT_ENABLED=true` 启用报告契约。PDF 契约使用 Poppler 的 `pdfinfo`、`pdffonts` 和 `pdftotext`，覆盖 Java 保存的中英文快照。

## 启用双语规则知识库

知识库默认关闭。启用后，助手按请求语言和当前用户角色检索资料，为回复附上可打开的站内来源。来源页校验活动内容版本和访问权限，超时或服务故障时仍可查询实时馆座规则和个人记录。

在创建本地知识库前生成两把独立凭据，并妥善保存供后续启动使用。以下命令启动独立 pgvector 与 Ollama，并将首个双语索引发布到 pgvector。

```sh
export AI_KNOWLEDGE_DB_PASSWORD="$(openssl rand -hex 24)"
export AI_KNOWLEDGE_READER_PASSWORD="$(openssl rand -hex 24)"
docker compose -f compose.knowledge.yml --profile ollama up -d --wait
docker exec libseat-ollama ollama pull bge-m3:567m
dotnet run --project tools/KnowledgeIndex -- sync
```

使用 Gemini 嵌入时设置 `AI_EMBEDDING_PROVIDER=gemini` 和 `GEMINI_API_KEY`，启动 Compose 时省略 `--profile ollama`，再运行同一个同步命令。默认模型为 `gemini-embedding-001`。发布端与 .NET 应用采用相同的服务商和模型，聊天模型仍由 `AI_PROVIDER` 单独选择。Gemini 嵌入会将目录资料和检索问题发给 Gemini API。

在 .NET 应用进程设置 `AI_KNOWLEDGE_ENABLED=true` 和 `AI_KNOWLEDGE_READER_PASSWORD`。写账号凭据 `AI_KNOWLEDGE_DB_PASSWORD` 由 Compose 和同步进程使用。知识库默认地址为 `postgresql://localhost:55432/libseat_knowledge`，可用 `AI_KNOWLEDGE_URL` 覆盖，也接受 Java 的 `jdbc:postgresql://` 地址。默认读取账号为 `knowledge_reader`，同步账号为 `knowledge_owner`。`OLLAMA_BASE_URL` 默认 `http://localhost:11434`，`GEMINI_BASE_URL` 可覆盖 Gemini 地址。检索默认 12 秒，相似度阈值为 0.45，可分别用 `AI_KNOWLEDGE_TIMEOUT`（例如 `12s`）和 `AI_KNOWLEDGE_THRESHOLD` 设置。

修改 [双语目录和 Markdown](backend/src/Ai/Knowledge/Corpus) 后运行 `sync`，未变片段会复用现有向量。切换嵌入服务商、模型或切分算法后运行 `dotnet run --project tools/KnowledgeIndex -- rebuild`。新索引准备完整后才切换活动版本，旧来源链接在切换后按活动内容版本校验。常规停止使用 `docker compose -f compose.knowledge.yml --profile ollama stop`，保留资料索引和模型卷。

双后端测试使用独立的空知识库。在模型替身监听 `18090` 时，以 `OLLAMA_BASE_URL=http://127.0.0.1:18090` 运行 `sync`。在两套后端配置同一知识库、同一替身地址、`AI_KNOWLEDGE_ENABLED=true` 和 `AI_KNOWLEDGE_TIMEOUT=1s`，Java 将读取账号的密码传入其 `AI_KNOWLEDGE_DB_PASSWORD`。运行 pytest 时增加 `LIBSEAT_KNOWLEDGE_CONTRACT_ENABLED=true`。可用 `LIBSEAT_KNOWLEDGE_DISABLED_BASE_URL` 和 `LIBSEAT_KNOWLEDGE_OFFLINE_BASE_URL` 指定关闭知识库和连接不到知识库的备用 API 实例。

索引写入检查使用单独创建的 `libseat_knowledge_checks` 数据库。以写账号执行 [知识库建表 SQL](backend/sql/knowledge/01_knowledge.sql)，为 `knowledge_reader` 授予表的 SELECT 权限，再设置 `LIBSEAT_KNOWLEDGE_CHECKS=true`、`AI_KNOWLEDGE_ENABLED=true` 及相应连接配置，运行 `dotnet run --project test/AiChecks`。验证真实嵌入时用 `dotnet run --project test/AiChecks -- --embedding-probe`，探针仅发送两条公开示例文本。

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
| `node test/browser/analytics-exploration-smoke.mjs` | 启用分析后验证看板筛选、比较、排名、两类 CSV 和明细下钻 |
| `node test/browser/ai-chat-smoke.mjs` | 使用模型替身验证增量回答、查询卡片、停止生成和刷新后恢复会话 |
| `node test/browser/ai-actions-smoke.mjs` | 验证准备预约、点击确认和刷新后恢复回执 |
| `node test/browser/ai-analytics-smoke.mjs` | 验证运营事实卡片、历史恢复和独立个人会话 |
| `node test/browser/ai-reports-smoke.mjs` | 验证周报生成、轮询、刷新后的 PDF 下载及删除 |
| `node test/browser/knowledge-smoke.mjs` | 启用知识夹具后验证来源链接、正文和过期版本提示 |

验收后按 `Ctrl+C` 停止 Vite 和后端，再运行 `docker compose -f compose.contract.yml --profile fixed-clock down` 清理本次测试数据库。
