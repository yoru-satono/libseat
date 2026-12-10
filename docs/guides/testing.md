# 测试指南

核对日期：2026-12-10；按当前工作区源码核对。历史验收结果已移至[历史验收记录](../archive/reports/testing-history.md)，不作为本次重新运行的结果。

## 测试层次与数据影响

| 层次 | 入口 | 依赖与数据影响 |
| --- | --- | --- |
| 后端单元 / MVC 测试 | `backend/src/test/java/com/libseat/service`、`controller`、`common`、`exception` | 主要使用 mock；MVC 测试核对参数、权限和响应 |
| 后端仓储 / 流程集成 | `backend/src/test/java/com/libseat/repository` | Testcontainers PostgreSQL 17，初始化 schema；不使用开发 Compose 数据库 |
| 前端单元 / 组件 | `frontend/src/**/__tests__` | Vitest、jsdom、Vue Test Utils，API mock |
| 真实 API | `test/tests` | 需要已启动的后端、种子数据、部分用例需要 Mailpit；会修改真实数据 |
| 真实浏览器 | `frontend/e2e` | Chromium、前端、后端、种子管理员和可用 SMTP；会创建并修改真实数据 |
| 在线分析集成 | `OnlineAnalyticsIntegrationTest`、`OnlineAdaptersHttpTest` | 独立 Testcontainers 业务库、只读权限、HTTP/SSE 和当前周报/PDF；需 Docker |
| 指标契约 | `test/tests/test_analytics_contract.py` | 独立固定样例，不依赖数据库或模型 |

RepositoryTestBase 使用事务回滚；BookingWorkflowIntegrationTest 与 BusinessErrorRegressionIntegrationTest 显式使用 `Propagation.NOT_SUPPORTED`，自行建立提交事务并在 `@AfterEach` 清理。不能将全部后端测试描述成“每个方法自动回滚”。

API 与浏览器测试不是只读验收。它们包括修改账号、通知、规则、审核、创建预约与候补等操作；部分数据不会逐条恢复。请使用可以重建的专用测试数据库，按 API → 浏览器顺序串行运行，必要时在两轮之间重新创建测试数据，避免两套测试相互干扰。

待审唯一索引位于业务初始化 SQL，历史验收使用全新专用库；没有历史重复数据迁移或清理脚本。已有旧卷不能仅更新应用后当作已具备完整结构。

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

## MyBatis-Plus 接入验证

2026-12-10 新增持久层原型，核心业务已切换至 Mapper，业务已使用 JDBC 事务管理器，旧 JPA 映射仍供历史测试使用。在 backend 目录执行：

```sh
mvn -B -ntp test '-Dtest=BusinessMybatisIntegrationTest,BusinessMybatisAnalyticsIntegrationTest'
```

两种上下文分别关闭和启用在线分析，各执行七项真实数据库验证。测试共享独立 PostgreSQL 17 容器，命名 libseat-test-mybatis-<后缀>，只加载 schema，不连接开发库；每项开始前清理自己的容器数据。测试关闭 Compose 自动启动、调度和 AI，不调用真实模型。

覆盖自动 CRUD/分页/字段清空、UUID 和 identity、九种原生枚举与文本枚举、JSONB、微秒时间与生成时间回读；验证 JPA、Mapper、JdbcTemplate 同事务提交和回滚，以及缓存不遮蔽 JDBC 写入。并发锁测试使用两条连接和同步信号，以 pg_stat_activity 的锁等待状态确认阻塞，再验证前一事务提交后的最新值。

本组没有替代既有预约、候补、审核和 AI 确认回归；迁移每个阶段仍需运行完整后端普通测试。真实模型与负载测试须继续保持各自显式开关关闭。源代码、完整命令和测试数量以当前运行记录为准，不累计历史报告。

## MyBatis-Plus 查询迁移验证

2026-12-10 第三阶段在 backend 目录运行：

```sh
mvn -B -ntp test '-Dtest=BusinessQueriesIntegrationTest,*ServiceTest'
```

BusinessQueriesIntegrationTest 使用独立 PostgreSQL、固定上海业务时钟，覆盖 11 个生产模型的列映射、座位筛选与相邻时段、预约详情与批量投影对比、续约和暂停状态、馆级规则、双语及历史文本、候补与 JSONB 审计，以及 5000/5001 条导出边界。

测试通过 StatementHandler.prepare 拦截器计数实际 SQL；比较少量记录与 100 条记录时的查询次数，验证座位分页不超过两次、预约不超过七次、候补和审计不超过四次。Service 单元测试验证新查询委托与原响应，不再模拟已迁走的 JPA 列表实现。数据库查询正确性由集成断言负责，不用 mock 代替真实数据验证。

现有写流程测试仍需完整执行，尤其是 AI 取消后的同事务回读。迁移没有为查询增加隐式 JPA flush；事务内尚未落库的测试夹具必须先显式 flush，不将测试适配扩展成生产自动刷写行为。

## MyBatis-Plus 核心写入验证

2026-12-10 第四阶段在 backend 目录执行：

```sh
mvn -B -ntp test '-Dtest=CoreWritePersistenceIntegrationTest,BookingWorkflowIntegrationTest,BusinessErrorRegressionIntegrationTest,ChangeRequestConsistencyIntegrationTest,AiActionIntegrationTest,*ServiceTest,GlobalExceptionHandlerTest'
```

核心服务测试改用 Row/Mapper，插入、选定字段更新和锁后重读均显式验证；测试用插入捕获仅服务于单元测试的写后回读，不模拟生产脏检查。并发审核与令牌消费的同步代理拦截实际 Mapper 初次读取，保留原屏障、独立连接、一次成功及一次拒绝断言；不再把 JPA Repository 代理注入 Mapper 字段。

CoreWritePersistenceIntegrationTest 使用独立 Testcontainers 数据库并在提交后回读：验证提前读取的 Row 快照不覆盖后续修改、账号限制清空、资料及换邮箱持久化；通过测试专属 PostgreSQL 触发器使审计或通知写入失败，确认用户编辑或预约插入整体回滚。触发器仅在测试数据库创建并在每项结束后删除。

BookingWorkflowIntegrationTest、ChangeRequestConsistencyIntegrationTest 和 AiActionIntegrationTest 继续验证额度、续约、签退、候补事件、并发审批、操作幂等及回执失败回滚。GlobalExceptionHandlerTest 使用 PostgreSQL 约束元数据验证错误映射。完整后端回归仍为阶段完成关口；真实模型和负载开关保持关闭。

## 鉴权、AI 与调度切换验证

第五阶段业务 transactionManager 为 JdbcTransactionManager。BusinessMybatisIntegrationTest 及分析启用的子类验证其绑定业务数据源、Mapper/JdbcTemplate 同连接共同回滚、锁竞争与缓存可见性，并覆盖调度 ID 条件及令牌严格过期边界。ReservationSchedulerTest 验证单项失败后的继续处理；JwtAuthenticationFilterTest 验证当前数据库角色、锁定账号、删除账号及 refresh token 拒绝。

第六阶段测试夹具统一使用 Row/Mapper 或 JDBC；FixtureRows 仅提供显式插入、更新、删除和写后回读，不跟踪对象变化。旧仓储测试保留原场景与断言，改为验证 Mapper/Wrapper。业务和 AI 并发测试使用真实提交及独立连接，不再注册测试专属 JPA 事务管理器。

定向入口：

```sh
mvn -B -ntp test '-Dtest=JwtAuthenticationFilterTest,ReservationSchedulerTest,BusinessMybatis*IntegrationTest,AiActionIntegrationTest,AiHttpIntegrationTest,BookingWorkflowIntegrationTest,BusinessErrorRegressionIntegrationTest,ChangeRequestConsistencyIntegrationTest'
```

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

失败截图和结果在 `frontend/test-results`；当前默认没有 HTML reporter，只有显式选择 HTML 报告时才生成 `frontend/playwright-report`。这些产物不提交。业务 E2E helper 创建用户时使用种子管理员将其激活，所以业务测试库必须包含管理员账号。

重置独立业务库时必须恢复 schema 中的全局规则默认行；仅 TRUNCATE 后执行 seed 会丢失这行，导致新建测试图书馆的预约返回“系统规则未配置”。浏览器用例共享种子账号时使用 `--workers=1 --retries=0`。

2026-12-11 迁移验收确认 AI4、AI5 旧 E2E 模拟数据仍沿用离线分析/旧周报契约，三种视口共六项断言失败；迁移前检出的同一批用例复现完全相同错误，相关前端源码未变。这六项未计为通过。当前在线契约的浏览器覆盖另外包含 online-analytics、analytics-exploration 和 trend-reports，不能将这些通过结果表述为完整浏览器套件全绿。

## 在线分析验证

在仓库根目录运行独立指标契约检查，不需要数据库或模型：

```sh
uv run --frozen --project test pytest test/tests/test_analytics_contract.py -q
```

在 `backend` 运行在线配置与真实数据库集成检查，后者需要 Docker，使用独立 Testcontainers 数据库：

```sh
mvn test '-Dtest=OnlineAnalyticsConfigurationTest,OnlineAnalyticsIntegrationTest,OnlineAdaptersHttpTest' -Dspring.profiles.active=prod
```

在 `frontend` 运行页面组件检查及构建：

```sh
pnpm exec vitest run src/pages/__tests__/OnlineAnalytics.spec.ts src/pages/__tests__/AnalyticsExploration.spec.ts src/pages/__tests__/AiReportsPage.spec.ts
pnpm run build
```

浏览器检查可选择 `e2e/online-analytics.spec.ts`、`e2e/analytics-exploration.spec.ts` 和 `e2e/trend-reports.spec.ts`，先按各文件的接口替身与运行条件准备前端。真实数据库、SSE 与 PDF 由后端集成测试核对；浏览器接口替身不代表真实模型验收。负载测试需要显式启用，按[整体验收指南](online-analytics-acceptance.md)执行，不在普通文档检查中启动。

## 知识库嵌入服务回归

```powershell
# 仓库根目录；HTTP 模拟 Gemini，不调用真实模型；数据库集成需要 Docker
mvn -f backend/pom.xml test '-Dtest=GeminiEmbeddingModelTest,KnowledgeStoreIntegrationTest,KnowledgeCatalogTest,KnowledgeRagGatewayTest,GeminiConfigTest' '-Dspring.profiles.active=prod'
# 命令替身检查，不启动 Docker、不编译应用、不下载模型
pwsh -NoProfile -File scripts/test-ai-knowledge.ps1
```

2026-12-10 在 Linux、Java 25、Maven 3.10.2、Docker 29.10.1、PowerShell 7.4.6 下验证以上入口。Maven 使用临时 settings 匹配现有 Central 缓存，未修改项目依赖或用户 Maven 配置。数据库检查使用独立 pgvector Testcontainers 容器；该轮 Gemini 仅调用本地 HTTP 替身，未调用真实 API；后续真实嵌入 API 验证见下节。Compose 默认只列出 vectors，启用 ollama profile 后才包含本地模型服务。

### Gemini 真实嵌入 API 验证（2026-12-10）

代码基线：`c6fd686`。环境：Linux、Java 25，使用启动进程已导出的 `GEMINI_API_KEY`；未设置 `GEMINI_BASE_URL` 或 `AI_EMBEDDING_MODEL`，因此访问 Google 默认地址并使用 `gemini-embedding-001`。密钥未打印、未写入文档或测试产物。

执行方式：通过临时 Python 驱动从已有 Surefire 测试报告读取 `java.class.path`，使用 `javac -cp <classpath> -d <临时目录> <临时目录>/GeminiLiveProbe.java` 编译临时探针，再执行 `java -cp <临时目录>:<classpath> com.libseat.ai.knowledge.GeminiLiveProbe`。探针与生产适配器处于同一 Java 包，构造 `KnowledgeProperties` 并显式选择 gemini，通过项目实际的 `GeminiEmbeddingModel` 执行以下两次调用；临时源码及编译文件执行后自动删除，没有新增常规付费测试入口。

```java
model.embed(new Document("图书馆座位预约可以在系统中取消，请按规则提前操作。"));
model.embed("如何取消图书馆的座位预约？");
```

| 检查 | 实际结果 |
| --- | --- |
| 文档嵌入 `RETRIEVAL_DOCUMENT` | 成功，1024维，归一化后范数 1.000000 |
| 问题嵌入 `RETRIEVAL_QUERY` | 成功，1024维，归一化后范数 1.000000 |
| 两个示例向量的余弦相似度 | 0.825360 |
| 探针总耗时（包含客户端构造与两次请求） | 2.22秒 |

本次确认真实 API 的鉴权、请求协议和项目适配器的向量生成及归一化正常。未启动 Ollama、未下载本地模型、未写入或重建 pgvector 索引，也未验证聊天生成、完整知识库召回、权限过滤或中英文准确率。相似度及耗时仅为该次单组示例结果，不代表召回质量或性能基线；未采集实际账单金额。

## 数据隔离与清理

最稳妥的方式是在临时仓库副本中，使用独立 Compose 项目、容器名、宿主机端口和数据卷。原 Compose 的固定 container_name 会跨项目冲突，只加 `-p` 不够。

仅对这次创建、已确认可删除的测试项目执行 `docker compose -p <测试项目> ... down --volumes`。不要将删除数据卷作为现有开发库或部署库的升级步骤。测试失败时先保留日志定位，结束后停止自己启动的后端与前端，再清理专用容器和数据。

## 文档维护检查

2026-12-10 本轮仅修改说明文档，执行本地 Markdown 文件链接与标题锚点检查、现行文档旧入口检索、源码版本及测试入口核对和 `git diff --check`，均通过。归档完整性检查确认 40 个历史章节标题及其中全部代码块保留。未执行应用构建、业务回归、数据库迁移、服务启停或模型调用；历史运行数量不计为本轮验证。

Node 启用实验性 Web Storage 导致测试环境 localStorage 不可用时，可在本次进程使用 `NODE_OPTIONS=--no-experimental-webstorage pnpm run test --run`；不需要改动应用的存储实现。
