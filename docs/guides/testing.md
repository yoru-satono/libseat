# 测试指南

核对日期：2026-11-19；代码基线：`7a0db25`。

## 测试层次与数据影响

| 层次 | 入口 | 依赖与数据影响 |
| --- | --- | --- |
| 后端单元 / MVC 测试 | `backend/src/test/java/com/libseat/service`、`controller`、`common`、`exception` | 主要使用 mock；MVC 测试核对参数、权限和响应 |
| 后端仓储 / 流程集成 | `backend/src/test/java/com/libseat/repository` | Testcontainers PostgreSQL 17，初始化 schema；不使用开发 Compose 数据库 |
| 前端单元 / 组件 | `frontend/src/**/__tests__` | Vitest、jsdom、Vue Test Utils，API mock |
| 真实 API | `test/tests` | 需要已启动的后端、种子数据、部分用例需要 Mailpit；会修改真实数据 |
| 真实浏览器 | `frontend/e2e` | Chromium、前端、后端、种子管理员和可用 SMTP；会创建并修改真实数据 |

RepositoryTestBase 使用事务回滚；BookingWorkflowIntegrationTest 与 BusinessErrorRegressionIntegrationTest 显式使用 `Propagation.NOT_SUPPORTED`，自行建立提交事务并在 `@AfterEach` 清理。不能将全部后端测试描述成“每个方法自动回滚”。

API 与浏览器测试不是只读验收。它们包括修改账号、通知、规则、审核、创建预约与候补等操作；部分数据不会逐条恢复。请使用可以重建的专用测试数据库，按 API → 浏览器顺序串行运行，必要时在两轮之间重新创建测试数据，避免两套测试相互干扰。

## 后端

在 `backend` 目录运行，Docker 引擎保持开启：

```powershell
mvn test
mvn test '-Dtest=ReservationServiceTest'
mvn test '-Dtest=BookingWorkflowIntegrationTest,BusinessErrorRegressionIntegrationTest'
mvn package
```

TestcontainersConfig 使用 `postgres:17-alpine` 和 classpath 中的 `db/init/01_schema.sql`。测试资源由 pom.xml 将 `backend/sql` 映射到 `db`，并不自动导入开发 `02_seed.sql`。测试关闭 Spring Compose 自动启动与调度，容器由 Testcontainers 管理。

测试报告在 `backend/target/surefire-reports`。`-DskipTests` 的构建不能作为测试通过证据。

## 前端单元测试和构建

在 `frontend` 目录运行：

```powershell
pnpm install --frozen-lockfile
pnpm run test --run
pnpm run test --run src/pages/__tests__/BusinessErrors.spec.ts
pnpm run test:coverage --run
pnpm run build
pnpm peers check
```

Vitest 配置在 vite.config.ts，入口为 `src/**/*.spec.ts`，setup 文件为 `src/test/setup.ts`。单独执行 `pnpm run test` 会进入监听模式；一次性验收使用 `--run`。

## 真实 API 测试

先按[首次启动](getting-started.md)准备独立后端、PostgreSQL 与 Mailpit。在 `test` 目录运行：

```powershell
$env:BASE_URL = 'http://localhost:8080/api/v1'
$env:MAILPIT_BASE_URL = 'http://localhost:8025'
uv sync --frozen
uv run pytest
uv run pytest tests/test_api_repairs.py
```

`BASE_URL` 包含 `/api/v1`，默认与上述值相同；`MAILPIT_BASE_URL` 指向 Mailpit 网页/API 服务。登录使用 helpers/constants.py 中的固定种子管理员与学生账号。pytest 只启动 HTTP 客户端，不会替你启动后端或重置数据库。

## 浏览器测试

前后端与 Mailpit 必须先启动；Playwright 配置没有 `webServer` 自动启动逻辑。在 `frontend` 目录运行：

```powershell
pnpm exec playwright install chromium
$env:PLAYWRIGHT_BASE_URL = 'http://localhost:5173'
$env:E2E_API_BASE_URL = 'http://localhost:8080/api/v1'
pnpm exec playwright test --retries=0
pnpm exec playwright test e2e/business-errors.spec.ts --retries=0
```

默认项目为 Desktop Chrome，超时 30 秒，`fullyParallel=false`，配置默认重试 1 次。正式记录使用 `--retries=0`，防止将重试成功误写为首次成功。部分用例单独切换为移动端视口。浏览器用例注册用户时仍会触发后端 SMTP，但当前不读取 MAILPIT_BASE_URL；该变量供 Python 邮件测试使用。

失败截图和结果在 `frontend/test-results`，报告在 `frontend/playwright-report`；这些产物不提交。E2E helper 创建用户时使用种子管理员将其激活，所以测试库必须包含管理员账号。

## 数据隔离与清理

最稳妥的方式是在临时仓库副本中，使用独立 Compose 项目、容器名、宿主机端口和数据卷。原 Compose 的固定 container_name 会跨项目冲突，只加 `-p` 不够。

仅对这次创建、已确认可删除的测试项目执行 `docker compose -p <测试项目> ... down --volumes`。不要将删除数据卷作为现有开发库或部署库的升级步骤。测试失败时先保留日志定位，结束后停止自己启动的后端与前端，再清理专用容器和数据。

## 本轮文档验收

2026-11-19 在 Windows / PowerShell、JDK 25.0.3、Maven 3.9.16、Node 24.18.0、pnpm 11.16.0、Docker 29.9.3、Compose 5.7.1 环境执行。使用代码基线的临时独立副本、项目 `libseat-docs-smoke`、独立容器和数据库卷；PostgreSQL 17 实际镜像版本为 17.12。为避免历史 seed 被定时修改，冒烟环境显式关闭调度，未验证调度实际周期。

| 检查 | 本轮结果 |
| --- | --- |
| 首次依赖安装 | 独立 frontend 执行 pnpm install --frozen-lockfile 成功 |
| 后端本地构建与启动 | backend 执行 mvn -o package -DskipTests、mvn -o spring-boot:run 成功；使用本机缓存，没有执行完整测试 |
| 前端生产构建与类型检查 | pnpm run build 成功；Vite 8.0.12 |
| 原前端 Dockerfile | Node 22 → Nginx 多阶段构建成功 |
| 原后端 Dockerfile | Maven Central 下载 parent 返回 403，未通过；运行验证采用缓存构建 jar 与等效运行阶段临时镜像，详见已知问题 |
| 开发模式 HTTP | 后端 18088、Vite 15189：管理员登录、读取本人角色、座位列表、SPA 路径和 API 代理成功 |
| 容器模式 HTTP | backend 18089、Nginx 18099：相同检查成功；数据库映射 15439、Mailpit 11039/18039 |
| Chromium 冒烟 | 开发与容器各验证座位卡片渲染、登录、管理员仪表盘；两种模式均无 pageerror |
| SMTP | 新用户注册成功，Mailpit 收到激活邮件 |
| 备份与迁移 | pg_dump 自定义格式生成并复制成功，pg_restore --list 可读；迁移脚本在临时库连续执行两次成功 |
| 结构和契约 | 数据库 10 表、9 个 ENUM；接口文档与控制器 58 个路由逐项一致；20 个请求和 14 个响应 DTO 字段完整 |
| 文档与归档 | 本地链接/标题锚点、旧路径、基线标识与 PowerShell 代码块语法检查通过；11 份归档正文差异限于标识与路径，两份 PDF 哈希一致 |

针对性 HTTP 探针复现了空字段更新和并发待审申请问题；并发错误登录的对照未出现计数丢失，证据及状态见[已知问题](../reference/known-issues.md)。Chromium 脚本初次误选桌面隐藏的移动标题，修正为实际座位卡片后通过；该失败属于探针定位错误。

本轮没有运行完整 Maven、Vitest、pytest 或 Playwright 业务回归，也没有将历史通过数量作为本轮结果。历史测试数量仅保留在[历史报告](../README.md#历史材料)。验收结束后停止本轮前后端进程并删除专用 Compose 容器、网络与临时数据卷。
