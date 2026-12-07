# 后端架构

2026-11-26 补充核对：资料修改申请的提交锁和数据库唯一索引已加入；下列 V1 基线标识保留。

核对日期：2026-11-25；业务基线：`7a0db25`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。业务写入与分析读取使用独立连接和权限。

## 请求与分层

后端使用 Java 25、Spring Boot 4.0.6、Spring Security、Spring Data JPA、PostgreSQL 17。入口为 `com.libseat.LibseatServerApplication`。应用 context 为 `/api`，控制器映射从 `/v1` 开始。

```mermaid
flowchart LR
    Client[浏览器 / API 客户端] --> Filter[JWT Filter 与 Security]
    Filter --> Controller[8 个业务 Controller]
    Controller --> Service[事务 Service]
    Service --> Repository[JPA Repository / Specification]
    Repository --> DB[(PostgreSQL)]
    Service --> Mail[同步 SMTP 邮件]
    Scheduler[定时任务] --> Service
    Filter --> Analytics[AnalyticsController / AnalyticsService]
    Analytics --> ReadOnly[独立只读 JdbcTemplate 事务]
    ReadOnly --> Warehouse[(分析 PostgreSQL DIM / DWS / ADS / 元数据视图)]
    Airflow[Airflow / Python / dbt] --> Warehouse
```

| 包 | 职责 |
| --- | --- |
| `controller` / `dto` | 9 个控制器、60 个方法/路径组合：58 个业务接口及 2 个分析接口；分析 Map 响应无新增 Java DTO |
| `service` | 预约、候补、账号、审核、座位、图书馆、通知、JWT、邮件、Excel，以及独立分析读取 |
| `repository` | JPA 查询、动态筛选、悲观锁查询 |
| `entity` | 业务库 10 张表的映射和状态枚举；分析库不由这些 JPA 实体管理 |
| `common` | Result、ErrorCode、Pages、AccountPolicy、BusinessTime、BookingLocks |
| `security` / `config` | JWT、权限、CORS、BCrypt、时钟和调度开关 |
| `scheduler` | 分批发现到期对象并调用逐项事务处理 |
| `ai` | AI0 聊天、AI1 业务工具、AI2 权限知识库、AI3 确认操作、AI4 运营助手；17 个 AI 接口，当前共 77 个 |

源码统一位于 `backend/src/main/java/com/libseat`；数据库结构见[数据库参考](../reference/database.md)。

## 鉴权与响应

JwtAuthenticationFilter 验签，拒绝 refresh token 作为 access token，通过用户 ID 读取数据库，检查账号并从当前数据库角色构造 SecurityContext；角色变更不完全依赖 JWT 中旧 role claim。

SecurityConfig 公开七个认证入口及 GET 座位/图书馆；logout 仍需认证。座位 POST/PUT/DELETE 和全部 `/v1/admin/**` 仅 ADMIN，其他接口需登录。没有 session，禁用 CSRF；CORS 只允许 `http://localhost:[*]`，允许常见方法与凭据。同域 Nginx 代理适合当前部署。

Result 包含 code、message、data、timestamp，成功码 00000。过滤器鉴权错误与 ControllerAdvice 处理的异常通常仍为 HTTP 200；Excel 成功直接返回字节。错误、schema 和调用约定以[接口契约](../reference/api.md)为准。

## 请求与生成语言

安全过滤器和 MVC 共用 `Accept-Language` 解析规则，将支持的语言范围映射为 `zh-CN` 或 `en-US`，缺失或无匹配时使用中文。业务码和结构化原因稳定，消息和校验文案按请求语言解析。普通请求结束后恢复原线程语言上下文。AI 流式回调、工具执行与后台周报显式携带生成语言。

通知按收件人的账号偏好生成，未设置时使用中文。账号邮件优先使用收件人偏好，缺少偏好时沿用请求语言。Excel 按请求语言生成。周报将创建时的语言随任务保存，后台生成和 PDF 下载都使用该语言。已有业务库的语言偏好及周报语言由 [i18n 迁移](../../backend/sql/migrations/20261201_i18n.sql)补齐。

## 事务和锁

预约写入使用 Spring 事务，BookingLocks 先锁用户再锁座位并刷新实体；同一用户的额度写入与同一座位的冲突检查由此串行化。修改已有预约时再刷新该预约的悲观写锁，签退、续约、取消、调度共享这一入口。

候补加入、取消和转换按用户→座位顺序；通知队列主要以座位锁串行，过期处理采用座位→候补记录。释放前 flush 预约或候补状态，随后在相同事务中计算下一位。ReservationService 与 WaitlistService 相互调用，其中到 ReservationService 的注入使用 `@Lazy` 解除依赖环。

资料修改申请提交先锁定并刷新用户，再检查同字段待审、读取旧值并保存；数据库 uq_user_change_requests_pending 部分唯一索引兜底，只有该索引冲突被映射为同字段待审 A0400。审批先锁申请人，再以 PESSIMISTIC_WRITE 刷新申请，锁后再次检查 PENDING；两条路径保持用户→申请的锁顺序。邮件令牌消费先锁用户、刷新用户和令牌、再次验证有效性，改邮箱也先锁用户。管理员直接编辑用户等其他入口没有同样的显式锁协议，不能推广这些保障。

大多数业务 Service 声明只读事务，写方法单独标注 `@Transactional`；分析服务使用单独 TransactionTemplate，见下节。AuthService.login 使用 `noRollbackFor=BusinessException.class` 保留失败计数和锁定通知，且 UserRepository.findByUserNo 本身带 PESSIMISTIC_WRITE 锁，不能只看 Service 中有无 lockById 判断登录是否加锁。Notification 与审计通常在业务事务内写库。

邮件通过 JavaMailSender 同步发送，不使用消息队列或 outbox；SMTP 外部副作用与数据库提交不能保证原子一致。邮件故障可导致业务事务回滚，邮件已发出后数据库失败仍可能出现不可用链接。

## 独立运营分析读取

AnalyticsFacade 按启动配置统一选择 online/offline，连接看板、AI 工具和周报；不进行故障回退。在线内核使用独立只读业务库身份及 Hikari 池（2连接、等待1秒、事务/语句5秒、并发许可5），每次响应在一个 REPEATABLE READ 快照中计算，固定 asOf；两期及逐馆结果共用快照。Metadata/Period/Comparison 类型集中于 analytics.online，来源为 BUSINESS_DB。旧 AnalyticsService 在 offline 模式继续服务。升级与隔离验证见[在线接入指南](../guides/online-analytics.md)。以下旧数仓配置仅适用于 offline。

AnalyticsConfig 默认关闭；启用时创建 `defaultCandidate=false` 的 Hikari 连接池与 DataSourceTransactionManager，保留 Boot 原业务数据源及 JPA 自动配置。池最多 2 连接、最小空闲 0，连接超时 3 秒；启动时不要求分析库立即在线。配置入口见[配置参考](../reference/configuration.md#分析连接与数据平台配置)。

AnalyticsService 每次响应使用只读 REPEATABLE READ 事务（10 秒超时），通过 JdbcTemplate 读取维度、日/小时汇总和脱敏元数据视图，使汇总、每日、小时与发布记录属于同一查询快照。跨日发布批次仍可能不同，不能宣称为统一源历史状态。没有分析库 JPA 实体或业务写入接口。

管理员读取 `/v1/admin/analytics/filters` 和 `/dashboard`；关闭功能或分析连接异常返回 C0002，不回退业务库、不改变业务读写路径。只读账号只获所需关系权限；owner、采集、建模、编排和应用身份分离。指标契约见[数据平台](../../data-platform/docs/metrics.md)，完整 JSON 字段见[接口契约](../reference/api.md#管理员运营分析)。

## 时间和调度

BusinessTime 依赖 Clock Bean，默认 Asia/Shanghai；服务测试可替换 Clock。预约使用 LocalDate/LocalTime，动作时间采用 OffsetDateTime 并截断至微秒；JWT 过期判断使用系统毫秒时间。Result.timestamp 使用独立的系统 OffsetDateTime，不应据此推断业务时钟测试时间。

ReservationScheduler 每 5 分钟处理预约、每分钟处理候补、每天 03:00 清理已过期且未使用的邮件令牌。前两类先读取 ID，再逐项调用事务服务并捕获日志，单条失败不阻断后续。`app.scheduling.enabled=false` 关闭全部调度。状态边界与延迟见[业务规则](../reference/business-rules.md)。

该开关仅指 Spring 业务调度，不控制 Airflow。数据平台另由 `libseat_offline_daily` 在上海 03:30 执行采集→对账/修复→建模发布→确认结果。M3 演示关闭业务调度但运行 Airflow；停止、补算和恢复见[M3 协议](../../data-platform/docs/m3-orchestration.md)。

## 持久化与运行

Hibernate `ddl-auto=none`，没有 Flyway/Liquibase；空库初始化与已有库升级分别由 SQL 和人工操作完成。数据库约束没有时间区间排他约束，API 冲突保证依赖所有写入遵守锁协议；直接 SQL 写入需要自行保持一致性。

Spring 默认 Open EntityManager in View 仍启用，部分 DTO 映射会读取 LAZY 关联；不要在不了解调用路径时关闭它。分页上限 100；导出只取前 5001 条检测是否超过 5000，再用 Apache POI 内存生成 XLSX。

开发 profile 可自动启动 Compose，但[首次启动指南](../guides/getting-started.md)采用手动基础设施加显式禁用自动管理。镜像采用 Maven/JDK 25 构建、Temurin 25 JRE 运行，运行用户为 libseat。配置与部署限制见[配置参考](../reference/configuration.md)、[部署指南](../guides/deployment.md)。

## AI5 周报与导出

`ai.report` 将手动周报与聊天分离。AiAnalyticsTools.report 在统一入口选择的分析 REPEATABLE_READ 只读事务内采集两周五项指标、每日事实及馆名，online 保存统一截止时间，offline 保存发布批次；释放事务后由 ReportContent 构造版本化事实。AiReportWriter 只依赖通用 ChatModel，单轮请求、不注册工具，用结构化输出选择已有事实编号及允许的建议类别。服务端核验引用和适用条件并渲染文字，模型自由文本不进入报告。

AiReportService 以短业务写入保存 GENERATING 任务，后台执行，READY 保存不可变 document 和 selection；online 模板为 weekly-online-v1，旧 weekly-v1 按原证据渲染，JSONB 结构兼容，无新增表迁移；失败写安全原因，重启将遗留任务改为 INTERRUPTED。报告存于业务库 ai_reports，唯一(owner_id,request_id)实现请求幂等，单用户生成中唯一索引辅助保护；读取、下载和交付前由 AiAnalyticsAccess 检查数据库中的当前有效管理员身份及归属。分析、模型关闭时仍可读取既有快照。当前为单实例任务执行器，无分布式恢复或自动付费重试。

AiRequestLimiter 在同一实例内给聊天和周报发放共同许可，沿用每用户单项和全局并发限制。超时、取消、失败及完成只释放本次许可，不会释放较新的请求。生成期间不持有业务锁或跨网络数据库事务；周报不执行预约、管理操作或任意 SQL。

页面和 PDF 使用同一组服务端格式化指标、趋势和渲染文字。PDFBox3.0.8 按 weekly-v1 模板生成 A4、内嵌静态中文字体、完整批次附录和页码，不依赖运行时网络或系统字体；导出后再次检查访问权限。报告正文、模型原文和密钥不进入常规日志，Micrometer 记录 libseat.ai.report.requests/duration/tokens，数据库记录模型、版本、失败类型和用量。使用及迁移见[周报指南](../guides/ai-reports.md)。

## AI0 聊天与 AI1 业务查询

Spring AI 2.0.3 显式模型客户端沿用现有 Boot 4.0.6。原 DEEPSEEK_API_KEY 单密钥启用方式保持可用；增加 GEMINI_API_KEY 自动识别和 AI_PROVIDER 启动选择，详见[模型接入说明](../guides/ai-models.md)。生成不持有业务数据库事务；内存会话绑定认证用户，只保存成功的完整轮次，过期清理在会话操作时进行。

业务层只依赖 `AiGateway`。`SpringAiGateway` 接收通用 `ChatClient`，统一转换消息、流式文本和用量；`AiConfig` 负责系统提示词、通用网关和指标装配。`DeepSeekModelConfiguration` 单独创建 Spring AI `ChatModel`，封装 DeepSeek SDK、模型/地址默认值、关闭推理和禁用自动重试等专属设置。通用层不引用 DeepSeek SDK，缺失用量归一为 0，保留现有 done 的 usageKnown 语义。

GeminiModelConfiguration 通过原生 Google GenAI 模块创建模型，GeminiChatModel 在 ToolCallingAdvisor 汇总前过滤思考文本、合并同候选的可见内容和工具调用，并保留签名元数据。Google 客户端只允许一条系统消息，适配层在每次调用前按原顺序合并业务指令、知识证据和操作回执，保留对话顺序。输出用量在该边界合并候选与思考 Token；Google SDK 不进入通用网关。GeminiChatOptions 针对固定2.0.3的默认参数行为移除废弃采样字段，每轮实际请求前重新包裹，避免工具循环复制选项后恢复默认值。只创建被选中的一个 ChatModel，Google SDK 与 Spring AI 两层均关闭重试，不自动切换服务商。启动日志标记实际服务商和模型，不记录密钥、正文或思考内容。

AI1 的 AiGateway.Request 携带服务端用户 ID、成功历史与生成有效性检查。SpringAiGateway 使用 ToolCallingAdvisor 执行六个只读工具，AiToolExecution 每轮独立持有可信上下文、参数白名单、模型和工具调用预算；身份不会进入模型工具参数。AiQueryTools 以短只读事务调用原业务服务，馆级规则复用 ReservationService 的全局回退；生成和模型请求本身不持有数据库事务。

工具执行成功后产生统一 AiQueryResult，直接通过 tool_result 事件展示卡片；完整成功的文字与快照共同保存，刷新后可恢复。历史快照加入后续提示仅用于指代理解，提示词要求重新查询当前状态。模型与工具的调用次数、耗时另记指标，成功用量累计各轮。

SSE 支持总超时、客户端断连及显式取消。停止携带 requestId，旧取消不会终止新生成。仅 AI 路径的 ASYNC 继续派发放行，初始 REQUEST 仍经 JWT。前端仅在流开始前处理令牌刷新，流中断不自动重试。配置、指标和验证见 [AI 助手使用说明](../guides/ai-assistant.md)。

## AI2 权限知识检索

AI2 在工具循环外增加 KnowledgeAdvisor，每条用户消息只检索一次；使用 Spring AI OllamaEmbeddingModel 与 PgVectorStore，保持2.0.3版本。KnowledgeInfrastructure 自持独立只读连接池，不注册为业务主数据源，不改变 JPA 或分析数据源选择。资料目录明确列出发布范围，检索先按活动 generation、本轮语言、角色和全局作用域做 SQL 过滤，再选最多 5 章。中文和英文在同一代发布，各自使用独立来源 ID，章节编号一一对应。索引模型指纹包含标签、摘要、维度及切分版本。

独立 KnowledgeCli 在业务应用之外使用写账号准备新 generation，内容哈希支持增量复用，成功后原子发布。模型变化要求 rebuild，失败保留旧版，退役版本在后续同步时按一天保留期清理。来源接口只读取活动版本并再次验证角色；用户权限变化时旧会话失效。历史知识正文不传给后续模型，防止复用旧证据。服务不可用只影响知识检索，AI1 工具仍可工作。启动、维护与边界见 [AI2 使用说明](../guides/ai-knowledge.md)。

## AI3 确认操作

`ai.action` 提供 AiActionSelection、AiActionService 和独立控制器。准备入口仅接受真实查询结果引用和结果中的目标 UUID，身份来自认证上下文；日期和时段由查询快照推导，固定目标及哈希写入业务库 ai_actions。模型只有 prepareReservation/prepareCancellation 两个准备工具，不能调用实际确认。用户点击查询卡片也走相同校验。创建前预检复用 ReservationService.validateCreateReservation，与正式创建共享原有校验方法，不新增另一套规则。

确认请求只接受操作 UUID，不接受业务参数。AiActionService 显式使用原 JPA transactionManager，JdbcTemplate 与 ReservationService 共享业务事务和连接。加锁顺序为用户→操作记录→座位→原业务预约；原服务再次获取用户/座位锁时复用同事务锁。执行前刷新目标和业务状态，严格到期判断，拒绝座位信息变化；创建、取消及通知仍调用原服务。成功回执与业务写入同事务提交，回执写失败则全部回滚。业务异常在原事务回滚后另开事务记录 FAILED，再次加锁检查终态，不能覆盖并发成功回执。系统异常保留 PENDING 供同 id 回读/重试。

部分唯一索引保证同用户同会话最多一个 PENDING。准备新目标、主动关闭、删除对话或访问范围变化会关闭待确认项；过期以服务端 Clock 判定，无需后台清理调度。记录包含来源关联、目标、有效期、错误或结果，不复制完整聊天内容。历史列表投影过期/权限状态，独立读取和确认时落库；目前不自动清理操作历史。

SSE 的 action_proposed 传递已完整持久化的操作卡，停止/失败的本轮聊天不撤销该卡。前端操作状态独立于模型生成，丢失确认响应后读取同一操作；终态不被延迟的 PENDING 事件覆盖。后端重启后可凭前端保存的最近操作 ID 恢复该条回执。会话本身仍是内存状态。接口和手动迁移见 [AI3 使用说明](../guides/ai-actions.md)。

## AI4 管理员运营助手

AiAnalyticsController 提供 `/v1/admin/ai`，会话用途 PERSONAL/ANALYTICS 在创建时绑定，不由消息参数变更。入口、原聊天入口和服务检查用途，不能交叉读写；运营模式仅注册四个白名单分析工具，个人模式不包含它们。运营工具复用 AnalyticsService.readSnapshot，独立只读 REPEATABLE READ、10秒超时，每次比较把两期及逐馆数据放在一个事务内。指标公式复用 AnalyticsService.metrics；差值、百分点、相对变化和稳定并列排名由程序计算。

AiAnalyticsAccess 用业务 JdbcTemplate 直接查询当前账号角色与登录限制，避免实体缓存延迟；工具执行前后和每个输出块交付前均检查。生成期间发现降权会取消并移除该用户运营会话。没有跨业务库与分析库的长事务，不在模型网络等待时持有分析快照；分析故障不回退业务库。

完整趋势和发布证据通过既有 tool_result 事件与成功历史保存；模型使用的响应和历史副本移除每日点、批次列表及冗长缺失日期，只保留摘要和比较事实。运营模型文本先缓冲，取得工具结果时由 AiAnalyticsAnswer 根据事实生成最终数值说明再发送 delta，成功历史也保存这份说明，防止模型改写分母、排除原因或时区；无工具结果的追问和口径解释仍使用模型文本。前端 SSE 单事件上限为524288个JavaScript字符，逐事件计量；不再把同一网络包的多事件总长度当作单事件大小。现有 PERSONAL 请求构造器、聊天数据和 API 保持兼容。配置、比较边界和操作说明见 [AI4 指南](../guides/ai-analytics.md)。

## 验证入口

Service / Controller 单元测试、RepositoryTestBase 的仓储测试，以及独立提交事务的 BookingWorkflowIntegrationTest、BusinessErrorRegressionIntegrationTest 分别覆盖规则、契约与并发流程。运行方式及隔离要求见[测试指南](../guides/testing.md)。

分析控制器和服务有独立单元检查；AnalyticsIsolationTest 用真实 PostgreSQL 核对分析连接不可用时业务 JPA 仍正常，专用 M3 验证器覆盖真实编排、只读权限及前后端查询。历史通过结果与本次文档静态核对分别记录，不把打包成功当作集成测试通过。

通知模板、系统取消类型和 AI 错误元数据支持读取时翻译，字段与升级步骤见 i18n 指南。原始文案继续保存，未知元数据回退原文；周报和邮件仍固定生成语言。
