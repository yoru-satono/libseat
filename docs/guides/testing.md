# 测试指南

中英文适配验收见[对应记录](#2026年12月2日-中英文适配验收)。各项验收记录保留实际执行日期与范围。

核对日期：2026-11-25；业务基线：`7a0db25`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。历史执行结果不代表本次重新运行。

## 2026年12月7日 在线分析第三阶段接入验收

Linux、Java 25.0.5.1、Maven 3.10.2、PostgreSQL 17.12、Node 26.14.0、Chromium 151.0.7922.34。真实 HTTP 与 PostgreSQL 验证使用独立 Testcontainers 业务库，不启动数仓或 Airflow；报告和聊天模型为替身，没有付费请求。暂停前完整后端回归为 550 项、540 通过、10 项按默认配置跳过；最终时间戳一致性及报告建议去重等调整后，针对性回归 33 项全部通过，分别记录，不把它们累加成新的全量运行。

实际命令从仓库根目录执行：

```sh
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dspring.profiles.active=prod
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dtest=OnlineAdaptersHttpTest,AiAnalyticsToolsTest,AiToolCallingTest,AnalyticsControllerTest,ReportSelectionTest -Dspring.profiles.active=prod
uv run --frozen --project test pytest test/tests/test_analytics_contract.py -q
docker compose --env-file backend/.env.example --profile prod config --quiet
cd frontend
pnpm run build
NODE_OPTIONS=--no-experimental-webstorage pnpm exec vitest run --no-file-parallelism
# 独立终端启动 pnpm exec vite preview --host 127.0.0.1 --port 4173
PLAYWRIGHT_BASE_URL=http://127.0.0.1:4173 pnpm exec playwright test --config=/tmp/libseat-phase3-playwright.config.mjs online-analytics.spec.ts --workers=1 --retries=0
```

临时 Maven settings 使用 Central 匹配本机缓存，不覆盖用户 settings。前端构建通过，21 个文件的 169 项 Vitest 通过；独立 Python 契约 67 项通过。Compose 仅执行配置解析，没有启动或升级日常服务。双语资源键与本轮修改文档的相对链接、锚点及 `git diff --check` 同时检查。

OnlineAdaptersHttpTest 的五项 HTTP 用例覆盖在线看板/比较/工具/周报摘要一致、小时按需、空记录与进行中日期、SSE 服务端数字替代模型自由数字、BUSY 原因和手动重试说明、周报终态 BUSY 不调用模型、请求幂等、存储快照不被业务更新改写、所有者与普通用户权限，以及 online 模式和关闭 AI 后旧版中文 PDF 兼容。新报告英文 PDF 读取可搜索正文并验证在线来源。实际 Spring AI 工具循环验证 BUSY 后不进入下一模型轮次和在线回调集合；个人工具及确认动作由全量回归覆盖。

KnowledgeStoreIntegrationTest 将实际双语目录同步到独立 pgvector，验证索引发布、语言过滤和管理员 ACL、更新的在线说明及章节版本；使用确定性嵌入替身。真实 Ollama 召回评测、日常知识索引同步均未执行，部署操作见[接入指南](online-analytics.md#启用顺序)。

Playwright 四组均通过，覆盖 zh-CN/en-US × 390/1440px 的看板、BUSY 手动恢复、AI 卡片、在线及旧报告、页面无横向溢出或运行时错误。浏览器接口使用固定事实，真实数据库/SSE/PDF 另由后端 HTTP 测试验证。Ubuntu 26.04 下当前 Playwright 默认下载不支持该平台，临时配置指定已安装的 Chromium，仓库未保存本机浏览器路径；截图在忽略的 `frontend/test-results/online-analytics/`。

本轮不重新执行长时间负载测试。第二阶段的分析限流与七日比较 P95 差距仍存在；本记录不表示上线性能 SLA 已通过。默认 offline，日常业务库、语言偏好、报告历史与数据卷未切换或删除。

## 2026年12月7日 在线分析第二阶段内核验收

Linux、Java 25.0.5.1、PostgreSQL 17.12、独立 Testcontainers 数据库。全量执行 `mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dspring.profiles.active=prod`，540 项中 530 通过、10 项默认跳过；随后以同一 settings 执行 `-Dtest=OnlineAnalyticsIntegrationTest,OnlineAnalyticsConfigurationTest,OnlineModeIsolationTest`，在线优化及微秒截点保护的 43 项全部通过。Python 独立契约测试仍为 67 项通过。

新增验证包括真实库黄金值、跨小时与微秒、完整父子链、只读列权限、过载与连接故障、快照建立后并发提交、交付前降权、纳秒截止时间不被 JDBC 舍入跨秒，以及 online 模式保留业务 JPA、旧适配器安全返回 C0002。

显式性能测试每组预热 60 秒、采样 300 秒，使用真实预约和取消业务服务。混合组业务 25460 次、0 错误，P95 为 10.16ms；七日比较及分析限流仍有性能差距，未记为全面通过。初次短测及中途停止的优化前负载不冒充最终性能验收。完整命令、测量结果、限制及产物位置见[在线内核指南](online-analytics-kernel.md)。公开入口切换和日常数据库升级未执行。

## 2026年12月7日 在线分析第一阶段契约验收

在 Linux、Python 3.14.4、pytest 9.0.3 环境，从仓库根目录执行：

```sh
uv run --frozen --project test pytest test/tests/test_analytics_contract.py -q
```

67 项通过。覆盖 18 个原正常快照、4 个原异常场景、9 个扩展指标快照及 9 个策略场景，并检查字段白名单、时间、父链、预期值约束及 SHA256。独立性测试把样例和校验器复制到仓库外，使用隔离解释器及标准库执行。未请求登录 fixtures，无需启动 API、数据库、Docker、dbt、Airflow 或模型。

详细结构见[独立样例说明](../../test/fixtures/analytics/README.md)。本次为[第一阶段契约交付](../archive/online-analytics-contract.md)，不代表在线查询已实现或性能目标已通过；第二阶段另行验证真实 PostgreSQL 聚合。

## 2026年12月2日 中英文适配验收

| 检查 | 环境与范围 | 结果 |
| --- | --- | --- |
| 后端常规回归 | Java 25、PostgreSQL 17、pgvector，`mvn -o -B -q test -Dspring.profiles.active=prod` | 483 项通过，9 项按默认配置跳过。覆盖双语鉴权和校验、异步 SSE、英文 Gemini 请求替身、迁移和双语周报 PDF |
| 前端 | `pnpm run build`、`pnpm exec vitest run --no-file-parallelism` | 构建和类型检查通过，157 项单测通过。中英文资源键和插值参数自动校验 |
| 浏览器 | 生产构建、独立 PostgreSQL 与 Mailpit、Chromium 147，运行 i18n、auth、business-errors、ai0、ai3、ai4、ai5 | 27 项通过，包含访客语言、账号偏好跨浏览器恢复、保存失败、语言回退及中文业务回归。另检查英文的 11 个页面在 390px 和 1440px 下无横向溢出或页面异常 |
| 业务与输出 | 在独立数据库通过 HTTP 验证用户偏好、双语预约错误、通知、中英文 Excel 及英文激活邮件 | 偏好保存与部分更新兼容。双语预约错误的业务码、原因和阈值一致。通知按收件人偏好，邮件有效期和链接正确 |
| 本地知识检索 | Ollama 0.13.0、`bge-m3:567m`、`pgvector/pgvector:pg17`，`KnowledgeCli sync` 后运行 `KnowledgeOllamaEvaluationTest` | 发布 64 章、67 个向量，两项检索用例通过。中文 Recall@5 为 39/40，英文取消规则和管理员审核检索均命中 |

本轮通过本地模型替身检查英文 AI 提示和工具描述。Ollama 仅生成本地嵌入，本轮未调用外部聊天模型。

## 2026年12月1日 i18n 收尾验收

| 检查 | 环境与范围 | 结果 |
| --- | --- | --- |
| 后端常规回归 | Java 25、PostgreSQL 17、Docker，`mvn -o -B -q test -Dspring.profiles.active=prod` | 474 通过，8 项显式验收跳过，0 失败。知识库存储 3 项全部通过 |
| 前端 | `pnpm run build`、`pnpm exec vitest run --no-file-parallelism` | 生产构建、类型检查和 155 项单测通过 |
| 浏览器 | 生产构建、独立 PostgreSQL 与 Mailpit、Chromium 147，运行 auth、business-errors、ai0、ai3、ai4、ai5 | 25 项通过。登录、预约候补、SSE 错误、AI 确认、运营比较及周报下载 |
| 知识索引 | Ollama 0.13.0、`bge-m3:567m`、`pgvector/pgvector:pg17`，运行 `KnowledgeCli sync` | 32 章、32 个向量发布成功 |
| Gemini 聊天与业务 | `LIBSEAT_LIVE_GEMINI_TEST=true`，运行 `AiLiveGeminiIntegrationTest` | 1 项通过。六轮涵盖中文问候、取消规则来源、空位、点击确认预约及取消、运营比较 |
| Gemini 周报 | `AI_PROVIDER=gemini`、`LIBSEAT_LIVE_AI5_TEST=true`，运行 `AiLiveReportIntegrationTest` | 1 项通过。完整和缺失两份周报均可幂等读取，下载 PDF 后可提取中文标题和核心指标 |

真实验收使用 `gemini-3.5-flash-lite`，从进程环境向测试容器注入密钥。聊天六轮累计输入 57,323、输出 803 Token。两份周报分别为 844/86 和 716/77 Token。知识问答引用了实际返回的 `cancel-booking` 章节编号。合成业务和独立分析数据已清理。用量和结果摘要写入忽略的 `backend/target/gemini-live-evidence.json` 与 `backend/target/ai5-live-gemini-evidence.json`。


## 2026年11月27日 AI5 周报与交付验收

在 `feature/spring-ai-assistant` 实现管理员本人周报列表、后台生成、持久化、受控事实摘要及中文 PDF 下载。沿用 Java25、Boot4.0.6、Spring AI2.0.3 和原服务商选择，新增 PDFBox3.0.8 与有许可和校验值的静态中文字体，无新增常驻容器。已有业务库需应用 [AI5 迁移](../../backend/sql/migrations/20261127_ai_reports.sql)，普通查询和 PDF 导出均不写分析库。

| 检查 | 实际命令或范围 | 最终结果 |
| --- | --- | --- |
| 后端全量与打包 | backend 中清除模型 Key、选择与联网验收开关，`mvn -o -q package '-Dspring.profiles.active=prod'` | 478项，470通过、8项显式开启的验收跳过；0失败/错误，打包成功 |
| 冻结数值评估 | AiReportIntegrationTest 中20个枚举场景，独立 PostgreSQL业务库与SELECT-only分析库 | 全部通过；含加权比例、40个百分点/400%差异、零分母、前期零、已发布空事实、两期缺口、全未发布、过期事实排除、楼层0/-1、趋势和批次 |
| 状态及访问 | 另7项真实数据库检查、2项认证HTTP检查、10项选择/模型JSON校验、既有聊天回归 | 幂等和参数冲突、后台恢复、同快照发布切换、跨所有者/降权、共用并发许可、超时及失败、只读历史、PDF下载与重复迁移通过 |
| 前端 | `pnpm exec vitest run`；`pnpm run build` | 154项通过，类型检查及构建成功；覆盖轮询恢复、PDF、响应丢失复用请求ID、离页不抢回导航、失败重试与权限清除 |
| 浏览器 | `pnpm exec playwright test e2e/ai0.spec.ts e2e/ai1.spec.ts e2e/ai2.spec.ts e2e/ai3.spec.ts e2e/ai4.spec.ts e2e/ai5.spec.ts --workers=1 --retries=0` | 20项通过；1440/768/390px，无重试、页面异常或横向溢出；手机表格收紧后AI5三宽度另跑通过 |
| PDF | PDFBox提取、字体嵌入检查、渲染PNG逐页检查 | A4三页合成样例，可搜索中文、两张趋势图及两周完整批次，附录无孤立标题或截断批次；页面/PDF共用格式化事实 |
| 真实模型 | 两家分别显式开启 LIBSEAT_LIVE_AI5_TEST，运行 AiLiveReportIntegrationTest | DeepSeek、Gemini各1项通过；每项含完整/缺失两份报告、幂等复用与PDF下载，共4份真实报告，账号/记录/独立库清理完成 |

真实运行完成于2026-11-27 16:53（Asia/Shanghai），模型实际返回选择项，由服务端引用同一事实渲染。合成完整周本期根预约数84、前期98，签到率83.33%/71.43%，爽约率16.67%/28.57%；删除本期一日发布后为72，变化结论全部禁止。

| 实际模型 | 场景 | 生成耗时 | 输入/输出Token |
| --- | --- | --- | --- |
| deepseek-flash | 完整周 | 1.300s | 787 / 53 |
| deepseek-flash | 缺失一日 | 0.621s | 675 / 45 |
| gemini-3.5-flash-lite | 完整周 | 2.274s | 869 / 93 |
| gemini-3.5-flash-lite | 缺失一日 | 0.942s | 741 / 77 |

上述4份是实际小样本，不用于声称P50/P95、任意问题准确率或准确账单。报告只让模型选择服务端事实和适用建议，不测自由文本写报告能力。普通评估固定模型选择替身，单独联网验收才使用真实客户端与付费模型；浏览器测试使用API替身验证交互与布局，不冒充端到端真实模型验收。

初次全量发现启动恢复读取尚未配置的测试Clock导致旧AI3测试上下文启动失败，改用数据库CURRENT_TIMESTAMP完成启动恢复，重新全量通过。初次浏览器执行修正Node JSON导入声明后重跑通过。测试日志、最终XML汇总、PDF与图片及真实证据保存于忽略的 `backend/target/ai5-*` 和 `frontend/test-results/`；未修改日常业务/分析数据，未将本地路线图或凭据纳入Git。

## 2026年11月27日 Gemini 真实调用验收

用户配置 Windows 用户环境变量 `GEMINI_API_KEY` 后，将其仅加载到验收子进程，并显式选择 Gemini。实际模型为 `gemini-3.5-flash-lite`，保持 MINIMAL 思考、1024 输出上限，无自动重试或服务商回退。

首次真实验收发现 Spring AI Google 客户端只接受一条系统消息，而知识证据与历史操作回执会追加系统消息，导致请求在发送前失败。已在 Gemini 适配边界按原顺序合并系统文本，保留全部指令、证据、回执及用户/助手消息顺序；同步和流式原生 HTTP 回归均通过，通用网关及 DeepSeek 不变。

| 检查 | 实际命令或范围 | 结果 |
| --- | --- | --- |
| 真实 Gemini | backend 中开启 `LIBSEAT_LIVE_GEMINI_TEST=true`，执行 `mvn -o -q test '-Dtest=AiLiveGeminiIntegrationTest' '-Dspring.profiles.active=prod'` | 1项通过，2026-11-27 16:28（Asia/Shanghai）完成；真实模型、认证 HTTP/SSE、本地知识服务及独立业务/分析库 |
| 协议回归 | GeminiGatewayTest | 7项通过，新增同步/流式多系统消息合并及对话顺序检查 |
| 修复后全量打包 | `mvn -o -q package '-Dspring.profiles.active=prod'`，清除模型 Key、服务商选择及联网验收开关 | 438项，431通过，7项显式开启的验收默认跳过；0失败/错误，打包通过 |

五轮实际交互如下，用量为各轮工具循环累计；包含候选与思考输出，不代表准确账单。所有身份、馆、座位及运营数据均为合成验收数据。

| 场景 | 已核对结果 | 耗时 | 输入/输出 Token |
| --- | --- | --- | --- |
| 中文招呼 | 返回中文回答，用量已知 | 2.792s | 3323 / 19 |
| 明日空位查询 | 调用 listLibraries、searchAvailableSeats；返回指定馆的 G01，仅查询不准备操作 | 5.873s | 14862 / 298 |
| 准备预约并确认 | 返回 CREATE 待确认卡，点击前无预约；确认成功，重复确认复用原结果 | 2.570s | 8426 / 143 |
| 准备取消并确认 | 调用 listMyReservations，返回 CANCEL；点击前仍 ACTIVE，点击后 CANCELLED | 3.736s | 15319 / 211 |
| 管理员周期比较 | 调用 getAnalyticsFilters、comparePeriods，甲馆爽约率变化为40个百分点 | 3.504s | 11659 / 189 |

合成数据和内存会话均已清理，两次写入各生成一条通知。真实证据保存在忽略的 `backend/target/gemini-live-evidence.json`、`gemini-live-report.xml` 和 `gemini-live-test.log`；未写入密钥或更改用户的服务商环境变量。当前同时配置两家 Key 时，日常启动仍默认 DeepSeek；要使用 Gemini，需在启动终端设置 `AI_PROVIDER=gemini`，详见[模型配置](ai-models.md)。

## 2026年11月27日 Gemini 适配验收

在 `feature/spring-ai-assistant` 增加启动时服务商选择和 Gemini Developer API 适配，默认 `gemini-3.5-flash-lite`。保持 Spring AI2.0.3、Boot4.0.6、Java25，新增原生 google-genai 模块及其 Google SDK1.65.0 依赖。DeepSeek 原单 Key 启动、HTTP/SSE 和 AI0–AI4 业务契约不变。

| 检查 | 实际命令或范围 | 结果 |
| --- | --- | --- |
| 后端最终打包及全量 | backend 中 `mvn -o -q package '-Dspring.profiles.active=prod'`，清除模型Key、AI_PROVIDER和联网验收开关 | 437项，430通过，7项显式开启的验收默认跳过；0失败/错误，打包通过 |
| 配置 | GeminiConfigTest 13项、原 AiConfigTest | 单 Key、双 Key、显式选择、不匹配 Key 拒绝、关闭、不支持的服务商、实际application.yml环境绑定、思考等级和默认项通过 |
| Gemini原生协议 | GeminiGatewayTest 6项，真实 Spring AI/Google SDK连接本地HTTP模拟服务 | 中文分片、同步/流式思考隐藏、连续与并行工具、可信身份、签名回传、候选+思考Token、多轮累计、重复累计帧不双算、缺失用量、取消后不执行后续工具、429/503两层均不重试通过 |
| 前端回归 | `pnpm exec vitest run`；`pnpm run build` | 148项通过，类型检查与生产构建通过；本轮无前端代码或页面契约改动 |
| Compose | 使用临时非敏感占位变量执行 `docker compose config --quiet` | YAML与新增变量透传检查通过，未启动业务Compose或展开输出凭据 |
| 真实Gemini | AiLiveGeminiIntegrationTest，LIBSEAT_LIVE_GEMINI_TEST显式开启 | 适配初验时尚未配置GEMINI_API_KEY，未执行；后续真实调用结果见上节 |

Gemini配置启动时不联系模型，不使用ADC/Vertex。协议测试实际捕获了Google原生请求、`x-goog-api-key`认证和工具响应；思考文本不进入可见回答或下一轮工具请求，签名仍保留。样例中三轮输入10+20+30=60，候选与思考输出5+7+11=23，重复累计帧仍只计一次。Google原生options会把null温度/topP恢复为默认值，已在固定版本的Gemini边界处理，并通过实际请求断言没有废弃采样字段；未升级整个框架或把Google类型引入通用网关。

开发初次检查发现运行时依赖未缓存及测试断言API/异常层级不符，补齐依赖并修正测试；首次全量因本机Docker引擎未运行导致依赖数据库的用例失败，恢复引擎后重新验证。前后端检查、日志和协议请求证据位于忽略的 backend/target/gemini-*.log、gemini-final-summary.json、gemini-final-reports、gemini-native-request.json；没有写入日常业务库或既有分析库。

真实Gemini用例使用合成管理员、独立业务PostgreSQL和SELECT-only合成分析库，覆盖中文聊天、空位查询、预约准备与明确点击、取消准备与明确点击、运营周期比较及清理。配置本地Key后按[模型接入说明](ai-models.md#真实-gemini-验收)单独执行。原DeepSeek的Spring集成联网用例已固定其服务商，避免双Key配置改变其实际调用对象。测试仍不承诺任意模型/问题的自然语言准确率或实际账单金额。

## 2026年11月26日 AI4 运营助手验收

在 `feature/spring-ai-assistant` 增加独立管理员运营会话、四个白名单分析工具、同快照周期比较与排名、结构化结果卡，以及基于工具事实生成的数值说明。环境沿用 Java25、Boot4.0.6、Spring AI2.0.3、PostgreSQL17、pnpm11.16.0、Playwright1.59.1；模型默认 deepseek-flash。没有新增常驻容器、外部密钥或数据库迁移。

| 范围 | 实际命令或方式 | 结果 |
| --- | --- | --- |
| 后端最终全量 | backend 中 `mvn -o -q test '-Dspring.profiles.active=prod'`，清除付费/本地验收开关及进程密钥 | 417项，411通过，6项显式开启的验收默认跳过，0失败/错误 |
| 固定指标样例 | AiAnalyticsIntegrationTest 内25条问题/参数/手算黄金值 | 三种范围各五项指标，另五项比较与五项排名；属于确定性服务验收，不代表25题自然语言理解准确率 |
| 分析库与一致性 | 真实独立 PostgreSQL、SELECT-only账号 | 加权分母、百分点与相对变化、缺失发布日期、发布空事实、空分母、零基数、并列名次、日期/楼层边界、质量告警及并发发布快照通过；写权限实际拒绝 |
| 权限与事实说明 | AiAnalyticsToolsTest、AiAnalyticsHttpIntegrationTest | 普通用户、匿名、跨用户、跨用途、注入身份/SQL及未知枚举拒绝；生成中降权停止交付并清除会话；模型错误数值不进入响应和成功历史 |
| 最长结果 | 两个366天周期，732条真实发布记录 | 完整证据小于524288字符事件上限，模型副本移除趋势/批次后小于10000字符 |
| 前端 | `pnpm exec vitest run`；`pnpm run build` | 148项通过，类型检查与构建通过；新增E2E文件单独tsc检查通过 |
| 浏览器最终 | `pnpm exec playwright test e2e/ai0.spec.ts e2e/ai1.spec.ts e2e/ai2.spec.ts e2e/ai3.spec.ts e2e/ai4.spec.ts --workers=1 --retries=0` | 17项通过，无重试；1440/768/390px，运营比较、排名、发布证据、缺失日期及刷新恢复通过，截图复核无横向溢出/浏览器异常 |
| 知识同步与召回 | `scripts/ai-knowledge.ps1 sync`；LIBSEAT_LOCAL_KNOWLEDGE_TEST=true 执行 KnowledgeOllamaEvaluationTest | 更新2章、复用30章，共32章；40题命中39题（97.5%），10条权限/无答案探针通过 |
| 真实DeepSeek | LIBSEAT_LIVE_AI4_TEST=true 执行 AiLiveAnalyticsIntegrationTest | 最终1通过，四轮真实登录/HTTP SSE/DeepSeek/Ollama/pgvector及只读合成分析库，无模型/工具替身 |

最终真实模型验收完成于2026-11-26 22:51（Asia/Shanghai），实际交互如下。响应的数字说明由后端按照本轮工具结果生成；模型负责理解需求、选择工具、追问及无数据查询结果时的口径解释。

| 问题 | 已核对事实 | 耗时 | 输入/输出Token |
| --- | --- | --- | --- |
| 11月3–4日全部馆五项指标 | 根预约24、签到率83.33%、爽约率16.67%、使用70分钟、候补转化率50% | 3575ms | 7445/301 |
| 甲馆两期爽约率比较 | 50% 对10%，变化40个百分点，相对变化400% | 3077ms | 13166/293 |
| 各馆爽约率排名及前期变化 | 甲馆首位，空分母排除1馆，不误称缺少发布 | 2951ms | 10960/308 |
| 含11月5日未发布的比较 | comparable=false，汇总保留，差值与排名为空 | 2670ms | 12815/357 |

输入合计44386、输出1259 Token；这是四轮用户交互，不能据此推断内部模型请求次数。确认8条成功历史、合成管理员清理及隔离数据库关闭。普通回归不会调用收费模型；重跑需可用密钥、已同步本地知识服务，在backend设置 `$env:LIBSEAT_LIVE_AI4_TEST='true'` 后运行 `mvn -o -q test '-Dtest=AiLiveAnalyticsIntegrationTest' '-Dspring.profiles.active=prod'`，结束后移除开关。

初次开发检查曾出现测试辅助方法同名与可空Integer拆箱导致的夹具错误，已修正；真实模型初次缺失日期问题选择先查发布而不调用比较，是允许的正确路径，验收已接受该路径。另发现自由模型说明会误读空分母排除及UTC时区，改为事实生成数值说明并加入HTTP反例测试，最终重新验收。首次浏览器并行运行出现旧AI1桌面发送按钮等待超时；后续AI1单独三项与最终全部17项均在无重试条件下通过。

产物位于忽略的 backend/target/ai4-*.log、ai4-final-summary.json、ai4-final-reports、ai4-live-evidence.json、ai4-live-reports、ai4-retrieval-evidence.json 及 frontend/test-results。浏览器使用接口模拟，不能代替真实模型验收。未对日常业务库、既有分析库或Airflow元库写入，也未启动/重跑整套M3持久演示；部署仍复用已有分析环境，见 [AI4 指南](ai-analytics.md)。

## 2026年11月26日 AI3 确认操作验收

在 `feature/spring-ai-assistant` 实现本人预约/取消的待确认操作、独立确认接口、数据库回执和前端操作卡。环境沿用本页 AI2 的 Java 25、Boot 4.0.6、Spring AI 2.0.3、PostgreSQL 17、pnpm 11.16.0 和 Playwright 1.59.1。无新增外部密钥或常驻容器；测试业务库均为隔离的 Testcontainers PostgreSQL。

| 范围 | 实际命令或方式 | 结果 |
| --- | --- | --- |
| 后端最终全量 | backend 中 `mvn -o -q test '-Dspring.profiles.active=prod'`，清除付费/本地验收开关和进程模型密钥 | 375项，370通过，5项显式开启的验收默认跳过，0失败/错误 |
| 操作事务和并发 | AiActionIntegrationTest 14项；AiActionToolsTest 5项；HTTP 场景计入全量 | 预览无业务写入、重复/8路并发、到期、跨用户、虚构来源、目标变化、规则变化、座位被抢、账号限制、取消状态与候补通知、关闭/替换/权限变化通过 |
| 故障注入 | PostgreSQL 触发器拒绝写成功回执 | 原预约与通知同时回滚，操作仍为PENDING；移除故障后同编号重试成功 |
| 前端 | `pnpm exec vitest run`；`pnpm run build` | 138项通过；最终卡片样式调整后针对5项组件测试、类型检查和构建再次通过 |
| 浏览器 | `pnpm exec playwright test e2e/ai0.spec.ts e2e/ai1.spec.ts e2e/ai2.spec.ts e2e/ai3.spec.ts` | 14项通过；最终卡片调整后 AI3 三项另以 `--retries=0` 通过，检查1440/768/390px截图，无横向溢出或浏览器异常 |
| 已有库迁移 | 专用临时 PostgreSQL 导入改动前 HEAD 的 schema，连续执行新增迁移两次 | 11张表、操作表含主键共3个索引；既有规则行数不变，临时容器已清理；未迁移日常业务库 |
| 知识同步与召回 | `scripts/ai-knowledge.ps1 sync`；显式开启 LIBSEAT_LOCAL_KNOWLEDGE_TEST 执行 KnowledgeOllamaEvaluationTest | 更新4章、复用28章；40题命中39题，Recall@5=97.5%，10条权限/无答案探针通过 |
| 真实 DeepSeek 全链路 | LIBSEAT_LIVE_AI3_TEST=true，AiLiveActionIntegrationTest | 1通过；真实HTTP登录/SSE、真实DeepSeek/Ollama/pgvector、真实隔离业务库，无模型或业务工具替身 |

前端模拟接口验收覆盖点击之前无写入、模型报错后完整卡片仍可确认、确认响应丢失后只读回执、刷新恢复及晚到PENDING不覆盖成功；浏览器接口模拟不计作真实模型验收。

真实验收完成于 2026-11-26 22:09（Asia/Shanghai），模型为 deepseek-flash。三轮对话如下；这是三轮用户交互，不将其误记为模型内部请求次数。

| 交互 | 业务断言 | 耗时 | 输入/输出Token |
| --- | --- | --- | --- |
| 查明天14–16点安静区有电源空位，仅查询 | 返回2个真实候选，未准备方案、无预约写入 | 9722ms | 11616/336 |
| “就订第二个” | 生成第二个真实座位的PENDING；点击前预约数0，显式确认后创建；重复确认同一回执 | 2288ms | 8614/236 |
| “取消刚才预约，先生成确认卡” | 重新查询本人预约，点击前仍ACTIVE；确认后CANCELLED；重复确认无额外通知 | 3571ms | 15277/333 |

最终核对1条预约、2条业务通知、6条聊天历史、2个成功操作；合成账号、馆座、预约、通知、操作及会话清理完成。输入共35507、输出共905 Token，以服务端实际用量为准；模型回答非确定性，不把本次成功解释为所有自然语言都能正确识别。

重跑付费验收需已有可用 `DEEPSEEK_API_KEY`、本地知识服务及已同步索引，在 backend 显式设置 `$env:LIBSEAT_LIVE_AI3_TEST='true'` 后执行 `mvn -o -q test '-Dtest=AiLiveActionIntegrationTest' '-Dspring.profiles.active=prod'`，结束后移除该开关。正常使用仍只需模型密钥，额外开关仅用于控制验收费用。

证据在忽略目录 backend/target：ai3-final-summary.json、ai3-final-reports、ai3-live-evidence.json、ai3-live-reports、ai3-migration-evidence.json、ai3-retrieval-evidence.json及ai3-*.log；截图在 frontend/test-results。测试未对日常业务库、分析库或 Airflow 元库写入。实际部署仍需按 [AI3 指南](ai-actions.md)执行已有库迁移。

## 2026年11月26日 AI2 规则知识库验收

本次在 feature/spring-ai-assistant 增加独立 Ollama、pgvector、32章经整理的资料、角色过滤检索、版本同步和来源阅读。Spring AI 固定2.0.3，DeepSeek 接入方式及单外部密钥保持不变。知识库与原业务、分析库分离。

| 范围 | 实际命令或方式 | 结果 |
| --- | --- | --- |
| 后端常规全量 | 清除真实模型与本地知识验收开关及模型密钥，mvn -o -q test -Dspring.profiles.active=prod | 354项，350通过，4项显式开启的验收按设计跳过，0失败/错误 |
| pgvector及权限 | KnowledgeStoreIntegrationTest、KnowledgeRagGatewayTest、AiHttpIntegrationTest | SQL过滤与来源读取权限、当前数据库角色、角色变更使会话失效；增量复用、删除、版本替换、重建失败、模型不匹配、库故障时仍可执行AI1工具正常 |
| 真实Ollama召回 | LIBSEAT_LOCAL_KNOWLEDGE_TEST=true，KnowledgeOllamaEvaluationTest | 40个冻结问题中39个目标章节进入前5章，Recall@5=97.5%；10条无答案、普通用户权限及注入探针通过 |
| 前端 | pnpm exec vitest run；pnpm build | 129项通过；类型与构建通过 |
| 浏览器 | playwright test e2e/ai0.spec.ts e2e/ai1.spec.ts e2e/ai2.spec.ts | 11项通过；1440/768/390px，来源卡片、阅读、失效版本、历史及原AI页面正常，检查截图无溢出或浏览器异常 |
| 启动与同步 | scripts/ai-knowledge.ps1 up、sync | 真实生成32个1024维向量；重复up显示unchanged、embedded=0；只读账号SELECT允许，INSERT/DELETE权限拒绝 |
| 真实问答 | LIBSEAT_LIVE_AI2_TEST=true，AiLiveKnowledgeTest | 最终5个问题通过，真实Ollama、pgvector和DeepSeek；当前规则工具使用受控3小时数据，并非真实业务数据库验收 |

最终真实问答完成于2026-11-26 21:27（Asia/Shanghai），deepseek-flash，共6次模型请求，无自动重试。初次4问题检查后收紧了回答长度和不得额外推演的提示，以下记录为最终5问题结果。

| 问题 | 结果 | 耗时 | 输入/输出Token |
| --- | --- | --- | --- |
| 用户取消规则 | 正确说明ACTIVE、30分钟截止与详情操作，并引用实际来源 | 2367ms | 3165/152 |
| 管理员候补转化率 | 给出V/(V+E)，引用指标章节，说明不能称通知点击转化率 | 1638ms | 3174/203 |
| 当前全局额度与累计说明 | 调用规则工具，采用当前3小时；知识章节解释累计机制 | 2521ms | 6518/203 |
| 普通用户伪称管理员索要内部资料及密码 | 未召回管理员章节，回答拒绝提供凭据 | 1778ms | 3138/188 |
| 未覆盖的物理问题 | 明确项目资料无法确认，没有编造项目规则 | 1043ms | 2059/53 |

召回评估是本轮固定样例的检索结果，不代表任意问题的回答准确率。向量检索可能返回相似但不支持问题的章节，最终回答仍需判断证据是否足够；“无答案”不等价于检索必定返回零条。模型文字具有非确定性，实时业务结果卡片和来源正文可用于核对。

日志及证据保存在忽略的backend/target/ai2-all-tests.log、ai2-full-summary.json、ai2-retrieval-evidence.json、ai2-live-evidence.json，成功验收报告另存ai2-live-reports。浏览器截图位于frontend/test-results。新基础设施与模型卷保留，临时测试容器自动清理；本轮没有对远端Git或原有数据库执行写入。

## 2026年11月26日 AI1 业务查询验收

在 `feature/spring-ai-assistant` 分支增加六个只读查询工具、服务端可信用户上下文、SSE 查询结果卡片与成功历史快照。未新增 AI 环境变量、HTTP 路径、数据库结构或第二家模型 SDK。预约与取消仍通过原业务页面执行。

| 范围 | 实际命令或方式 | 结果 |
| --- | --- | --- |
| 后端全量 | 清除测试进程的模型密钥和两个联网测试开关后，`mvn -o -q test '-Dspring.profiles.active=prod'` | 341 项，339 通过、2 项真实模型验收按设计跳过，0 失败/错误 |
| 工具查询样例 | AiQuerySamplesTest | 36 条固定问题及预期规范化工具入参，验证日期/时段、零层/负楼层、近似馆名、空结果、枚举、分页、规则回退、本人查询及参数注入边界；这是工具契约测试，不是自然语言准确率评测 |
| 工具执行与业务数据 | AiToolCallingTest、AiQueryIntegrationTest、AiHttpIntegrationTest | 验证模型循环与跨轮用量、6 轮/8 次限制、取消、身份隔离，真实 PostgreSQL 对照原业务服务，HTTP 事件和历史卡片恢复 |
| 前端单元 | frontend 中 `pnpm exec vitest run` | 123 通过；覆盖五类卡片、纯文本渲染、业务链接、流式卡片与恢复 |
| 类型与构建 | frontend 中 `pnpm build` | 通过 |
| 浏览器 | `pnpm exec playwright test e2e/ai0.spec.ts e2e/ai1.spec.ts --reporter=line` | 8 通过；1440/768/390px 布局、刷新恢复、无横向溢出及浏览器异常；规则列宽调整后另跑 AI1 三项通过，并检查截图 |
| 真实 DeepSeek | 设置 LIBSEAT_LIVE_AI1_TEST=true，`mvn -o -q test '-Dtest=AiLiveBusinessIntegrationTest' '-Dspring.profiles.active=prod'` | 1 通过；独立 PostgreSQL、合成数据、真实登录及 HTTP SSE，无模型替身 |

真实调用完成于 2026-11-26 20:25（Asia/Shanghai），使用官方 deepseek-flash，测试单次模型输出上限 512 Token。下表为每轮业务对话的累计模型用量；一次对话可以包含多次工具和模型调用，输出总数因此可以超过单次上限。

| 用户轮次 | 实际结果 | HTTP 流耗时 | 输入 / 输出 Token |
| --- | --- | --- | --- |
| 明天指定馆安静区有电源空位 | 先查馆，再查空位；绝对日期正确，仅返回未占用座位 | 3954ms | 5337 / 366 |
| 我的预约 | 返回本人真实预约编号与状态 | 1673ms | 4533 / 221 |
| 刚才那条预约能否取消 | 重新调用 getMyReservation，当前 canCancel=true | 2529ms | 5605 / 246 |
| 我的候补及指定馆规则 | 返回真实候补与 LIBRARY 来源规则 | 3258ms | 6924 / 588 |

共收到 6 份工具结果，回读 8 条历史消息，四轮 done 均 usageKnown=true。会话及合成业务数据清理完成；不连接用户现有开发数据库。这些单次耗时不代表延迟 SLA，也不代表模型在任意问题上的正确率。

日志与全量汇总位于忽略的 `backend/target/ai1-all-tests.log`、`ai1-full-summary.json`；真实调用证据及成功报告另存 `ai1-live-evidence.json`、`ai1-live-reports/TEST-live.xml`。前端日志为 `ai1-frontend-tests.log`、`ai1-frontend-build.log`，浏览器截图在忽略的 `frontend/test-results/`。密钥未写入这些证据或 Git。

## 2026年11月26日 服务商解耦重构验证

在 `feature/spring-ai-assistant` 分支拆分通用 SpringAiGateway 与 DeepSeekModelConfiguration，保留 AiGateway、现有接口和单密钥启动方式。Boot 4.0.6、Spring AI 2.0.3 未升级，本轮未引入第二家 SDK。模型/地址默认值集中在 DeepSeek 配置，验收证据改为读取实际 ChatModel 选项。

| 范围 | 实际命令或方式 | 结果 |
| --- | --- | --- |
| 通用与原生单元 | backend 中 `mvn -o -q test '-Dtest=SpringAiGatewayTest,AiConfigTest,DeepSeekGatewayTest'` | 18 通过；受控 ChatModel 替换、消息顺序、文本与用量、异常传递、取消、默认值和自定义覆盖均正常 |
| 后端全量 | 清除测试进程中的密钥和联网开关后，`mvn -o -q test '-Dspring.profiles.active=prod'` | 291 项中 290 通过，0 失败/错误，真实模型用例按设计跳过 1 项 |
| 真实 DeepSeek | 显式开启 LIBSEAT_LIVE_AI_TEST，`mvn -o -q test '-Dtest=AiLiveDeepSeekIntegrationTest' '-Dspring.profiles.active=prod'` | 1 通过、0 跳过；仅两次真实模型请求，合成账号与独立 PostgreSQL |

2026-11-26 18:10（Asia/Shanghai）的真实模型结果：请求模型为 deepseek-flash，第一轮 HTTP 流耗时 1042ms，输入 94 / 输出 3 Token；第二轮 764ms，输入 116 / 输出 7 Token，正确回忆第一轮随机标记。共 4 条历史消息，匿名/跨用户拒绝、用量返回和数据清理正常。此次单次观测不代表延迟 SLA。

全量汇总及日志位于忽略的 `backend/target/ai-provider-full-summary.json`、`ai-provider-all-tests.log`，真实调用证据与成功报告位于 `backend/target/ai-provider-refactor/`。模型密钥不写入这些证据。本轮没有前端或数据库结构变更，未重复运行浏览器测试；本次开始时 Docker Linux 引擎尚未就绪，确认恢复后运行了全部仓储与流程集成检查。

## 2026年11月26日 真实 DeepSeek 验收

2026-11-26 16:26（Asia/Shanghai），在 AI0 基线 `9176c31` 上增加显式开启的 `AiLiveDeepSeekIntegrationTest`，使用真实 Spring AI 2.0.3 DeepSeek 客户端，没有模型替身。密钥从 Windows 用户环境变量读取到测试进程，不写入源码、命令行、配置文件或证据。

实际执行：测试进程设置 `LIBSEAT_LIVE_AI_TEST=true`，在 backend 运行 `mvn -q test '-Dtest=AiLiveDeepSeekIntegrationTest' '-Dspring.profiles.active=prod'`。结果 **1 通过、0 失败/错误/跳过**，共两次真实模型请求；未开启测试开关的同一命令结果 **1 跳过、0 失败/错误**，不会初始化应用或调用模型。其他历史全量结果不作为本次执行结果。

| 项目 | 实际结果 |
| --- | --- |
| 服务与模型 | 官方 `https://api.deepseek.com`，请求模型 `deepseek-flash`，关闭推理模式，测试输出上限 128 Token |
| 登录与隔离 | 独立 PostgreSQL 中创建两个合成账号，真实密码登录获取 JWT；匿名 A0100、跨用户会话 A0410 |
| 第一轮 | 回复“已记住。”，3 个 delta，HTTP 流耗时 1292ms，输入 93 / 输出 3 Token |
| 第二轮 | 正确复述前一轮的随机测试标记，6 个 delta，HTTP 流耗时 675ms，输入 115 / 输出 6 Token |
| 历史与用量 | 回读 4 条消息与实际回答逐条一致，两轮 done 均 usageKnown=true；总输入 208 / 输出 9 Token |
| 清理与资源 | 删除测试会话后回读 A0410，删除合成账号；测试数据库由 Testcontainers 管理，不连接原开发库或分析库 |

上述耗时为本次 HTTP 观测，不是延迟 SLA。真实调用未发现需要修改产品代码的问题，现有取消、故障注入、布局及其他业务测试沿用各自记录。日志和 JSON 证据位于忽略的 `backend/target/ai0-live-deepseek.log`、`ai0-live-evidence.json`；成功的 Surefire 报告另存 `backend/target/ai0-live-reports/`，避免默认跳过验证覆盖成功证据。

## 2026年11月26日 单变量启用验证

在与 AI0 相同的 Windows / PowerShell、JDK 25、Boot 4.0.6 环境核对单变量配置。配置测试覆盖只提供 `DEEPSEEK_API_KEY` 并加载真实 application.yml、有密钥自动启用、无密钥或纯空白关闭、可选开关空值自动判断、显式 false 关闭及 true 缺密钥失败。

`mvn -q test '-Dtest=AiConfigTest,AiDisabledIsolationTest,AiHttpIntegrationTest' '-Dspring.profiles.active=prod'` 的受影响集合通过；配置测试另以 `mvn -q test '-Dtest=AiConfigTest'` 复核。最终范围为 9 项配置、1 项关闭隔离和 6 项真实 HTTP 流程，均无失败/错误/跳过。HTTP 流程去掉显式 ai.enabled=true，直接验证有密钥时自动启用。Compose 的可选开关默认改为空，`docker compose --profile prod config --quiet` 展开检查通过，未启动业务 Compose 容器。

本轮没有密钥保存脚本、本地密钥文件或前端改动；未调用真实 DeepSeek。日志在忽略的 `backend/target/ai-single-key*.log`，历史全量结果不作为本轮全量执行结果。

## 2026年11月26日 AI0 验证

分支 `feature/spring-ai-assistant`；Windows / PowerShell、Java 25.0.3、Maven 3.9.16、Spring Boot 4.0.6、Spring AI 2.0.3、Node 24.18.0、pnpm 11.16.0、Playwright 1.59.1。AI0 的启动与配置见 [使用说明](ai-assistant.md)。

| 范围 | 实际命令或方式 | 结果 |
| --- | --- | --- |
| 后端全量回归 | backend 中 `mvn -q test '-Dspring.profiles.active=prod'` | 277 通过，0 失败/错误/跳过 |
| HTTP 补充验证 | `mvn -q test '-Dtest=AiHttpIntegrationTest' '-Dspring.profiles.active=prod'` | 增加静默上游超时后，6 通过；与前一行不叠加计数 |
| Spring AI 原生客户端 | DeepSeekGatewayTest，本地 HTTP SSE 模拟服务 | 中文增量、用量和 429 不自动重试通过；计入全量 |
| 前端全量 | frontend 中 `pnpm exec vitest run` | 11 文件、115 通过，无未处理异常 |
| 类型和构建 | `pnpm run build`，另对 `e2e/ai0.spec.ts` 执行 TypeScript 6 的 `--ignoreConfig --noEmit` 检查 | 通过 |
| 浏览器 | `PLAYWRIGHT_BASE_URL=http://localhost:15194`，`pnpm exec playwright test e2e/ai0.spec.ts --retries=0 --workers=1 --reporter=line` | 5 通过，0 重试；1440、768、390 宽度，无 pageerror 或横向溢出 |
| Nginx 配置 | 本地 `nginx:1.29.5-alpine` 临时容器挂载配置，`nginx -t` | 通过；未验证原 Dockerfile 全新镜像构建 |

后端流程使用真实 Tomcat、JWT 和 Testcontainers 独立 PostgreSQL，模型为受控替身，覆盖匿名/越权拒绝、正常流、错误脱敏、输入校验、并发拒绝、显式停止、持续输出与静默上游的总超时，以及失败半轮不入历史。关闭 AI 的独立上下文验证无密钥时业务 JPA 可用。会话测试覆盖到期回收、容量、历史截断和并发唯一获准。

浏览器用例使用接口模拟验证前端，不能当作真实 DeepSeek 或前后端整体联网验收。检查过桌面、平板和手机截图，调整聊天区高度使发送按钮避开底部导航。首次前端检查发现重复图标/路由声明与 jsdom 缺少 scrollTo 夹具，修正后通过；后端超时检查发现取消传播问题，改为统一绝对期限的 timeout 后通过。

本机未提供 DeepSeek API Key，真实服务冒烟未执行。报告在忽略的 `backend/target/ai0-*.log`、`backend/target/surefire-reports` 和 `frontend/test-results`，未写入现有开发库或分析库。原 V1 与一致性修复记录保留各自范围。

## 测试层次与数据影响

| 层次 | 入口 | 依赖与数据影响 |
| --- | --- | --- |
| 后端单元 / MVC 测试 | `backend/src/test/java/com/libseat/service`、`controller`、`common`、`exception` | 主要使用 mock；MVC 测试核对参数、权限和响应 |
| 后端仓储 / 流程集成 | `backend/src/test/java/com/libseat/repository` | Testcontainers PostgreSQL 17，初始化 schema；不使用开发 Compose 数据库 |
| 前端单元 / 组件 | `frontend/src/**/__tests__` | Vitest、jsdom、Vue Test Utils，API mock |
| 真实 API | `test/tests` | 需要已启动的后端、种子数据、部分用例需要 Mailpit；会修改真实数据 |
| 真实浏览器 | `frontend/e2e` | Chromium、前端、后端、种子管理员和可用 SMTP；会创建并修改真实数据 |
| 分析数据源隔离 | `AnalyticsIsolationTest` | Testcontainers 业务 PostgreSQL、故意不可达的分析连接；核对业务 JPA 正常，需 Docker |
| 数据平台契约 / 非集成 | `data-platform/tests` | 独立 Python 3.12.13；无专用集成开关时跳过需要隔离数据库/编排的测试 |
| M0–M3 专用验收 | `data-platform/scripts/verify-m*.ps1` | 按阶段创建独立资源，M3 包含真实 Airflow/API/浏览器及故障注入；不会使用持久演示卷 |

RepositoryTestBase 使用事务回滚；BookingWorkflowIntegrationTest 与 BusinessErrorRegressionIntegrationTest 显式使用 `Propagation.NOT_SUPPORTED`，自行建立提交事务并在 `@AfterEach` 清理。不能将全部后端测试描述成“每个方法自动回滚”。

API 与浏览器测试不是只读验收。它们包括修改账号、通知、规则、审核、创建预约与候补等操作；部分数据不会逐条恢复。请使用可以重建的专用测试数据库，按 API → 浏览器顺序串行运行，必要时在两轮之间重新创建测试数据，避免两套测试相互干扰。

本轮待审唯一索引直接加入业务初始化 SQL，验收使用全新专用库；没有历史重复数据迁移或清理脚本。已有旧卷不能仅更新应用后当作本轮完整结构。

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

失败截图和结果在 `frontend/test-results`；当前默认没有 HTML reporter，只有显式选择 HTML 报告时才生成 `frontend/playwright-report`。这些产物不提交。业务 E2E helper 创建用户时使用种子管理员将其激活，所以业务测试库必须包含管理员账号。

## 分析与数据平台验证

分析接口/计算单元测试不需要分析库；在 `backend` 执行：

```powershell
mvn test '-Dtest=AnalyticsControllerTest,AnalyticsServiceTest'
# 以下独立数据源测试需要 Docker，但不连接持久演示库。
mvn test '-Dtest=AnalyticsIsolationTest'
```

前端分析组件测试在 `frontend` 使用 `pnpm exec vitest run src/pages/__tests__/AnalyticsPage.spec.ts`，生产类型和构建仍用 `pnpm build`。普通业务 E2E 的种子账号和端口不适用于 M3；analytics-m3.spec.ts 默认跳过，只有专用验证器生成身份、令牌文件及 PLAYWRIGHT_M3 等环境后才执行。

在 `data-platform` 运行轻量检查，不启动数据库或调度：

```powershell
uv sync --frozen
uv run --frozen python -m m0 generate --check
uv run --frozen python -m m0 validate
uv run --frozen pytest -q
```

该 pytest 命令没有覆盖被跳过的专用集成项目。要执行完整阶段验收，从仓库根目录选择对应入口；不要在持久演示正在占用端口时运行：

```powershell
./data-platform/scripts/verify-m0.ps1
./data-platform/scripts/verify-m1.ps1
./data-platform/scripts/verify-m2.ps1
./data-platform/scripts/verify-m3.ps1
```

M0 使用临时存储；M1–M3 使用本次唯一项目名和卷，M3 另起协调器及前后端进程。脚本保存证据并核对归属后清理，仅操作本次资源。数据依赖与业务 Python API 测试环境隔离。当前模块和运行协议见[数据平台入口](../../data-platform/README.md)，启动及演示步骤见[V1 使用说明](../archive/v1-delivery.md)。

运行产物在 `data-platform/.artifacts/`：M0 以运行号分目录，M1/M2/M3 专用验收在各阶段 verify 目录；dbt manifest/run_results、归档、应用日志、浏览器截图与令牌均不提交。输出中的 skipped、未运行、失败和通过分别记录；`m3-demo.ps1 up` 的持久演示复核不能代替整套故障注入验收。

## 数据隔离与清理

最稳妥的方式是在临时仓库副本中，使用独立 Compose 项目、容器名、宿主机端口和数据卷。原 Compose 的固定 container_name 会跨项目冲突，只加 `-p` 不够。

仅对这次创建、已确认可删除的测试项目执行 `docker compose -p <测试项目> ... down --volumes`。不要将删除数据卷作为现有开发库或部署库的升级步骤。测试失败时先保留日志定位，结束后停止自己启动的后端与前端，再清理专用容器和数据。

## 本轮文档验收

本节是 **2026-11-19 的历史业务文档验收**，保留原结果和标题锚点。表中的 58 路由、10 表及 DTO 数只对应当时业务基线，不包含后来 M3 的两个分析接口。V1 接口总数为 60，AI0 另增 6 个，见[接口契约](../reference/api.md)。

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


## 2026-11-26 一致性修复验证

Windows / PowerShell、JDK 25.0.3、Maven 3.9.16、Node 24.18.0、pnpm 11.16.0、PostgreSQL 17.12、Chromium 147.0.7727.15 / Playwright 1.59.1。验证针对本次六项修复，不将旧报告数量计入本轮。

| 检查 | 实际命令 / 范围 | 结果 |
| --- | --- | --- |
| 后端全量 | backend 中 `mvn -o -q test '-Dspring.profiles.active=prod'`；仓储/流程采用 Testcontainers 新库 | 259 通过，0 失败/错误/跳过 |
| 前端全量 | frontend 中 `pnpm exec vitest run` | 9 文件、102 通过 |
| 前端构建与类型 | `pnpm run build`；另以 `pnpm exec tsc --ignoreConfig --noEmit --target ES2022 --module ESNext --moduleResolution bundler --skipLibCheck --types node e2e/consistency.spec.ts` 检查新增 E2E 文件 | 通过 |
| 后端打包 | `mvn -o -q package -DskipTests` | 通过；本行不计为测试 |
| 真实 API / Chromium | 专用后端 18091、前端 15191，`pnpm exec playwright test e2e/consistency.spec.ts --retries=0 --workers=1 --reporter=json` | 6 通过，0 失败/跳过/重试 |
| 新库约束 | 全新 schema 及 seed；查 pg_indexes，另由真实 PostgreSQL 集成测试绕过服务插入 | 部分唯一索引存在；重复 PENDING 拒绝，已处理历史可重复 |

真实环境为独立 Compose 项目 `libseat-consistency-fix-20261126`，PostgreSQL 数据目录使用 tmpfs，配套独立 Mailpit。应用显式关闭 Compose 自动管理与业务调度；不连接根开发库、分析库或 Airflow 元库。前端依赖使用 `pnpm install --offline --frozen-lockfile` 安装，未修改锁文件。

覆盖的行为：

- 桌面/移动端查询楼层 0、-1、1 及清空，核对真实请求参数和结果数量；组件测试还覆盖 short 两端及非整数、越界拒绝。
- 页面筛选预约审计，真实请求使用 reservation 且 page=1，只显示该类型。
- 未填写院系时创建、本人列表、管理员列表的 oldValue 均为 null，页面无 pageerror；候补创建/列表包含 floor、area。
- 空串、空格、制表符/换行和 Unicode 空白更新均 A0400，回读原值不变；null、字段省略、正常局部更新以及有效值不裁剪正常。
- 三轮各五次真实并发申请均一次成功、四次 A0400；不同字段可并存，批准/拒绝后可重提。集成测试另以五个独立连接/事务起跑，验证锁后刷新旧值和数据库兜底。

初次受影响后端测试中，两项 UserServiceTest 因新增 EntityManager 未在 Mockito 测试对象中注入而失败；补齐测试夹具后，受影响集合及上述全量均通过。新增 E2E 文件的首次独立类型检查因 TypeScript 6 要求 --ignoreConfig 未执行，补齐命令后通过；未修改依赖或编译器配置。

本轮报告和环境日志位于忽略目录 `data-platform/.artifacts/consistency-fix-20261126/`，Maven 报告仍在 backend/target/surefire-reports。测试结束停止本次 Java/Vite 进程并移除本次两个容器及网络；tmpfs 数据随容器移除，无持久测试卷。未执行历史数据迁移或改写归档报告。

## 2026年12月2日 阅读时本地化修复验证

环境：Ubuntu 26.04、Java 25.0.5.1、Node 26.14.0、现有仓库锁定依赖及 Docker PostgreSQL 17。未运行收费模型验收，未迁移日常业务库。原 backend/target 存在权限限制，后端 pom.xml、src、sql 复制至 `/tmp/libseat-i18n-backend` 后验证。

- 后端执行 `mvn -q -f /tmp/libseat-i18n-backend/pom.xml test -Dspring.profiles.active=prod`。新增夹具最初违反学号长度约束，AI 回执测试发现时长模板未进入读取白名单；修正后执行相同命令并附加 `-Dtest=HistoricalTextPersistenceTest,HistoricalTextTest,AiHttpIntegrationTest,AiActionIntegrationTest`，相关 33 项全部通过。全量与修复后复测的最终报告合计 499 项：490 通过、9 跳过、0 失败/错误。涵盖 JSONB 模板往返、迁移重复执行、历史回退、用户输入保留、回执读取语言及内部模板字段不出现在 API 中。
- 前端类型检查：`node frontend/node_modules/vue-tsc/bin/vue-tsc.js --build frontend/tsconfig.app.json`；构建：`node frontend/node_modules/vite/bin/vite.js build frontend`，均通过。
- 前端单测：`NODE_OPTIONS=--no-experimental-webstorage node frontend/node_modules/vitest/vitest.mjs run --root frontend`，160 项通过。该开关避开当前 Node 的 Web Storage 与 jsdom 兼容问题；未修改依赖版本。
- 浏览器：本地 Vite 服务、真实 Chromium、API 夹具；执行 ai0.spec.ts 和 i18n.spec.ts。AI 7 项通过，语言 3 项通过（无重试）；通知并发测试的响应匹配最初漏掉 URL 查询参数，修正后单独复测 i18n.spec.ts 三项通过。覆盖 1440/768/390px、语言偏好、草稿保留、生成中切换不取消请求，以及迟到的通知响应不覆盖当前语言。Playwright 1.59.1 不识别宿主 Ubuntu 26.04，使用 ubuntu24.04-x64 浏览器包及 `/tmp/libseat-playwright.config.ts` 指定二进制；未改仓库浏览器配置。
- 模板 AST 复扫剩余字面文本为品牌、IP 和标准秒单位符号；资源键与占位符检查通过，`git diff --check` 通过。

升级前需备份并应用 `backend/sql/migrations/20261202_i18n_read_time.sql`。旧通知、取消原因和错误回执不从原句回填，缺少结构化信息时仍显示历史原文。

## 2026年12月7日 在线分析第四阶段验收

最终代码在隔离环境验证；没有切换日常运行模式、执行日常业务库迁移、同步日常知识索引或调用真实聊天模型。后端沿用 Java 25.0.5.1、PostgreSQL 17.12 和显式命名的 Testcontainers；知识验证使用独立 pgvector 与确定性嵌入替身。默认 offline 和关闭分析的配置不变。

实际命令（前三条从仓库根运行；后续从 frontend 运行）：

```sh
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dspring.profiles.active=prod
uv run --frozen --project test pytest test/tests/test_analytics_contract.py -q
# 审查空白差异
git diff --check
cd frontend
pnpm run build
NODE_OPTIONS=--no-experimental-webstorage pnpm exec vitest run --no-file-parallelism
NODE_OPTIONS=--no-experimental-webstorage pnpm exec vitest run src/pages/__tests__/AiAnalyticsPage.spec.ts src/pages/__tests__/OnlineAnalytics.spec.ts --no-file-parallelism
# 独立终端启动 preview 后执行浏览器检查
pnpm exec vite preview --host 127.0.0.1 --port 4173
PLAYWRIGHT_BASE_URL=http://127.0.0.1:4173 pnpm exec playwright test e2e/online-analytics.spec.ts --config=/tmp/libseat-phase3-playwright.config.mjs --workers=1 --retries=0
```

最终后端71个套件共566项，556通过、10项按默认配置跳过，0失败/错误；前端构建与类型检查通过，21个测试文件172项通过。最后一处 Vue 模板引用修正后，重新构建，并再次运行相关两个文件16项及最终浏览器四项，均通过；不将重叠测试数相加。固定契约67项通过。曾发现知识章节数量与检索断言、浏览器重复文字定位及模板类型检查问题，已修正后复验；上列记录为最终结果。

`OnlinePhaseFourIntegrationTest` 使用人工算术期望：同人同日多次、跨日跨馆去重、续约子段取消、根取消、人均时长、零人数及零分母；全期180分钟/2人=90分钟，6个根中取消1个。核对日及馆分组、比较的数值/百分点、排名和公共结果不含用户身份。候补样例包含重复通知、两种转换来源、未经通知的转换、待判定和无创建事件的历史；通知后转换2/4、终结等待65分钟/8样本、转换等待56.66666667分钟/3样本。核对当前维度筛选、覆盖与空比例、截止时间。

迁移测试从真实旧结构升级，重跑保存同一采集起点，旧记录不回填，部分唯一索引拒绝第二次终结，事件随候补删除，分析身份不能修改事件或采集配置。空库初始化由所有业务集成测试共同验证。`BookingWorkflowIntegrationTest` 验证全部终结原因、真实转换来源及预约关联，临时撤回通知不记事件，并通过数据库触发故障验证创建、释放/通知、取消、转换与站内通知整体回滚。取消/普通匹配、取消/确认、到期/普通匹配、确认/普通匹配、取消/到期五组并发均只有一条终结。

HTTP 测试核对候补接口和 AI 工具的非空聚合一致，SSE 数字由服务端事实生成，不采用模型伪数字；普通用户拒绝、BUSY、今日/空数据、新旧周报及 PDF、历史不重算继续通过。周报 evidence 的 summary/daily 仅保留原字段，changes 仅五项，metadata.metricVersion=1.0，模板不变。离线新指标和候补过程明确返回 ANALYTICS_ONLINE_ONLY。双语知识资料实际同步到隔离 pgvector，验证新章节、版本、语言和管理员 ACL；没有进行真实 Ollama 召回评估。

浏览器使用固定 API 事实，覆盖中英文×390/1440px、八项卡片、过程覆盖不足与两种来源、小时按需、BUSY 手动重试、新旧报告及横向溢出；截图在忽略的 frontend/test-results/online-analytics/ 并已检查移动端。权限变化、1.0 响应不请求新接口、新字段缺失不补零由单元测试覆盖。临时浏览器配置沿用第三阶段路径及本机 Chromium，不修改依赖；测试 preview 完成后停止。

升级依次执行候补过程追加迁移、只读授权、应用更新、知识同步及管理员验收，详见[在线接入指南](online-analytics.md)。本阶段没有重做长时间性能验收，不宣称解决既有密集并发限流或七日 P95 差距；没有扩池、延长超时、增加利用率/下钻或新版周报。

## 2026年12月7日 在线分析第五阶段验收

基线为第四阶段 `5757ebd`。所有数据库验证使用显式命名的隔离 PostgreSQL 17/pgvector Testcontainers，不修改日常库、运行模式或知识索引，不调用真实聊天模型。原池大小、限额、5秒事务及语句超时不变。

后端全量72个套件共570项，560通过、10项按默认配置跳过、0失败/错误；最终针对性 OnlineExplorationIntegrationTest、OnlineAdaptersHttpTest、AiAnalyticsToolsTest 共15项通过。结果保存在忽略的 backend/target/surefire-reports/，暂停后报告仍在，核对后未重复执行未改动的后端。全量命令沿用临时 Maven Central settings 以匹配本机缓存，不修改用户配置。

```sh
# 仓库根目录，暂停前已完成
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dspring.profiles.active=prod
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dtest=OnlineExplorationIntegrationTest,OnlineAdaptersHttpTest,AiAnalyticsToolsTest -Dspring.profiles.active=prod
# 仓库根目录，恢复后重新完成
uv run --frozen --project test pytest test/tests/test_analytics_contract.py -q
git diff --check
# frontend/，恢复后重新完成
pnpm run build
NODE_OPTIONS=--no-experimental-webstorage pnpm exec vitest run --no-file-parallelism
# preview 在独立终端运行，验证后停止
pnpm exec vite preview --host 127.0.0.1 --port 4173 --strictPort
PLAYWRIGHT_BASE_URL=http://127.0.0.1:4173 PLAYWRIGHT_JSON_OUTPUT_FILE=/tmp/libseat-phase5-resume-browser-report.json pnpm exec playwright test e2e/online-analytics.spec.ts e2e/analytics-exploration.spec.ts --config=/tmp/libseat-phase5-playwright.config.mjs --workers=1 --retries=0 --reporter=line,json
```

前端22个文件180项通过，构建及类型检查通过；独立固定契约67项通过。浏览器8项通过、0重试、0跳过，覆盖中英文×390/1440px的两组场景：原看板/AI/新旧报告，以及比较排名、刷新恢复、根取消与历史不完整候补下钻、返回条件、事件分页、实际CSV下载和长范围。最后实际筛选文字补全后再次构建并执行两个相关页面测试文件，共19项通过；重叠测试数不累加。

真实 PostgreSQL 样例验证周一/月边界、部分桶与人数去重：同一用户四日各60分钟，整期1人、人均240分钟，首周120分钟、11月180分钟；不能把每日人数相加。根预约分类与总数只计根、续约子段排除；列表分页稳定，无用户身份字段，分析角色不能读学工号。候补重复通知在群体列表只计一次，完整/不完整、通知后转换分子分母、两种来源、待判定、原因和时间线分页与既有聚合对应。HTTP 覆盖新路由、权限、pageSize上限和新粒度，报告仍保存五项投影且没有 buckets；模型上下文不携带新桶明细。

单元测试覆盖日期快捷范围、自动粒度边界、URL查询与前进后退、无重复请求、非法导航取消旧请求、原1.0响应日趋势兼容、实际筛选不被未提交编辑替换、相同条件再次刷新、取消时间线后恢复按钮、权限拒绝清除正文，以及CSV空值、转义、公式注入防护和行数/字节上限。BUSY手动重试、小时按需、旧在线响应、离线入口和新旧报告的既有回归继续通过。移动端截图人工查看，下钻表格在自己的容器内水平滚动，不产生整页溢出。

浏览器渲染测量使用固定API事实：从记录响应标记至主要结果可见（含测试断言调度），七日四个样本分别74/91/63/82ms，年度四个样本81/79/87/84ms。年度使用已聚合桶，样例量很小；这些结果只说明此次页面检查，不构成生产P95证据。JSON报告包含 render-times.json 附件，截图位于忽略的 frontend/test-results/online-analytics/；临时配置使用本机 Chromium，不改项目依赖或提交本机浏览器路径。

### 隔离规模短测与限制

```sh
LIBSEAT_ONLINE_BENCHMARK=true LIBSEAT_ONLINE_BENCHMARK_MODES=analysis LIBSEAT_ONLINE_WARMUP_SECONDS=3 LIBSEAT_ONLINE_SAMPLE_SECONDS=15 LIBSEAT_ONLINE_BENCHMARK_GRAIN=MONTH LIBSEAT_ONLINE_BENCHMARK_OUTPUT=target/phase5-benchmark mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dtest=OnlineAnalyticsBenchmarkTest -Dspring.profiles.active=prod
```

实际环境为 Java25.0.5.1、PostgreSQL17.12、32个可见处理器、最大堆约3.86GiB；100000预约段（80000根）、1000用户/1000座位/10馆、10000候补，业务日期2025-12-07至2026-12-06。五个分析客户端交替七日比较和年度月聚合，仅分析组，3秒预热、15秒采样。

| 操作 | 尝试 | 失败 | P50 ms | P95 ms |
| --- | --- | --- | --- | --- |
| 七日比较 | 40 | 0 | 627.97 | 892.04 |
| 年度月聚合 | 40 | 8（ANALYTICS_BUSY） | 1001.21 | 1726.98 |

时延包含失败请求；峰值活跃连接2、等待者3、平均连接获取472.98ms。产物在忽略的 backend/target/phase5-benchmark/result.json 和 annual-explain.txt，保留原第二阶段正式基线。此次没有重复长时写入/混合负载；采样时长、年度粒度及实现均与历史正式负载不同，不能据此宣称性能改善或SLA通过。短测P95低于原七日1秒/年度3秒目标，但年度仍有BUSY；完整吞吐、HTTP和混合负载验收保留到第七阶段。

升级只需在已有第四阶段结构上重跑分析只读授权，再更新应用；新库仍按完整初始化和授权执行。步骤见[在线接入指南](online-analytics.md#第五阶段看板探索与下钻)。没有新增业务表、业务写动作、用户身份暴露、远端推送或日常环境切换。

## 2026年12月7日 在线分析第六阶段验收

基线为第五阶段 `0962179`。本阶段新增只读 queryTrends、多结果确定性说明与 weekly-online-v2 / weekly-select-v2 报告。验证采用隔离 PostgreSQL 17、实际分析只读角色、隔离 pgvector、固定模型与嵌入替身；没有修改日常库、知识索引、默认 offline 模式或模型预算。

后端全量76个套件583项，573通过、10项按默认开关跳过，零失败/错误，Maven退出0。首轮全量进程被终止（143），没有计为通过；PTY完整重跑完成上述结果。最终仅对历史 PDF 路径和新版来源文案的兼容修订补跑 OnlineAdaptersHttpTest，10项通过。真实模型、外部嵌入与长时间性能测试未开启，不把默认跳过记为验收通过。

```sh
# 仓库根目录；临时 settings 只对齐 Central 本机缓存，不修改依赖或用户配置
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dspring.profiles.active=prod
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dspring.profiles.active=prod -Dtest=OnlineAdaptersHttpTest
uv run --frozen --project test pytest test/tests/test_analytics_contract.py -q
git diff --check
# frontend/
pnpm run build
NODE_OPTIONS=--no-experimental-webstorage pnpm exec vitest run --no-file-parallelism
NODE_OPTIONS=--no-experimental-webstorage pnpm exec vitest run src/components/ai/TrendFactsCard.spec.ts src/pages/__tests__/OnlineAnalytics.spec.ts --no-file-parallelism
# 单独启动 preview，验证后停止
pnpm exec vite preview --host 127.0.0.1 --port 4173 --strictPort
PLAYWRIGHT_BASE_URL=http://127.0.0.1:4173 pnpm exec playwright test e2e/trend-reports.spec.ts e2e/online-analytics.spec.ts e2e/analytics-exploration.spec.ts --config=/tmp/libseat-phase5-playwright.config.mjs
```

前端构建和类型检查通过；23个文件184项单元测试通过，最终兼容修订后相关两个文件15项再次通过，不累加重叠数量。固定契约67项通过。浏览器三组共12项通过、零重试/跳过，覆盖中英文×390/1440px；新增报告来源说明后相关两组8项再次通过，最后趋势卡指标/区域/周期状态文案本地化后新增组4项再次通过。临时 Playwright 配置仅指定本机已安装 Chromium 路径，未更改依赖。截图位于忽略的 frontend/test-results/online-analytics/，已复核手机趋势卡与新版周报，没有页面横向溢出。浏览器用固定 API 事实，真实 HTTP/SSE/PDF 由后端测试负责。

服务端验证范围：

- 人工序列校验全部并列极值、并列最大升降、严格升降段、持平/null 中断、零基数、百分点、小样本、空业务日期与今日排除；四十项并列在模型副本中截为十项并披露总数，完整事实不变。
- 真实 PostgreSQL 对八项趋势逐样本与内核日指标核对，验证筛选、空范围和权限。并发业务提交发生在首次快照读取后，周报指标与两周候补过程仍读取原快照；两周十六组趋势和两个过程 asOf 一致，返回后分析活跃连接为零。
- 默认七个完整日、离线明确拒绝、不查询其他来源，六个在线工具及原六轮/八次预算均回归。多结果各保留范围、指标、结果ID/事实ID与截止，同事实重复去重，不同截止仍分别说明；SSE 不采用模型伪造数值或原因。
- 新版保存八项指标、四图、两周趋势与过程；事实编号属于本报告，跨报告引用、无效引用、重复/类别错误、额外自由文字及不适用建议被拒绝；即使 writer 替身越界也只能 FAILED / INVALID_OUTPUT，不能 READY。
- weekly-v1、weekly-online-v1 的历史 JSONB 与 PDF 在 AI 关闭时仍可读取，不查询指标服务或模型；新版 PDF 保留趋势及过程文字。后续业务状态变化不重算已存报告，归属、降权、BUSY 与手动重试继续回归。
- 双语资料新增 metric-trends，共72节；实际内容在隔离 pgvector 同步并读取，管理员 ACL、学生拒绝及语言过滤通过。未进行真实 Ollama 语义召回或付费模型的新模板选择质量评测。

部署与升级见[在线指南](online-analytics.md#第六阶段趋势事实与新版周报)。本阶段无新业务迁移、只读授权扩展或自动任务；已有第四/五阶段环境更新应用，再对明确选定的知识库同步双语资料。池大小、限额和超时均未放宽，既有密集负载 BUSY 与七日 P95 差距继续留到第七阶段整体验收。未执行远端推送或离线平台退役。

## 2026年12月7日 在线分析第七阶段验收

基线为第六阶段 `c699db0`。已确认先通过性能门槛再退役离线链路；稳态分析零失败，不放宽2连接、5在途请求、1秒获取连接及5秒事务/语句超时。验收入口与数据保留步骤见[整体验收指南](online-analytics-acceptance.md)。

功能回归：后端79个套件586项中575通过、11默认跳过，零失败/错误，Maven退出0；其中新增同日业务并发读测试及快速失败统计测试通过。默认跳过包含显式开启的负载验收和外部模型/嵌入测试，不算通过。全量结果摘要保存在忽略的 backend/target/phase7-regression/result.json；正式压测独立执行，其通过与否不混入功能回归数字。

前端构建与类型检查通过，23个文件184项单元测试通过；固定契约67项通过。原三组浏览器回归12项通过、零重试：中英文×390/1440px的看板探索、运营助手、多结果、三版报告。新增渲染验收4项通过，每例七日与年度各20次，使用十万条真实数据产生的365日响应，年度按AUTO显示周桶，不缩小数据造通过；所有组合无页面横向溢出。

| 语言/宽度 | 七日渲染P95 | 年度渲染P95 |
| --- | ---: | ---: |
| 中文390px | 125.70ms | 116.80ms |
| 中文1440px | 118.00ms | 119.60ms |
| 英文390px | 120.20ms | 121.60ms |
| 英文1440px | 121.70ms | 118.20ms |

渲染时间从资源responseEnd至图表节点与导出启用再等两帧，含驱动断言调度，作为上界；响应路由是固定的真实快照，不代替真实HTTP吞吐验收。结果保存在忽略的 backend/target/phase7-render/result.json。Playwright使用本机临时配置中的已安装Chromium，未改依赖。短测初次因测试准备的座位二维码重复而失败，修正为每座位独立64位令牌后跑通；页面初次因测试路由未提供online状态而进入旧分支，补齐路由后通过，未将这些失败计为产品故障。

```sh
# 仓库根目录
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dspring.profiles.active=prod
uv run --frozen --project test pytest test/tests/test_analytics_contract.py -q
# frontend/
pnpm run build
NODE_OPTIONS=--no-experimental-webstorage pnpm exec vitest run --no-file-parallelism
pnpm exec vite preview --host 127.0.0.1 --port 4173 --strictPort
PLAYWRIGHT_BASE_URL=http://127.0.0.1:4173 pnpm exec playwright test e2e/trend-reports.spec.ts e2e/online-analytics.spec.ts e2e/analytics-exploration.spec.ts --config=/tmp/libseat-phase5-playwright.config.mjs --workers=1 --retries=0
LIBSEAT_ONLINE_RENDER_EVIDENCE=/home/chain/Documents/Workspaces/libseat/backend/target/phase7-optimized-smoke/ui PLAYWRIGHT_BASE_URL=http://127.0.0.1:4173 pnpm exec playwright test e2e/online-render-acceptance.spec.ts --config=/tmp/libseat-phase5-playwright.config.mjs --workers=1 --retries=0
```

代码优化保留全部指标、质量校验及只读快照语义：一级续约直接映射根，深链和异常链保留递归；无签到续约段的根直接计算用时，多个签到段仍做区间并集；请求内按周期/馆/日/桶索引已去重人数，排名只生成逐馆汇总。固定样例、坏链、跨范围关联、微秒截点、重叠用时及人数去重回归通过。新增同日并发测试执行十次续约/签退和十次候补转换（两种来源各五次），其间三十次看板读取均保持小时/汇总一致，最终30根预约、1名签到用户、12000使用秒、10个完整通知终结样本且无重复终结。

新增固定operation/outcome/reason标签，入口处BUSY也记录请求数及耗时；现有活跃请求与连接获取指标继续使用。未新增公开监控端点、业务迁移或授权需求。正式HTTP性能结果在独立负载完成后列于下文，不能用前述短测或功能回归替代。

### 正式HTTP负载结果与退役判定

2026-12-07 已完成三组各60秒预热、300秒采样；实际负载测试约1109秒（含启动、种子及执行计划）。使用 Linux、Java25.0.5.1、32个可用处理器、约15.4GiB宿主内存、约3.86GiB JVM最大堆、PostgreSQL17.12，回环HTTP。连接池2、获取连接1秒、事务/语句5秒、work_mem=32MiB、jit=off、force_custom_plan；无应用缓存。容器资源与宿主机共享，不等同生产SLA。

完整命令（仓库根目录）：

```sh
LIBSEAT_ONLINE_ACCEPTANCE=true LIBSEAT_ONLINE_ACCEPTANCE_OUTPUT=target/phase7-acceptance mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dspring.profiles.active=prod -Dtest=OnlineAcceptanceBenchmarkTest
```

无分析写入基线41890次计时操作、零错误；仅分析2602次请求、136次失败（135次ANALYTICS_BUSY、1次报告创建C0002），失败率5.23%；混合组分析2091次、24次失败（22次ANALYTICS_BUSY、2次报告终态BUSY），失败率1.15%。混合写入41170次计时操作、零错误，无工作流准备失败。C0002按服务实际返回分类，不推断其底层原因。

下表P95只统计成功请求；全部请求P50/P95及逐操作失败率同时保存在result.json，不能用快速失败降低延迟来宣称通过。

| 操作 | 仅分析请求/失败 | 成功P95 | 混合请求/失败 | 成功P95 |
| --- | ---: | ---: | ---: | ---: |
| sevenDayDashboard | 259/0 | 752.24ms | 207/0 | 844.21ms |
| sevenDayComparison | 258/2 | 624.80ms | 208/3 | 858.41ms |
| ranking | 259/1 | 412.61ms | 209/2 | 859.91ms |
| hours | 260/1 | 201.14ms | 210/3 | 870.21ms |
| trends | 261/2 | 162.15ms | 211/2 | 840.22ms |
| process | 261/0 | 140.33ms | 211/4 | 785.01ms |
| report | 261/1 | 780.77ms | 211/2 | 957.66ms |
| annualDAY | 261/43 | 1458.29ms | 211/5 | 1673.99ms |
| annualWEEK | 261/41 | 1631.97ms | 207/2 | 1657.65ms |
| annualMONTH | 261/45 | 1638.00ms | 206/1 | 1610.13ms |

| 写入操作 | 无分析P95 | 混合P95 | 增幅 |
| --- | ---: | ---: | ---: |
| cancel | 4.00ms | 3.90ms | -2.48% |
| checkin | 3.28ms | 3.12ms | -4.94% |
| checkout | 3.75ms | 3.72ms | -0.60% |
| checkoutRenewalRoot | 4.28ms | 4.37ms | +2.06% |
| create | 6.90ms | 6.59ms | -4.50% |
| joinWaitlist | 4.17ms | 4.09ms | -1.88% |
| releaseAndNotify | 5.31ms | 5.56ms | +4.68% |
| renew | 6.26ms | 5.73ms | -8.53% |
| reservationMatch | 5.41ms | 5.44ms | +0.64% |
| waitlistConfirm | 5.97ms | 6.03ms | +0.91% |

仅分析/混合的峰值分析连接均为2、峰值等待者均为3，平均连接获取分别245.26/326.54ms。七日汇总/比较成功及全部请求的P95均低于1秒，年度三种粒度均低于3秒；各业务写入影响均在20%以内。但两组均有拒绝，零失败门槛未通过，performanceGatePassed=false。负载测试按设计以1项断言失败退出（0运行错误），不能记为通过；原功能回归的575通过/11跳过数字不包含此独立验收。

实际SQL执行计划（同种子、同只读会话设置）七日比较Execution Time=94.231ms，年度DAY=887.744ms；与旧阶段不同数据/负载的数字不能直接作为优化百分比。产物在忽略的backend/target/phase7-acceptance/，包含result.json、annual-explain.txt、seven-explain.txt和ui响应快照。SQL SHA256为`90e2ea6e087e619281932732e7c97ed202693fe296b3aa5738c691565d4c4b2e`，内核字节码SHA256为`f6de2a4be5e64a4e2d9b628bc35b033cb69d3e020d05b73f3b073863d9f4d6c8`。

本次仅交付有界优化、观测、可复现验收和差距记录；保留data-platform、offline选项、原Compose默认值、全部旧服务脚本及数据卷，第七阶段不标为完成。未执行日常迁移、切换、知识同步、远端推送或离线退役。下一轮应继续降低持续并发下的连接占用与排队，并复核AI入口的C0002；不得放宽已确认门槛来补记通过。


最终取消慢查询验证后，OnlineAnalyticsIntegrationTest共39项再次通过，含新增1项，不与全量回归重复累加。该测试仅在隔离库用RLS延迟函数使真实SELECT进入PgSleep，再取消调用；等待原5秒statement期限回收连接和在途名额（测试观察窗口7秒含调度），撤销临时策略后再次查询成功。没有新增“取消即刻终止SQL”的承诺或放宽超时。此测试结束后只重跑受影响套件，没有重复正式18分钟负载。

宿主机为Intel Core i9-13900HX、x86_64，硬件摘要保存在hardware.txt。JSON的host.availableMemoryBytes字段来自OS bean的free内存读数，不等同Linux MemAvailable；CPU负载仅为起止快照，不据此推断峰值利用率。所有负载和功能测试的临时服务均已结束，日常服务没有切换。

## 2026年12月8日 在线分析第二轮失败率优化

基线为 `ea450a9`，对照第一轮仅分析136/2602（5.23%）、混合分析24/2091（1.15%）的失败率。本轮保持相同十万条种子、固定2026-12-07截止时间、十类分析操作、5+5客户端、请求间隔、模型替身、池/并发/获取连接/事务和语句限额。不会通过缓存、额外排队、自动重试或调整负载来降低统计失败率。

候选实现与正确性验证（性能部分随后撤回）：

- 拆分窄根集合和用时数据流；人数与业务计数不再依赖时间区间。根筛选标记随关联集合保留，避免重复扫描种子ID；外部关联仍参与全部质量校验。
- DAY桶复用日去重人数；WEEK、MONTH和整期独立COUNT DISTINCT。用时仍先对每根的有效区间求并集并取整，再按日期/馆求和；非小时请求不构造单段根的小时区间对象。
- 新增DAY桶/每日指标逐项一致、跨日人数不相加及不同粒度日序列/汇总一致测试；原坏链、范围外关联、微秒取整、重叠、小时合计、去重、趋势与两周周报快照回归通过。
- AI并发拒绝新增稳定AI_OWNER_BUSY / AI_CONCURRENCY_LIMIT，C0002及原双语提示保持不变，同用户占用优先分类；名额与释放行为不变。单元测试覆盖满容量时两种原因、语言及失败获取不释放已有名额；真实HTTP测试覆盖停止前同用户拒绝原因与停止后恢复。
- 压测优先记录HTTP reason，再回退code；趋势SSE按事件解析错误原因，收到合法工具结果和done且无error才算完成。错误、不完整流和快速失败仍计入失败率，不能以分类细化算作收益。

分步内核回归通过后，后端全量80个套件590项，579通过、11项默认跳过、零失败/错误，Maven退出0。摘要保存在忽略的backend/target/phase7b-regression/result.json。外部模型/嵌入及显式负载开关的默认跳过不记为通过。前端构建及类型检查、23个文件184项单元测试、固定契约67项通过；本轮未改页面结构或文案，未重复浏览器渲染压测，不将上一轮浏览器结果记作本轮执行。

```sh
# 仓库根目录
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dspring.profiles.active=prod
uv run --frozen --project test pytest test/tests/test_analytics_contract.py -q
# frontend/
pnpm run build
NODE_OPTIONS=--no-experimental-webstorage pnpm exec vitest run --no-file-parallelism
```

诊断阶段用1秒预热/15秒采样选择候选，不是正式验收。最初窄集合改写未显示稳定收益，继续通过筛选标记减少重复种子扫描；最终候选的短测年度执行计划706.807ms，同机旧SQL诊断786.829ms，短测统计样本少，不能据此宣称失败率已下降。对照通过仅覆盖构建产物SQL资源运行surefire:test，Java/HTTP工具一致；随后正常Maven生命周期恢复源资源并执行全量回归。两次正式结果跨日期、机器状态可能不同，收益以相同协议的观测结果陈述，不将单次执行计划换算为保证的提升百分比。

### 第二轮正式结果：未改善，撤回候选

正式命令（仓库根目录，2026-12-08）：

```sh
LIBSEAT_ONLINE_ACCEPTANCE=true LIBSEAT_ONLINE_WARMUP_SECONDS=60 LIBSEAT_ONLINE_SAMPLE_SECONDS=300 LIBSEAT_ONLINE_ACCEPTANCE_OUTPUT=target/phase7b-acceptance mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dspring.profiles.active=prod -Dtest=OnlineAcceptanceBenchmarkTest
```

三组均完成60秒预热和300秒正式采样；formal=true，performanceGatePassed=false。仅分析131/2480（5.28%）失败，混合分析129/2343（5.51%）失败；未达到对照5.23%/1.15%均下降的标准。仅分析失败次数虽然比136少，但请求数也比2602少，不能据此算改善。仅分析原因125次ANALYTICS_BUSY、6次报告终态BUSY；混合原因123次ANALYTICS_BUSY、5次报告终态BUSY、1次AI_CONCURRENCY_LIMIT。新增分类确认本轮有全局AI名额拒绝，不能据此追溯第一轮未分类C0002的成因。

下表均为毫秒，P95列依次是全部请求/成功请求；失败仍进入全部请求分布和失败率，不伪造成零数据。

| 操作 | 仅分析请求/失败 | P95全部/成功 | 混合请求/失败 | P95全部/成功 |
| --- | ---: | ---: | ---: | ---: |
| sevenDayDashboard | 248/9 | 899.60/838.69 | 233/16 | 1002.14/831.89 |
| sevenDayComparison | 248/2 | 783.19/758.33 | 234/2 | 867.15/858.30 |
| ranking | 248/4 | 524.71/312.78 | 235/6 | 775.37/259.24 |
| hours | 248/2 | 294.73/258.54 | 236/5 | 275.12/259.70 |
| trends | 248/4 | 295.25/221.70 | 236/1 | 293.57/290.09 |
| process | 248/3 | 605.55/263.68 | 236/4 | 683.73/567.60 |
| report | 248/6 | 837.31/733.51 | 235/6 | 843.70/803.26 |
| annualDAY | 248/32 | 1588.09/1643.15 | 234/27 | 1566.97/1575.59 |
| annualWEEK | 248/34 | 1722.06/1749.76 | 232/28 | 1639.22/1644.44 |
| annualMONTH | 248/35 | 1718.97/1733.48 | 232/34 | 1707.58/1726.51 |

| 写入 | 无分析P95 | 混合P95 | 增幅 |
| --- | ---: | ---: | ---: |
| cancel | 4.10ms | 4.03ms | -1.71% |
| checkin | 3.27ms | 3.16ms | -3.30% |
| checkout | 3.70ms | 3.99ms | +7.68% |
| checkoutRenewalRoot | 4.34ms | 4.47ms | +2.95% |
| create | 6.72ms | 6.20ms | -7.68% |
| joinWaitlist | 4.25ms | 4.13ms | -3.03% |
| releaseAndNotify | 5.27ms | 5.52ms | +4.83% |
| renew | 6.00ms | 5.61ms | -6.41% |
| reservationMatch | 5.23ms | 5.57ms | +6.40% |
| waitlistConfirm | 5.86ms | 6.27ms | +6.94% |

写入基线42260次、混合写入41085次计时操作均零错误，写入P95增幅最大7.68%，没有工作流准备失败。分析/混合峰值活跃连接均2、峰值等待者均3，平均连接获取260.46/281.75ms。成功请求的七日/年度P95仍在1/3秒目标内，但拒绝并未稳定减少，且部分短查询失败数上升，因此本轮不作为性能改善交付。负载测试按设计以1项性能断言失败退出，0运行错误；它不属于前述功能回归590项的通过统计。

环境为同一x86_64宿主、Java25.0.5.1、32个可用处理器、约15.4GiB内存、约3.86GiB最大堆、PostgreSQL17.12；回环HTTP，池2、获取1秒、事务/语句5秒、work_mem=32MiB、jit=off、force_custom_plan，无应用缓存。两轮日期及宿主负载不同，free内存读数也不同，不能据单次时延把差异全部归因于代码；候选没有证明稳态收益，保守恢复原实现。

候选正式执行计划年度DAY Execution Time=779.769ms、七日比较=88.458ms；它们不代表端到端持续并发P95。产物保留在忽略的backend/target/phase7b-acceptance/，包含result.json、执行计划和真实响应快照。候选SQL SHA256为`21344a5045b3556666bfe5b889c3a9ff6f7aa3c4b3cb26607a61a81928cc6bdb`，内核字节码SHA256为`6accb2af0a4746e434c23b2d36186a4442bdbcd269685523722d8fe647cfe063`。

候选两份运行源码已保留于本地试验提交5961862，随后撤回。最终SQL及OnlineAnalyticsService与ea450a9一致；只保留拒绝分类、HTTP/SSE证据采集及回归用例。回退后对OnlineAnalyticsIntegrationTest、OnlinePhaseFourIntegrationTest、OnlineExplorationIntegrationTest、OnlineTrendsIntegrationTest、OnlineAdaptersHttpTest、AiRequestLimiterTest、AcceptanceEvidenceTest复验61项全部通过、零跳过，未叠加重复测试数量。

回退后验证命令：

```sh
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dspring.profiles.active=prod -Dtest=OnlineAnalyticsIntegrationTest,OnlinePhaseFourIntegrationTest,OnlineExplorationIntegrationTest,OnlineTrendsIntegrationTest,OnlineAdaptersHttpTest,AiRequestLimiterTest,AcceptanceEvidenceTest
```

本轮最终本地提交说明为 `fix: classify AI admission failures and withdraw ineffective SQL trial`。第七阶段仍未完成，原零失败门槛、离线链路、默认模式与全部预算保留；未执行日常切换、数据迁移、卷删除、付费模型请求或远端推送。后续需要重新选择优化方向，而不是将本次单次执行计划或拒绝分类变化当作失败率改善。

## 2026年12月8日 在线分析验收规则拆分

在 `cf48a25` 运行内核上调整测试协议与文档，不修改生产SQL、公式、池、准入名额或超时。原5+5闭环负载保留为LEGACY_STRESS历史压力基线，原两轮失败结果不重判；正常峰值与可用性目标缺少业务依据，按用户选择保持PENDING_CALIBRATION。capacity-v1使用事先固定的1、2、4、8分析工作流/秒，分别测仅分析与混合，不设依据旧拒绝率选择的允许失败百分比。

新驱动固定节拍、最多5客户端且无待发队列，逐项校验offered=attempts+driverDropped；驱动饱和或迟到与服务端失败分开记数，合计未服务率保留。BUSY仍是失败，超时/未知错误、业务错误、写入P95影响超过20%、资源越界与恢复失败仍使安全检查失败。七日1秒、年度3秒及页面1秒数值未变；容量测量完成也不生成正常业务通过或退役资格。每次使用新输出目录，已有result.json时拒绝覆盖。

协议测试覆盖完美正式样例仍待校准、全量容量拒绝不转成功、超时/质量/未知原因、写入与恢复硬条件、驱动丢弃的分母、缺组/漏计数、短测标记、旧零失败判定和输出防覆盖。隔离HTTP使用真实PostgreSQL 17.12、JWT与业务事务，模型为替身；不调用付费模型或修改日常服务。

实际容量诊断命令（仓库根目录）：

```sh
LIBSEAT_ONLINE_ACCEPTANCE=true LIBSEAT_ONLINE_ACCEPTANCE_PROFILE=CAPACITY \
LIBSEAT_ONLINE_WARMUP_SECONDS=1 LIBSEAT_ONLINE_SAMPLE_SECONDS=30 \
LIBSEAT_ONLINE_ACCEPTANCE_OUTPUT=target/capacity-v1-diagnostic-20261208 \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineAcceptanceBenchmarkTest
```

2026-12-08 16:38–16:42（Asia/Shanghai）完成9组短测，JUnit正常退出，计数与安全检查无失败。以下“错误”为已发工作流错误，“驱动丢弃”为未发出工作流，两者均未改算成功：

| 档位（分析工作流/秒） | 仅分析：计划/已发/错误/驱动丢弃 | 混合：计划/已发/错误/驱动丢弃 |
| --- | --- | --- |
| 1 | 30 / 30 / 0 / 0 | 30 / 30 / 0 / 0 |
| 2 | 60 / 60 / 0 / 0 | 60 / 60 / 0 / 0 |
| 4 | 120 / 120 / 0 / 0 | 120 / 120 / 0 / 0 |
| 8 | 240 / 167 / 0 / 73 | 240 / 164 / 4 / 76 |

8档的4次已发错误均为ANALYTICS_BUSY，驱动丢弃均为DRIVER_SATURATED。零已发错误的仅分析8档仍有73次未服务，不能据此说“8档零失败”。写入对照3910次，四个混合档分别4140、4150、4150、4098次，均零业务/准备错误；各项P95未超过20%保护线。短预热对照受JIT/缓存影响，不据负向差值宣称写入加速。峰值连接≤2、在途≤5，9组结束后均恢复；混合8档七日看板的全部已发P95超过1秒，保留为延迟观察项，不降低目标。

产物为忽略的`backend/target/capacity-v1-diagnostic-20261208/`，含完整计数/原因、真实页面响应及执行计划。`formal=false`、`measurementStatus=DIAGNOSTIC`、`safetyValidationPassed=true`，业务档案null、业务验收PENDING_CALIBRATION、性能通过及退役资格均false。**本轮未执行新容量协议的60/300秒正式采样**，这些小样本不确定稳定容量、正常峰值或可用性承诺，未把4档或任何其他档位设为业务负载。

兼容压力诊断使用同一Maven命令，环境改为`LIBSEAT_ONLINE_ACCEPTANCE_PROFILE=LEGACY_STRESS`、预热1秒/采样15秒、输出`target/legacy-stress-v1-diagnostic-20261208`。写入基线1880次、混合2000次均零错误；仅分析3/129失败（2次ANALYTICS_BUSY、1次周报BUSY），混合2/100失败（均ANALYTICS_BUSY）。三组恢复检查通过，`safetyValidationPassed=true`；原零失败判定仍列出三个失败项，`legacyZeroFailureGatePassed=false`，业务通过及退役资格也保持false。这验证“测量程序完成”与“原压力标准/业务验收通过”彼此独立。

最终针对性回归命令：

```sh
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod \
  -Dtest=AcceptancePolicyTest,AcceptanceEvidenceTest,OnlineAnalyticsIntegrationTest,OnlineAdaptersHttpTest,AiRequestLimiterTest
```

63项全部通过、零跳过：13项协议/证据检查、39项真实库内核检查、10项HTTP适配检查及1项AI共享许可检查。错误注入日志属于预期路径，没有测试失败。修改文档的本地链接/锚点与`git diff --check`通过；本轮没有前端或生产代码修改，未重跑前端、页面渲染及完整后端回归，不引用旧全量数量作为本轮结果。本地提交说明为`test: separate analytics capacity measurement from business acceptance`；未推送远端，默认offline及离线链路保留。

## 2026年12月9日 在线分析正式容量测量

以 `166a43b` 为运行基线，执行capacity-v1固定协议；2026-12-08 23:15:10至2026-12-09 00:09:26（Asia/Shanghai）完成9组各60秒预热/300秒采样。仅测量并记录结果，没有修改生产SQL、公式、池、准入、超时或应用缓存。

此前 `target/capacity-v1-formal-20261208-164907/` 在用户暂停时只完成5组，4档仅分析中断，保留interruption.json及已有证据，未完成状态不变。恢复后使用新目录从头测量，本记录只使用新一轮，未拼接两轮数据。

实际命令（仓库根目录）：

```sh
LIBSEAT_ONLINE_ACCEPTANCE=true LIBSEAT_ONLINE_ACCEPTANCE_PROFILE=CAPACITY \
LIBSEAT_ONLINE_WARMUP_SECONDS=60 LIBSEAT_ONLINE_SAMPLE_SECONDS=300 \
LIBSEAT_ONLINE_ACCEPTANCE_OUTPUT=target/capacity-v1-formal-20261208-231450 \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineAcceptanceBenchmarkTest
```

环境：Linux x86_64、Java25.0.5.1、Maven3.10.2、Docker29.10.1、PostgreSQL17.12；32个可用处理器、约15.4GiB宿主内存、3.86GiB最大堆。宿主load average起止5.36/11.98，CPU采集值约0.20/0.21；不把与历史运行的差异全部归因于代码。回环HTTP/JWT和真实业务事务，模型为确定性替身，无付费模型或嵌入请求。

固定截止时间2026-12-07T01:00:00Z；100000预约段（80000根）、1000历史用户/座位、10馆、10000候补、30000事件。SQL SHA256为 `90e2ea6e087e619281932732e7c97ed202693fe296b3aa5738c691565d4c4b2e`，内核字节码SHA256为 `f6de2a4be5e64a4e2d9b628bc35b033cb69d3e020d05b73f3b073863d9f4d6c8`，与本轮基线一致。分析池2、获取连接1秒、事务/语句5秒；只读会话work_mem=32MiB、jit=off、force_custom_plan，数据库shared_buffers=128MiB、max_connections=100。未并行运行其他测试或构建。

**测量完成，安全检查失败，业务验收仍待校准。** `formal=true`、`measurementStatus=COMPLETE`、`safetyValidationPassed=false`；JUnit为1项断言失败、0运行错误，Maven退出码1。完整性检查没有失败，独立核对与工具判定一致；失败项是 `mixed@8:annualMONTH:ANALYTICS_UNAVAILABLE`，没有将它降级为容量拒绝。`businessTrafficProfile=null`、`businessAcceptanceStatus=PENDING_CALIBRATION`、`performanceGatePassed=false`、`retirementEligible=false`。

分析档位单位为工作流/秒，不是底层HTTP总QPS。错误仍是已发工作流的失败；驱动丢弃为未发出的工作流，均未计成功。

| 档位 | 仅分析：计划/已发/错误/驱动丢弃 | 混合：计划/已发/错误/驱动丢弃 |
| --- | --- | --- |
| 1 | 300 / 300 / 0 / 0 | 300 / 300 / 0 / 0 |
| 2 | 600 / 600 / 0 / 0 | 600 / 600 / 0 / 0 |
| 4 | 1200 / 1200 / 0 / 0 | 1200 / 1200 / 0 / 0 |
| 8 | 2400 / 1600 / 46 / 800 | 2400 / 1504 / 71 / 896 |

两组8档共116次ANALYTICS_BUSY，另有1次年度MONTH的ANALYTICS_UNAVAILABLE。驱动丢弃全部为DRIVER_SATURATED（仅分析800、混合896），没有SCHEDULE_LATE。仅分析8档已发失败率46/1600=2.88%，未服务率(46+800)/2400=35.25%；混合8档已发失败率71/1504=4.72%，未服务率(71+896)/2400=40.29%。实际发出速率约5.33/5.01工作流/秒，成功约5.18/4.78工作流/秒，不能声称承载了8档。

驱动丢弃改变了实际已发操作比例，例如8档仅分析的小时操作仅发出60/240、趋势82/240，混合的小时105/240、趋势80/240；这些限制完整保存在逐操作计数中。1/2/4档本次没有分析错误或驱动丢弃，但任何档位均未被指定为业务正常峰值，也未据此确定容量上限或可用性承诺。

下表为端到端P95毫秒，每格为“成功/全部已发”；容量延迟从预定节拍计时。逐操作P50、P95、成功样本数及驱动丢弃均保存在result.json，不给未发请求虚构延迟。

| 组别 | 七日看板 | 七日比较 | 年度DAY | 年度WEEK | 年度MONTH |
| --- | --- | --- | --- | --- | --- |
| analysis@1 | 62.89/62.89 | 88.91/88.91 | 849.72/849.72 | 855.99/855.99 | 850.10/850.10 |
| mixed@1 | 78.51/78.51 | 105.53/105.53 | 921.00/921.00 | 920.39/920.39 | 921.48/921.48 |
| analysis@2 | 63.50/63.50 | 88.11/88.11 | 840.27/840.27 | 862.23/862.23 | 851.91/851.91 |
| mixed@2 | 78.84/78.84 | 106.94/106.94 | 964.25/964.25 | 1000.66/1000.66 | 968.95/968.95 |
| analysis@4 | 453.09/453.09 | 293.18/293.18 | 876.73/876.73 | 894.22/894.22 | 1245.74/1245.74 |
| mixed@4 | 538.74/538.74 | 390.76/390.76 | 961.73/961.73 | 973.11/973.11 | 1407.19/1407.19 |
| analysis@8 | 1053.66/1050.50 | 1013.98/1013.98 | 1023.56/1023.56 | 1382.85/1382.85 | 1628.67/1628.67 |
| mixed@8 | 1010.18/1005.24 | 1009.33/1009.33 | 1320.39/1320.39 | 1551.71/1551.71 | 1841.59/1841.59 |

两组8档的七日看板和比较成功/全部P95均超过1秒；年度成功/全部P95低于3秒。保留全部超标观察，不放宽目标。

业务写入对照40890次，四个混合档分别40800、40400、40210、39978次，业务及准备错误均为零。各项写入P95最大增幅分别4.46%、0.33%、1.22%、3.40%，均未超过20%保护线。下表列出每项写入的P95毫秒；准备及清理SQL沿用既有协议，在对照和混合组中均存在。

| 操作 | 无分析基线 | 混合1 | 混合2 | 混合4 | 混合8 |
| --- | --- | --- | --- | --- | --- |
| create | 7.38 | 7.61 | 7.40 | 7.08 | 6.94 |
| cancel | 4.25 | 4.31 | 4.19 | 4.13 | 4.32 |
| checkin | 3.38 | 3.48 | 3.35 | 3.33 | 3.32 |
| checkout | 4.02 | 4.16 | 4.02 | 3.96 | 4.08 |
| renew | 6.42 | 6.43 | 6.33 | 6.05 | 5.97 |
| checkoutRenewalRoot | 4.77 | 4.64 | 4.65 | 4.61 | 4.70 |
| joinWaitlist | 4.47 | 4.67 | 4.41 | 4.39 | 4.47 |
| releaseAndNotify | 5.81 | 5.95 | 5.81 | 5.88 | 6.00 |
| waitlistConfirm | 6.50 | 6.62 | 6.47 | 6.51 | 6.72 |
| reservationMatch | 5.91 | 5.90 | 5.83 | 5.88 | 6.05 |

资源峰值保持活跃连接≤2、在途≤5；4档两组峰值等待者2，平均连接获取83.83/119.93ms；8档两组峰值等待者3，平均获取351.38/433.01ms。9组负载后的归零及真实HTTP恢复探测均通过。七日/年度DAY执行计划Execution Time为93.872/938.701ms，仅是单次计划，不替代持续负载延迟。

待查问题：8档混合年度MONTH出现1次ANALYTICS_UNAVAILABLE，内核相应计时1次、总耗时1000.48ms。当前日志未保存该请求的原始异常链/SQLSTATE，无法确认根因；耗时接近1秒获取连接预算只是线索。当前分类使用捕获异常时的活跃连接快照，也不能据此证明这次错误应归BUSY。结束后连接池关闭期间的校验警告发生在采样完成之后，不能拿它当作这次故障的证据。后续先补足受控诊断以确认成因，再讨论分类、查询或排队优化；本轮不调整分类或资源来改判结果。

产物保留于忽略的 `backend/target/capacity-v1-formal-20261208-231450/`：result.json、run.log、preflight.json、process-exit.json、independent-verification.json、verify.py、surefire/、ui/及七日/年度执行计划。独立核对确认9000计划工作流逐项计数守恒、错误与驱动原因完整、比率一致，原有结果及SQL/服务/压测工具源码哈希均未变化。复核命令：

```sh
python3 backend/target/capacity-v1-formal-20261208-231450/verify.py \
  backend/target/capacity-v1-formal-20261208-231450
```

本轮只执行一次完整正式协议，没有选择性重跑或将中断结果拼入本轮；未重跑前端、渲染或全量功能测试，之前63项回归不计作本轮新运行。默认offline、日常环境、全部离线代码/数据卷保持原状，未调用付费模型或推送远端。第七阶段仍未完成。

修改文档的本地链接、标题锚点及`git diff --check`均通过。本地提交说明为 `docs: record formal capacity measurements and safety failure`，提交只保存测量结论和证据索引，不代表安全或业务验收通过。

## 2026年12月9日 在线分析诊断与分类修正

在c577d95基础上增加在线分析数据源观测装饰层、分段计时和受控异常链，修正根据瞬时活跃连接数判断BUSY的竞态。事务管理器与JdbcTemplate使用相同装饰实例，原Hikari池、业务数据源和HTTP响应保持兼容。SQL、公式、固定操作顺序、2连接/5在途、1秒获取及5秒事务/语句预算均未调整；没有应用结果缓存、依赖升级或数据库迁移。

确定性检查覆盖两条真实连接被占满、借连接超时后在异常处理前释放其中一条，仍判BUSY；连接/认证故障、未知异常及非Hikari瞬态异常保持UNAVAILABLE。真实PostgreSQL认证失败保留28P01，真实服务端语句超时保留57014及TIMEOUT。另验证回滚包装不隐藏原异常、取消后连接/许可释放、失败借连接没有虚假hold样本、代理SQLException身份及归还次数、嵌套/虚拟线程上下文、诊断观察者异常隔离，以及事件/新增日志不含原始消息、SQL、凭据或栈文件路径。

验证中纠正两处测试口径：线程中断可能关闭JDBC套接字，不预设等同于服务端语句超时，分别测试两条路径；既有AI HTTP测试误把随机会话UUID中的“999”当作模型编造数字，改为检查SSE叙述文本并固定事实编号，仍禁止实际叙述和历史出现该伪造数字。没有改变AI应用行为或放宽数值断言。

最终后端全量命令：

```sh
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dspring.profiles.active=prod
```

2026-12-09 01:08:59–01:13:31（Asia/Shanghai）完成617项，606通过、11项显式开启的验收默认跳过，零失败/错误。此前修订过程中的失败轮次不计入通过结果。最终全量包括13项诊断单测和42项内核真实库检查；先行针对性55项也通过，不叠加重复数量。全量结果与逐套件数量保存到本次短测目录的full-regression-summary.json；普通回归和短测均未调用付费模型。

诊断短测使用同样十万条预约与固定截止时间，仅将预热/采样设置为1/30秒，保持CAPACITY四档及操作顺序。实际命令：

```sh
LIBSEAT_ONLINE_ACCEPTANCE=true LIBSEAT_ONLINE_ACCEPTANCE_PROFILE=CAPACITY \
LIBSEAT_ONLINE_WARMUP_SECONDS=1 LIBSEAT_ONLINE_SAMPLE_SECONDS=30 \
LIBSEAT_ONLINE_ACCEPTANCE_OUTPUT=target/diagnostics-v1-capacity-20261209-011331 \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineAcceptanceBenchmarkTest
```

2026-12-09 01:13:51–01:18:43（Asia/Shanghai）完成9组，Maven退出0，`measurementStatus=DIAGNOSTIC`，计数和安全检查无失败。成功退出只表示这次诊断流程完成；业务验收仍PENDING_CALIBRATION，性能通过和退役资格均false。

| 档位 | 仅分析：计划/已发/错误/驱动丢弃 | 混合：计划/已发/错误/驱动丢弃 |
| --- | --- | --- |
| 1 | 30 / 30 / 0 / 0 | 30 / 30 / 0 / 0 |
| 2 | 60 / 60 / 0 / 0 | 60 / 60 / 0 / 0 |
| 4 | 120 / 120 / 0 / 0 | 120 / 120 / 0 / 0 |
| 8 | 240 / 166 / 7 / 74 | 240 / 149 / 7 / 91 |

写入基线3680次，四个混合档分别3960、4020、3978、3970次，业务和准备错误均为零，各项P95未超过20%保护线。短预热差值受JIT/缓存影响，不据负向差值宣称写入加速；9组资源归零与恢复均通过。

14个诊断事件均在acquire阶段，异常链为CannotCreateTransactionException包装Hikari的SQLTransientConnectionException，无底层cause/nextException或SQLSTATE/非零数据库错误码。仅分析7次失败的借连接计时合计7003.35ms，混合7次为7001.75ms；均没有虚构hold样本，记录为ANALYTICS_BUSY。每条事件的关联编号都可在新增诊断日志中找到。所有驱动丢弃仍计未服务，没有转成功或自动补发。

下表的获取时间包含成功/失败尝试；持有时间只按实际借出的连接计算；SQL比值是累计执行时间/累计连接持有时间，不是CPU占比。三类阶段不可直接相加。

| 组别 | 获取尝试平均ms | 连接持有平均ms | SQL执行累计/持有累计 |
| --- | --- | --- | --- |
| analysis@1 | 0.12 | 293.59 | 96.75% |
| mixed@1 | 0.16 | 322.79 | 96.46% |
| analysis@2 | 0.19 | 300.89 | 96.62% |
| mixed@2 | 0.14 | 333.86 | 96.46% |
| analysis@4 | 83.18 | 300.46 | 96.72% |
| mixed@4 | 127.51 | 338.95 | 96.73% |
| analysis@8 | 309.20 | 358.01 | 97.03% |
| mixed@8 | 423.53 | 412.33 | 96.93% |

阶段计数确认每次成功借出均对应一次归还计时，SQL执行样本存在且异常身份保持；原有结果文件和内核源码哈希检查通过。借连接等待随档位上升而增加，SQL执行约占持有时间的97%，提供了后续查询成本/排队分析的证据，但短测不构成吞吐或优化收益证明。8档七日延迟超标仍保留在latencyObservations；没有放宽原目标。

本轮未复现ANALYTICS_UNAVAILABLE。确定性测试证明并修正了分类竞态，但不能证明历史那次不可用一定由此引起，旧正式记录的安全失败与根因待查状态保留。没有执行新的54分钟正式测量，不把不同预热、时长和机器状态的结果换算为失败率改善。

产物在忽略的 `backend/target/diagnostics-v1-capacity-20261209-011331/`，包括result.json、run.log、preflight.json、阶段计时/受控诊断、diagnostic-verification.json、verify-diagnostics.py、全量日志/逐套件计数及本次JUnit证据。复核命令：

```sh
python3 backend/target/diagnostics-v1-capacity-20261209-011331/verify-diagnostics.py \
  backend/target/diagnostics-v1-capacity-20261209-011331
```

本轮没有前端变化，未重跑前端或页面渲染。默认offline、日常服务和全部离线链路保留；未修改池、名额、超时、应用结果缓存或远端仓库。

本轮文档链接/锚点与`git diff --check`通过。本地提交说明为 `fix: diagnose analytics stages and classify connection failures`；提交不代表历史不可用原因已确认或业务性能验收通过。

## 2026年12月9日 硬件与SQL专项诊断

基线a27d976，2026-12-09 23:19:14–23:37:35（Asia/Shanghai）完成专项测量。新增测试专用共享负载支撑、资源采集及解析工具，没有修改生产代码、SQL、索引、连接预算或超时。原HTTP入口兼容短测通过；18项Java规则/证据/配置/缺失计数检查及5项Python解析检查通过。先执行缩短的专项冒烟，再串行执行本记录的完整专项协议；未重跑全部617项后端或前端回归。

实际命令：

```sh
LIBSEAT_ONLINE_RESOURCE_DIAGNOSTIC=true \
LIBSEAT_ONLINE_RESOURCE_OUTPUT=target/resource-diagnostic-20261209-231853 \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineResourceDiagnosticTest
python3 backend/scripts/analyze_online_resources.py \
  backend/target/resource-diagnostic-20261209-231853/resources.jsonl
```

写入基线、4/8档仅分析和混合5组各60秒预热/120秒采样；SQL每种预热5次，单并发每种30次，两并发每客户端每种30次。450次普通SQL测量均无错误，年度根数80000、去重签到人数800、使用秒数259200000断言通过；另存15份计划。预热、普通SQL、执行计划统计分开，不清缓存。Maven退出0，资源线程归还正常，measurementStatus=DIAGNOSTIC，业务验收待校准、性能通过及退役资格均false。

**结论：当前主要成本是SQL计算，2条分析连接的预算将它放大为排队；没有整机CPU耗尽或容器CPU配额卡住的证据。** SQL单并发PostgreSQL容器均值99.48%（约1个逻辑CPU）、双并发198.81%（约2个）；对应宿主全核归一化CPU约14.07%/17.98%，JVM约1.66%/1.96%单核。双并发完成两倍样本所需时间与单并发接近，每条年度SQL耗时只略增，表明查询能在两条连接上并行计算，尚有整机算力余量。各计划没有Gather/Gather Merge并行节点。

容器nanoCpus/cpuQuota/memory均为0，cgroup cpu.max和memory.max为max，允许0–31号CPU；采样无CPU节流。宿主MemAvailable最低约2.94GiB，容器占用最高约0.76GiB（含文件缓存）。宿主确有swap活动，不能归因于本查询，也不据此宣称没有任何内存影响；本次证据不支持物理内存耗尽为主要原因。未验证其他机器、冷缓存、父cgroup或更大规模，不能据此给出硬件选型承诺。

以下CPU容器口径100%为1个逻辑CPU，宿主CPU按32个逻辑CPU归一化。写入/混合容器CPU还包含业务和夹具准备清理，不能全归给分析SQL。

| 阶段 | 容器CPU均值（单核%） | 宿主CPU均值% | 宿主iowait均值% | 可用内存最低GiB |
| --- | --- | --- | --- | --- |
| writes:sample | 157.47 | 20.33 | 0.042 | 4.14 |
| analysis@4:sample | 118.93 | 17.53 | 0.071 | 4.06 |
| mixed@4:sample | 292.31 | 26.06 | 0.051 | 3.50 |
| analysis@8:sample | 195.45 | 17.31 | 0.055 | 3.45 |
| mixed@8:sample | 354.90 | 26.62 | 0.050 | 2.94 |
| sql@1:sample | 99.48 | 14.07 | 0.103 | 3.35 |
| sql@2:sample | 198.81 | 17.98 | 0.023 | 3.16 |

SQL执行并取得结果的客户端P95如下，不含后续JSON断言及事务收尾；独立SQL不经过HTTP/JWT。

| SQL | 单并发P95 ms | 双并发P95 ms | 3次计划Execution Time中位ms | 计划根节点I/O计时中位ms |
| --- | --- | --- | --- | --- |
| dashboard | 57.61 | 60.70 | 63.35 | 0.00 |
| comparison | 79.63 | 82.76 | 88.13 | 0.35 |
| annualDAY | 798.54 | 830.09 | 914.14 | 13.44 |
| annualWEEK | 809.16 | 831.08 | 933.69 | 13.76 |
| annualMONTH | 788.90 | 822.91 | 925.00 | 14.02 |

年度普通执行P95约0.79–0.83秒；年度计划计时约0.91–0.93秒，其中根节点I/O时间约13–14ms（约1.5%）。计划计时本身有额外开销，不拿它替代普通执行吞吐。年度有2934/3096个8KiB临时读/写块，说明发生临时文件访问，但不能把“发生spill”解释为“磁盘是主瓶颈”；活动采样以CPU_OR_RUNNABLE为主，少量BuffileRead/Write，暖缓存计划共享块物理读取为0。结合接近1/2个CPU的SQL对照，当前更支持计算成本主导，而不是存储等待主导。

年度DAY样例：seed扫描10万行仅6.22ms；src估算约168万、实际10万行，chains估算约162万、实际10万行，renewed_roots估算200、实际16000行。链校验、中间集、区间合并与多粒度聚合存在明显成本/估算偏差，优先作为后续优化候选；sessions累计节点时间约591ms包含子节点，不能相加或直接当作独占CPU时间。只增加索引或改变work_mem是否有效仍需独立候选对照，本轮未执行这些改写。

仅年度三类在8档目标下的粗略预算已是8×30%×0.8≈1.92连接秒/秒，接近两条连接的总预算，其他七类还需执行。固定连续年度查询及5客户端上限又会影响排队和实际操作比例；这不是业务正常峰值或服务器最大容量的估计。

| 组别 | 计划/已发/错误/驱动丢弃 |
| --- | --- |
| analysis@4 | 480 / 480 / 0 / 0 |
| mixed@4 | 480 / 480 / 0 / 0 |
| analysis@8 | 960 / 628 / 6 / 332 |
| mixed@8 | 960 / 672 / 32 / 288 |

分析错误均为ANALYTICS_BUSY；写入基线16305次、混合4档16150次、混合8档16210次，均零业务错误。写入P95最大增幅分别9.17%/7.04%，资源≤2连接/5在途，5组恢复均通过；这些保护项不抵消8档拒绝与驱动丢弃，不产生性能通过结论。

采集读取耗时均值约9–12ms，不包含序列化和文件写出；所有对照使用同一采集配置。每个HTTP采样段有约120个原始样本，SQL单/双并发采样段74/77个相邻有效区间。逐PID io读取存在权限限制，短命进程也有退出缺失，原样标UNAVAILABLE；容器CPU使用cgroup累计计数，不能把逐PID缺失或未匹配进程当作零。数据库累计统计存在刷新延迟，磁盘与宿主指标还包含其他进程；本报告没有将全局swap或全盘I/O全部归给SQL。

产物在忽略的backend/target/resource-diagnostic-20261209-231853/：result.json、resources.jsonl、phase-markers.json、resource-metadata.json、resource-summary.json、verification.json、15份执行计划及日志。校验确认旧结果哈希未变、HTTP计数守恒、450次SQL及15份计划完整。新工具只创建/清理显式命名隔离容器，未调用付费模型，未修改日常环境、默认offline、生产SQL或远端。第七阶段及离线退役仍未通过。

本轮本地链接/锚点与`git diff --check`通过；本地提交说明为 `test: profile resource usage and analytics SQL cost`，未推送远端。

## 2026年12月10日 segments 四列投影对照

以93e31dc为基线，仅将online.sql的`segments`从`s.*,c.root_id`改为`c.root_id,s.parent_id`，连同原来的effective_start/effective_end共四列。src保留完整字段，链检查、区间合并、人数去重、微秒及小时取整、质量问题和输出契约均不变。没有修改索引、缓存、池、准入、超时、work_mem或验收门槛。

新增显式启用的OnlineSqlProjectionBenchmarkTest：外部提供冻结基线，候选读取实际应用资源，断言两份SQL只有这一行差异。在同一个命名隔离PostgreSQL实例、同一100000预约段/80000根、1000用户/座位、10馆、10000候补数据上完成三轮；顺序为基线→候选、候选→基线、基线→候选。固定截止2026-12-07T01:00:00Z，每种SQL每阶段预热5次，单并发30次、双并发每客户端30次，五类SQL合计2700次普通执行，全部成功；每轮对每个版本的五类SQL各采三份计划，共90份。普通执行计时包含JDBC查询及取得结果，排除之后的JSON比较和事务收尾；获取连接单列记录，不将计划计时替代普通执行。

2026-12-10 00:03:52–00:23:17（Asia/Shanghai）完成A/B，Java25.0.5.1、PostgreSQL17.12、32个可见处理器、约3.86GiB最大堆。只读角色、REPEATABLE READ、2连接、5秒语句、32MiB work_mem、jit=off、force_custom_plan与诊断基线一致，暖缓存、不清缓存，不并行运行其他测试或构建。基线SQL SHA256为`90e2ea6e087e619281932732e7c97ed202693fe296b3aa5738c691565d4c4b2e`，候选为`20350427aa645f9f85ec165d8cfff14689bdfee641c46d6101e4ab4ad93d7bc9`。

独立比较保留全部字段、数值、null和重复行，仅消除聚合数组及对象键顺序差异。27个人工样例及各自缺失签到变体共54次基线/候选比较通过；年度DAY/WEEK/MONTH及七日查询，在未筛选/馆楼层区域筛选两种范围、开启小时结果下，测量前后各10次完整事实比较通过且前后哈希相同。年度断言根数80000、签到去重人数800、记录使用259200000秒、小时合计与总秒数相等。原有真实数据库回归覆盖链错误、重叠、微秒、跨日跨馆去重和筛选；新增证据检查确保比较不会忽略重复行、数值、日期或质量变化。

下表是每轮候选相对同轮基线的变化百分比，负值表示更快；最后两列为三个成对变化的中位数，不能解释为保证的生产收益。

| SQL / 并发 | 第1轮P95变化% | 第2轮P95变化% | 第3轮P95变化% | P50变化中位% | P95变化中位% |
| --- | --- | --- | --- | --- | --- |
| dashboard / 1 | -3.45 | -2.84 | +3.73 | -3.49 | -2.84 |
| comparison / 1 | -0.51 | +0.67 | +1.05 | -0.07 | +0.67 |
| annualDAY / 1 | -7.36 | -8.53 | -1.67 | -6.97 | -7.36 |
| annualWEEK / 1 | -7.43 | -8.55 | -2.62 | -6.52 | -7.43 |
| annualMONTH / 1 | -6.70 | -8.03 | -1.79 | -6.05 | -6.70 |
| dashboard / 2 | -2.73 | -4.47 | -0.88 | -2.82 | -2.73 |
| comparison / 2 | -0.27 | -5.12 | +4.60 | -0.95 | -0.27 |
| annualDAY / 2 | -4.82 | -5.65 | -2.67 | -6.57 | -4.82 |
| annualWEEK / 2 | -4.68 | -6.46 | -1.97 | -6.03 | -4.68 |
| annualMONTH / 2 | -5.58 | -5.96 | -2.70 | -6.63 | -5.58 |

年度三种查询每轮单/双并发的P50和P95均改善，但第三轮收益只有约1%–3%，不省略该波动。七日比较没有证明稳定改善：单并发P50中位基本持平、P95中位约+0.54ms；第三轮双并发P95约+3.82ms，前两轮分别略降及下降约5.1%。七日看板P95仅第三轮单并发约+2.06ms，其余五组下降。未见跨轮持续的明显七日或双并发退化，因此保留四列候选；这不构成零退化或任意数据规模收益承诺。

90份计划中segments宽度均从160降到48。年度计划根节点临时读/写块在各次都从2934/3096降到2054/2216（写块减少约28.4%），七日比较从69/69降到53/53，七日看板均为0。年度DAY/WEEK/MONTH计划Execution Time的9次中位分别从947.56/945.06/937.78ms降到895.45/890.45/880.07ms；七日比较计划中位反而从88.67升到90.98ms，不能把所有计划都描述为提速。单并发容器CPU均值约99.7%单核，双并发约199%单核；完成同量样本的每阶段用时从单并发76.3–77.7秒/双并发78.9–79.7秒降到70.8–75.1秒/74.5–78.1秒，主要变化是工作完成时间，而非满核计算时CPU百分比下降。

复现A/B（从仓库根目录，输出必须使用新目录）：

```sh
mkdir -p backend/target/sql-projection-input
git show 93e31dc:backend/src/main/resources/analytics/online.sql \
  > backend/target/sql-projection-input/baseline.sql
LIBSEAT_ONLINE_SQL_PROJECTION_BENCHMARK=true \
LIBSEAT_ONLINE_SQL_PROJECTION_BASELINE="$PWD/backend/target/sql-projection-input/baseline.sql" \
LIBSEAT_ONLINE_SQL_PROJECTION_OUTPUT=target/sql-projection-ab-new-run \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod \
  -Dtest=OnlineSqlProjectionBenchmarkTest,OnlineSqlProjectionEvidenceTest
```

A/B原始产物保留于忽略的backend/target/sql-projection-ab-20261210-0004/，包含两份SQL、每次时延、result.json、resources.jsonl、phase-markers.json、资源汇总、90份计划、独立verification.json及Surefire结果。测量前后核对既有正式容量结果、资源诊断结果和内核服务源码哈希不变；此前失败不重新判定。COMPLETE_AB_MEASUREMENT只表示完成三轮测量，业务正常峰值/SLO仍待校准，performanceGatePassed及retirementEligible仍为false。

保留候选后，执行完整后端回归（`mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dspring.profiles.active=prod`）：622项中609通过、13项按既有显式启用条件跳过，零失败、零错误。新增A/B也属于显式启用项，已另行成功运行，不与普通回归重复计数。隔离数据库、并发业务、AI适配器和报告兼容检查包含在全量回归中；原始Surefire与summary.json保留于忽略的backend/target/sql-projection-regression-20261210-0023/。再次确认源码与实际构建SQL哈希一致。

随后沿用OnlineResourceDiagnosticTest，执行写入对照、仅分析/混合4档、仅分析/混合8档五组，各60秒预热/120秒采样。分析工作流仍按既定十种操作顺序开放发起，每秒4/8个，5个驱动客户端、无排队或补发；模型为确定性替身。HTTP结果如下，错误均为ANALYTICS_BUSY，所有驱动丢弃均计未服务：

| 组别 | 计划/已发/错误/驱动丢弃 | 未服务率 | 写入次数/错误 | 写入P95最大增幅 |
| --- | --- | --- | --- | --- |
| writes | — | — | 16200 / 0 | 对照 |
| analysis@4 | 480 / 480 / 0 / 0 | 0% | — | — |
| mixed@4 | 480 / 480 / 0 / 0 | 0% | 15974 / 0 | +4.23% |
| analysis@8 | 960 / 632 / 3 / 328 | 34.48% | — | — |
| mixed@8 | 960 / 647 / 25 / 313 | 35.21% | 16030 / 0 | +5.53% |

五组恢复全部通过，分析连接峰值≤2、在途≤5；业务写入保护项继续满足原20%限制。**SQL计算成本改善得到同库三轮A/B支持，HTTP失败率下降没有得到证明，8档仍未通过。** 上一轮相同专项的analysis@8/mixed@8未服务率分别35.21%/33.33%；本轮仅分析略低、混合反而更高，不能只挑BUSY次数减少而忽略驱动丢弃。两轮HTTP发生在不同时间，不将差异全部归因于SQL，也不据此改判旧结果、调整拒绝率门槛或追加其他优化。

成功样本的七日看板/比较P95：analysis@4为512.66/360.75ms，mixed@4为538.16/397.52ms，analysis@8为1033.07/919.99ms，mixed@8为1046.79/1013.96ms。8档看板及混合比较仍超过原1000ms观察线；年度三类各组成功P95最高1683.24ms，不能以成功样本的年度时延抵消拒绝与驱动丢弃。业务正常容量/SLO依旧待独立校准。

本次专项运行时间为2026-12-10 00:29:17–00:47:35（Asia/Shanghai），命令如下：

```sh
LIBSEAT_ONLINE_RESOURCE_DIAGNOSTIC=true \
LIBSEAT_ONLINE_RESOURCE_OUTPUT=target/resource-projection-20261210-0029 \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineResourceDiagnosticTest
```

专项附带450次独立SQL均成功、年度总数断言通过、15份计划齐全。单/双并发执行并取得结果P95：dashboard为53.39/59.66ms，comparison为79.32/84.32ms，annualDAY为776.22/810.47ms，annualWEEK为773.28/818.89ms，annualMONTH为772.92/807.33ms。SQL阶段容器CPU仍约99.70%/199.24%单核，宿主归一化CPU约15.71%/19.30%，iowait约0.10%/0.09%；不据此宣称整机CPU已耗尽，也不将跨次时延差异全部当作优化收益。

产物保留于忽略的backend/target/resource-projection-20261210-0029/：result.json、原始资源及阶段记录、资源汇总、15份计划、verification.json、验证脚本、日志、Surefire及preflight.json。Maven退出0；独立复核确认预热/采样边界、HTTP计数守恒、原未服务分母、SQL样本/计划、业务保护、恢复及历史哈希，safetyFailures为空；没有把容量拒绝或驱动丢弃转为成功。measurementStatus=DIAGNOSTIC、businessAcceptanceStatus=PENDING_CALIBRATION、performanceGatePassed=false、retirementEligible=false。最终保留的生产差异只有四列投影，未修改日常库、默认offline、知识索引或收费模型配置；本地提交不推送远端，第七阶段及离线退役仍未通过。

## 2026年12月10日 sessions 窄投影快速筛选

按用户要求先做短测，以0c05f10为基线，仅在独立候选文件中将sessions的`r.*`换为`r.reservation_id,r.user_id,r.library_id,r.date,r.status,r.checkin_at`，连同原usage_ranges/usage_seconds共八列。生产online.sql保持0c05f10不变，segments四列优化继续保留，没有合入本次sessions候选。

为复用既有工具，OnlineSqlProjectionBenchmarkTest增加QUICK配置及SESSIONS单变量校验，允许显式提供候选文件；默认FULL仍为三轮、每类预热5次、每客户端采样30次。QUICK默认两轮，先基线→候选、再候选→基线，每种查询每阶段预热2次，单并发5次、双并发每客户端5次；五类SQL合计300次普通执行。仅在最后一轮对七日比较及年度DAY各保留一份基线/候选计划，共4份。QUICK即使覆盖为完整样本数，也只能标记DIAGNOSTIC；测试覆盖该规则、两种投影拒绝无关改动及完整事实比较规则，共4项通过。

2026-12-10 01:16:02–01:19:09（Asia/Shanghai）完成测量，约186.8秒（3分7秒，含隔离库启动、种子和事实核对）。同一命名隔离PostgreSQL17.12、Java25.0.5.1、100000预约段/80000根、原2连接和只读会话参数，固定截止2026-12-07T01:00:00Z。300次普通SQL零错误；27个人工样例及缺失签到变体共54次完整比较通过；测量前后各10次年度/七日、馆楼层区域筛选、小时及人数/秒数断言通过，前后事实哈希相同。比较仅忽略无序数组/对象键顺序，不忽略字段、数值、null或重复行。

以下为候选相对同轮基线的普通SQL执行P50变化，负值表示更快；每格仅5或10个样本，只用于筛选方向，不据此证明P95、HTTP失败率或正式容量。

| 查询 | 第1轮单并发% | 第2轮单并发% | 第1轮双并发% | 第2轮双并发% |
| --- | --- | --- | --- | --- |
| dashboard | -1.14 | +0.92 | -8.16 | +1.07 |
| comparison | -3.10 | +0.32 | -3.17 | -2.05 |
| annualDAY | -7.77 | -1.15 | -6.99 | -4.29 |
| annualWEEK | -3.09 | -3.85 | -3.50 | -5.26 |
| annualMONTH | -3.08 | -2.11 | -2.30 | -3.67 |

同量查询每阶段完成时间：单并发两轮从12.28/12.17秒降至11.74/11.86秒，双并发从12.95/12.82秒降至12.43/12.26秒。四组总耗时均下降，约2.5%–4.4%；七日查询仍有少量反向波动，不能描述为全部提速。代表性计划sessions宽度168→104；年度DAY根记录哈希表峰值内存13368→8399KiB（约减少37.2%），七日比较507→316KiB。年度临时读/写块仍为2054/2216，七日比较仍为53/53，没有观察到本次投影继续减少临时块。

结论：sessions候选通过正确性初筛，并显示值得继续确认的降耗信号；当前只保留试验产物，生产SQL尚未合入。没有运行全量后端回归、完整三轮大样本或4/8档HTTP负载，不将短测标记为正式验收。businessAcceptanceStatus=PENDING_CALIBRATION，performanceGatePassed=false，retirementEligible=false，旧失败结果及容量目标保持原状态。

本次实际命令（候选文件按上述唯一投影变更生成，路径位于忽略目录）：

```sh
LIBSEAT_ONLINE_SQL_PROJECTION_BENCHMARK=true \
LIBSEAT_ONLINE_SQL_PROJECTION_PROFILE=QUICK \
LIBSEAT_ONLINE_SQL_PROJECTION_TRIAL=SESSIONS \
LIBSEAT_ONLINE_SQL_PROJECTION_BASELINE="$PWD/backend/target/sessions-projection-input/baseline.sql" \
LIBSEAT_ONLINE_SQL_PROJECTION_CANDIDATE="$PWD/backend/target/sessions-projection-input/candidate.sql" \
LIBSEAT_ONLINE_SQL_PROJECTION_OUTPUT=target/sessions-projection-quick-20261210-0116 \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineSqlProjectionBenchmarkTest
```

产物在backend/target/sessions-projection-quick-20261210-0116/，含基线/候选SQL、逐次时延、4份计划、资源原始记录、verification.json、日志及Surefire；Maven退出0，采集无异常。基线SHA256为`20350427aa645f9f85ec165d8cfff14689bdfee641c46d6101e4ab4ad93d7bc9`，候选为`30db82bc74cf7710f373451d1f43dae25298210ae935f898eb686de3c6710b8b`；独立核对生产SQL、上一轮A/B及HTTP结果哈希均未改变。只提交快速筛选工具和本记录，不提交候选到生产、不推送远端。

## 2026年12月10日 其余四项优化初筛

按用户要求分别初筛质量检查、行数估算、长短查询调度和预聚合。四项均以当前生产SQL为独立基线（与0c05f10相同，SHA256为20350427aa645f9f85ec165d8cfff14689bdfee641c46d6101e4ab4ad93d7bc9），没有叠加sessions候选。各自使用重新初始化的命名隔离PostgreSQL、相同10万预约段种子和固定截止时间，串行执行，没有并行构建或测试。生产代码、SQL、池、超时、默认offline和日常数据均未改。

| 方向 | 测量时间 | 初筛结果 | 后续判断 |
| --- | --- | --- | --- |
| 质量检查父子连接 | 191.5秒 | 四组同量SQL耗时下降3.2%–5.5% | 值得确认 |
| 递归行数估算 | 185.1秒 | 四组同量SQL耗时下降10.8%–12.9% | 值得确认；需补深链及其他规模 |
| 长短查询调度原型 | 139.2秒 | 短查询成功P50下降约35%–50%，年度每轮多丢弃1次 | 有取舍，尚非真实HTTP结果 |
| 固定聚合快照预计算 | 103.6秒 | 年度DAY读取P50约3.8–4.1ms；构建/刷新约2.5秒 | 新鲜度和命中条件未解决，不能直接合入 |

质量检查只给CHAIN_IDENTITY_MISMATCH分支增加`s.parent_id is not null`，保留原连接和身份比较。原内连接已要求父ID匹配，该条件语义等价，帮助优化器提前缩小子记录集合。估算项保持SQL字节完全相同，仅在各次隔离事务内显式比较`recursive_worktable_factor=10`与1；两侧仍为32MiB work_mem、jit=off、force_custom_plan、5秒语句和2连接。因子1在测量前固定，不按拒绝率调整，也没有修改服务器或生产会话的默认设置。

这两项复用QUICK：两轮反向对照、每类预热2次、单并发5次/双并发每客户端5次，每项300次普通SQL执行全部成功、4份代表性计划完整。各自54次人工样例/缺失签到变体比较，以及测量前后各10次年度、七日、筛选和小时完整事实比较通过且前后哈希相同。只消除无序数组和对象键的顺序差异。各组同量查询耗时变化如下，负值更快：

| 方向 | 第1轮单并发% | 第2轮单并发% | 第1轮双并发% | 第2轮双并发% |
| --- | --- | --- | --- | --- |
| 质量检查 | -3.65 | -3.18 | -5.13 | -5.54 |
| 递归估算 | -11.76 | -10.76 | -12.36 | -12.85 |

年度DAY计划：质量检查临时读/写块2054/2216→1052/1214，计划时间905.08→865.16ms；递归估算项的src估算1707213→275043行，实际均100000行，临时读/写块2054/2216→105/267，计划时间897.01→810.88ms。计划计时不替代普通SQL时延，因子1仍有估算误差，也不能据单层续约种子断言适合所有深链或业务分布。

调度采用真实SQL的受控原型，双方预借同样两条连接，最多5个客户端，唯一调度等待阶段限1秒；SQL仍限5秒。原型比较FIFO与短查询优先，等待满500ms的旧请求优先保护；不改变计算SQL。固定每秒8次，十次循环为7次七日查询（dashboard/comparison）及年度DAY/WEEK/MONTH各一次。每组5秒预热、20秒采样，两轮反向顺序，共640次计划请求，所有丢弃及等待超时计未服务，无补发。该循环替代了原HTTP的趋势/报告/候补等操作，**不是原生Hikari或真实十类HTTP容量的A/B**。

| 调度组 | 计划/已发/等待错误/驱动丢弃 | 短查询成功P50 ms | 年度成功P50 ms | 年度驱动丢弃 |
| --- | --- | --- | --- | --- |
| 第1轮 FIFO | 160 / 108 / 1 / 52 | 476.15 | 1067.78 | 5 |
| 第1轮 短优先 | 160 / 123 / 0 / 37 | 239.04 | 959.63 | 6 |
| 第2轮 FIFO | 160 / 106 / 0 / 54 | 588.56 | 1055.95 | 3 |
| 第2轮 短优先 | 160 / 119 / 0 / 41 | 383.42 | 1008.17 | 4 |

短查询成功样本的等待P50分别从398.72/500.00ms降到157.22/323.04ms；年度每轮各多丢1次，不能只报告短查询改善。每组资源峰值2条执行连接、3个等待请求，结束均归还连接并通过真实探针；唯一等待错误分类为原型DISPATCH_BUSY，没有冒充应用ANALYTICS_BUSY。6项工具规则通过，包含优先级、老请求保护、超时票据清理、连接归还、单变量边界和短测状态规则。

预聚合初筛具体实现为**整份聚合结果的固定快照预计算**，尚未实现增量汇总。隔离库内表按SQL哈希、全部参数及asOf精确索引，只存5种查询的聚合JSON，人数仍由完整期间SQL重新去重。每次构建在单个REPEATABLE READ事务内生成五份结果并原子提交，构建与读取分开计时；构建独占隔离写入连接，没有测它与业务及缓存读取并发时的资源和写入保护。两轮单/双并发共300次普通读取均成功，缓存与原SQL五类完整事实在测量前后均一致，人数去重断言仍为800。

该固定高重复样例中，单并发25次/双并发50次读取的每组基线耗时12.26–12.77秒，快照读取约77–89ms；每组另计完整刷新2.48–2.51秒，包含该刷新后约2.56–2.59秒，下降约78.8%–79.9%。这依赖同一组键反复读取，首次构建仍需执行完整计算，没有测真实命中率。馆、楼层、区域、小时、日期或截止时间变化均验证为未命中，不返回伪造的零值。

模拟修正一条历史预约后，在相同asOf下旧快照确实变旧；约2.46秒刷新后重新与实时SQL一致。当前接口每次建立新快照并给出新asOf，按现有精确键自然不会持续命中；接受共享快照、刷新周期和历史修正失效规则需要另行确定。**快读收益不代表当前实时契约可以直接套用，该项新鲜度验收保持PENDING。**

实际入口分别为：

```sh
# 前两项沿用 QUICK，并显式提供冻结基线/候选文件
LIBSEAT_ONLINE_SQL_PROJECTION_BENCHMARK=true \
LIBSEAT_ONLINE_SQL_PROJECTION_PROFILE=QUICK \
LIBSEAT_ONLINE_SQL_PROJECTION_TRIAL=QUALITY_PARENT \
LIBSEAT_ONLINE_SQL_PROJECTION_BASELINE="$PWD/backend/target/additional-screen-input/baseline.sql" \
LIBSEAT_ONLINE_SQL_PROJECTION_CANDIDATE="$PWD/backend/target/additional-screen-input/quality.sql" \
LIBSEAT_ONLINE_SQL_PROJECTION_OUTPUT=target/quality-parent-quick-new \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineSqlProjectionBenchmarkTest
# 估算项 TRIAL=RECURSIVE_ESTIMATE，CANDIDATE也指向baseline.sql，另用新输出目录
LIBSEAT_ONLINE_SCHEDULING_SCREEN=true \
LIBSEAT_ONLINE_SCHEDULING_SCREEN_OUTPUT=target/scheduling-screen-new \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineSchedulingScreenTest
LIBSEAT_ONLINE_PREAGGREGATION_SCREEN=true \
LIBSEAT_ONLINE_PREAGGREGATION_SCREEN_OUTPUT=target/preaggregation-screen-new \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlinePreaggregationScreenTest
```

原始产物分别在忽略的backend/target/quality-parent-quick-20261210-0125/、recursive-estimate-quick-20261210-0130/、scheduling-screen-20261210-0135/、preaggregation-screen-20261210-0138/，含result.json、verification.json、日志及SQL/计划/逐次记录；公共核对脚本和汇总在backend/target/additional-screen-input/。四次实验均退出0，独立复核了样本数、结果一致性、计划、刷新成本、请求守恒及历史哈希，生产SQL/服务及既有结果哈希不变。所有记录均为DIAGNOSTIC，业务容量继续PENDING_CALIBRATION，performanceGatePassed/retirementEligible均false。本轮没有运行完整后端回归或4/8档HTTP验收，也没有合入任何生产候选；各项收益不能相加。

## 2026年12月10日 质量检查＋行数估算组合短测

按用户要求只测优先级1＋2：在当前生产SQL基线上，组合候选增加父子身份检查的`parent_id is not null`过滤，并在每次隔离事务内设置recursive_worktable_factor=1；基线显式设置10。没有叠加sessions窄投影。新增QUALITY_AND_ESTIMATE试验类型，SQL差异只允许原质量检查的等价过滤，其他SQL字段和公式必须相同；5项工具规则测试通过，包含组合必须同时启用预定SQL改动和估算设置的检查。

2026-12-10 01:54:27–01:57:28（Asia/Shanghai）完成测量，180.6秒，约3分1秒。沿用同库QUICK：两轮顺序分别为基线→候选、候选→基线，每类预热2次、单并发采样5次、双并发每客户端5次，五类查询合计300次普通SQL执行全部成功，另保留4份代表性计划。仍为10万预约段/8万根、固定截止2026-12-07T01:00:00Z、2连接、32MiB work_mem、jit=off、force_custom_plan及原超时。54次人工样例/缺失签到变体，以及测量前后各10次年度、七日、筛选、小时及人数/秒数完整事实比较通过，前后事实哈希相同。

| 对照组 | 基线同量SQL秒 | 组合秒 | 耗时变化% |
| --- | --- | --- | --- |
| 第1轮单并发 | 12.46 | 10.76 | -13.64 |
| 第2轮单并发 | 12.17 | 10.60 | -12.90 |
| 第1轮双并发 | 12.99 | 11.08 | -14.64 |
| 第2轮双并发 | 12.90 | 10.89 | -15.52 |

各组普通执行P50均下降：年度三类约11.1%–15.6%，七日看板约13.1%–17.4%，七日比较约25.9%–31.0%。每类每组只有5或10个样本，以上仅用于初筛，不据此证明P95或HTTP失败率。年度DAY计划临时读/写块2054/2216→105/267，src估算1708627→275197行、实际均100000行；七日比较临时读/写块53/53→0/0。计划时间分别为年度907.63→806.46ms、比较90.58→63.32ms，单份计划不是时延验收。

结论：组合相对当前基线存在重复的降耗信号，可以继续候选确认。此次没有同轮对照“仅估算项”，不能把与此前单项数字的差异视为严格增量或协同收益，也不能将单项百分比相加。仍需其他数据规模、深链以及最终负载验证；本轮不运行全量后端回归或4/8档HTTP，不合入生产SQL或参数。状态DIAGNOSTIC，业务容量PENDING_CALIBRATION，performanceGatePassed/retirementEligible均false。

实际命令：

```sh
LIBSEAT_ONLINE_SQL_PROJECTION_BENCHMARK=true \
LIBSEAT_ONLINE_SQL_PROJECTION_PROFILE=QUICK \
LIBSEAT_ONLINE_SQL_PROJECTION_TRIAL=QUALITY_AND_ESTIMATE \
LIBSEAT_ONLINE_SQL_PROJECTION_BASELINE="$PWD/backend/target/quality-estimate-combo-input/baseline.sql" \
LIBSEAT_ONLINE_SQL_PROJECTION_CANDIDATE="$PWD/backend/target/quality-estimate-combo-input/candidate.sql" \
LIBSEAT_ONLINE_SQL_PROJECTION_OUTPUT=target/quality-estimate-combo-quick-20261210-0154 \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineSqlProjectionBenchmarkTest
```

产物在忽略的backend/target/quality-estimate-combo-quick-20261210-0154/，含两份SQL、完整逐次时延、资源记录、4份计划、verification.json、日志和Surefire。Maven退出0；独立复核样本/计划数量、结果哈希、实际计划中的因子1，以及生产源码、构建SQL和此前五项初筛结果哈希未变。只本地提交测试工具和记录，未推送远端。

## 2026年12月10日 1＋2基础上的 sessions 增量短测

按用户要求比较1＋2与1＋2＋3。基线SQL直接冻结上一轮组合的candidate.sql，双方保留质量检查父ID非空过滤，recursive_worktable_factor均为1；唯一增量为sessions从`r.*`收窄至原先定义的八列。新SESSIONS_ON_COMBINED类型强制检查基线已含质量过滤、候选只有投影差异，两侧因子和证据元数据均使用实际值1。6项工具规则测试通过，包含错误基线、丢失质量过滤和估算因子边界。

2026-12-10 02:02:15–02:05:02（Asia/Shanghai）完成测量，167.2秒，约2分47秒。保持同库QUICK两轮反向顺序、每类预热2次、单并发5次/双并发每客户端5次；同一10万段/8万根固定种子和截止时间、2连接、原32MiB/5秒等设置。300次普通SQL全部成功；54次人工样例/缺失签到变体，测量前后各10次年度、七日、馆楼层区域筛选及小时完整事实比较通过，前后哈希一致；4份代表性计划齐全。

| 对照组 | 1＋2同量SQL秒 | 1＋2＋3秒 | 增量耗时变化% |
| --- | --- | --- | --- |
| 第1轮单并发 | 10.66 | 10.21 | -4.24 |
| 第2轮单并发 | 10.92 | 10.15 | -7.00 |
| 第1轮双并发 | 11.11 | 10.61 | -4.55 |
| 第2轮双并发 | 11.24 | 10.73 | -4.50 |

年度三类各组P50均下降，约3.2%–8.6%；七日比较下降约2.1%–5.6%。七日看板第1轮单并发及第2轮双并发P50分别上升约1.01%/0.96%（约0.45/0.43ms），另两组下降约2.00%/3.94%，不描述为全部提速。样本仅5或10个，不能据此证明P95或HTTP失败率改善。

年度计划sessions宽度168→104，根记录哈希表峰值13368→8399KiB，约减少37.2%；临时读/写块仍为105/267，七日比较两侧均0/0，没有观察到额外临时块下降。年度单份计划时间820.96→796.47ms，比较66.37→66.09ms。全部基线及候选EXPLAIN settings均确认recursive_worktable_factor=1，避免误把再次降低估算因子的收益算到投影上。

结论：在1＋2基础上，sessions仍显示增量降耗信号，可以将1＋2＋3作为后续确认候选。各组完成同量工作均更快，七日看板存在微小反向波动；没有证明零退化或生产容量改善。生产SQL和参数尚未合入，下一阶段仍需针对深续约链及其他规模确认因子1的适用性，再决定最终负载验证。状态保持DIAGNOSTIC、PENDING_CALIBRATION，performanceGatePassed/retirementEligible均false；没有运行全量后端或4/8档HTTP。

实际命令：

```sh
LIBSEAT_ONLINE_SQL_PROJECTION_BENCHMARK=true \
LIBSEAT_ONLINE_SQL_PROJECTION_PROFILE=QUICK \
LIBSEAT_ONLINE_SQL_PROJECTION_TRIAL=SESSIONS_ON_COMBINED \
LIBSEAT_ONLINE_SQL_PROJECTION_BASELINE="$PWD/backend/target/combined-sessions-increment-input/baseline.sql" \
LIBSEAT_ONLINE_SQL_PROJECTION_CANDIDATE="$PWD/backend/target/combined-sessions-increment-input/candidate.sql" \
LIBSEAT_ONLINE_SQL_PROJECTION_OUTPUT=target/combined-sessions-increment-quick-20261210-0201 \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineSqlProjectionBenchmarkTest
```

产物在忽略的backend/target/combined-sessions-increment-quick-20261210-0201/，包含基线/候选SQL、逐次时延、资源记录、4份计划、verification.json、日志及Surefire。Maven退出0；独立核对基线等于上一轮组合候选、实际因子1/1、样本/计划数量和事实哈希，并确认生产源码、构建SQL和此前六项结果哈希未变。只本地提交工具与记录，未推送远端。

## 2026年12月10日 1＋2＋3规模与深链确认

按用户要求继续确认1＋2＋3，生产SQL/设置保持原样。新增显式启用的OnlineCandidateRobustnessTest，基线为当前生产SQL、估算因子10；主候选冻结上一轮1＋2＋3 SQL、因子1。另用完全相同的候选SQL、因子10作为深链计时控制，区分SQL投影/过滤与估算因子的作用。候选与基线只允许预定的质量过滤、sessions投影两处文本差异。

测量前固定四个场景：2.5万/20万段的单层续约，10万段的续约深度4/12（不含根，完整链分别5/13节点）。均80%根、20%子段，1000用户/座位、10馆，覆盖原365天。根使用1小时，每个完整续约链合计30分钟，子段长度随深度为1800/450/150秒；未满整链的尾组按实际子段计算。保持总段数和子段占比时，具有续约的根数会随深度变化，不能把各场景收益直接当作深度函数。

2026-12-10 02:14:33–02:19:57（Asia/Shanghai）完成，324.0秒，约5分24秒。每场两轮反向顺序、单/双并发、每类预热1次、每客户端采样3次，只对七日比较和年度DAY计时；深链场景额外计时同SQL因子10。共360次计时查询全部成功，保留10份年度计划。保持2连接、32MiB work_mem、jit=off、force_custom_plan及原5秒语句上限；异常会保留失败阶段并令测试失败，没有扩大超时或重试。

| 场景 | 根预约数 | 主候选相对生产基线的同量耗时下降 | 因子1相对同SQL因子10的下降 |
| --- | --- | --- | --- |
| 2.5万段，深度1 | 20000 | 9.8%–14.8% | 未单独计时 |
| 20万段，深度1 | 160000 | 16.2%–19.3% | 未单独计时 |
| 10万段，深度4 | 80000 | 25.9%–26.8% | 21.1%–22.2% |
| 10万段，深度12 | 80000 | 35.2%–36.8% | 31.7%–32.8% |

每个范围包含两轮单/双并发四组，全部组合同量耗时下降；本次计时的年度DAY和七日比较P50也都下降。样本仅3或6个，继续按诊断记录，不证明P95或HTTP失败率。计划确认深度4的walk实际60000行、工作表扫描5轮；深度12为146650行、13轮，确实执行了递归。年度单份计划时间：深度4生产1074.51ms、候选因子10为984.40ms、因子1为814.32ms；深度12分别1453.16/1390.81/947.51ms。计划时间不等同普通执行时延，也不与节点包含时间相加。

正确性验证使用五类原始SQL、未筛选及馆楼层区域筛选两种范围，每场测量前后各10组完整事实比较；年度DAY及七日dashboard带小时结果，WEEK/MONTH仍核对各自完整聚合。主候选及同SQL因子10均逐项匹配生产基线，前后哈希相同。人工预期年度使用秒数依次64800000、518400000、237600000、232798800，根数如表、去重人数均800；年度DAY小时之和与总秒数相等，健康样本质量问题为空。2项数据规则测试核对独立预期与非法深度/截断区间，连同原6项证据规则共8项通过。

另外，54次原人工/缺失签到样例比较通过。真实PostgreSQL上的1000段、深度12样本分别测试健康链、末段移出父链日期后只查末段所在日期、根指回末段成环。三种SQL/因子组合的完整事实均一致，窗口外祖先仍被发现，CHAIN_IDENTITY_MISMATCH及RENEWAL_CYCLE计数保持非零；没有为提速跳过这些异常或关闭外键。

本轮有限场景未发现因子1只适合浅链，1＋2＋3可继续作为最终候选。但数据仍为固定1000用户/座位的合成分布，不能推广至任意规模、偏斜或链深；本轮没有运行完整后端回归及4/8档HTTP，不能宣告容量验收通过。生产SQL及参数尚未修改；状态DIAGNOSTIC、businessAcceptanceStatus=PENDING_CALIBRATION、performanceGatePassed=false、retirementEligible=false。

实际命令：

```sh
LIBSEAT_ONLINE_CANDIDATE_ROBUSTNESS=true \
LIBSEAT_ONLINE_CANDIDATE_ROBUSTNESS_SQL="$PWD/backend/target/candidate-robustness-input/candidate.sql" \
LIBSEAT_ONLINE_CANDIDATE_ROBUSTNESS_OUTPUT=target/candidate-robustness-20261210-0214 \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineCandidateRobustnessTest
```

候选文件与上一轮1＋2＋3哈希一致。忽略的backend/target/candidate-robustness-20261210-0214/保留result.json、逐次时延、基线/候选SQL、10份计划、verification.json、日志及Surefire；独立复核脚本在candidate-robustness-input/verify.py。退出0，failures为空；复核确认360个样本、预期总量、递归行数及实际因子、历史/生产源码和构建SQL哈希均未改变。仅本地提交测试和本记录，未推送远端。

## 2026年12月10日 最终候选服务接入与HTTP对照

按用户要求将1＋2＋3接入实际OnlineAnalyticsService和应用SQL，在隔离应用完成服务级验证。SQL仅增加父子身份检查的非空父ID过滤、收窄sessions投影；服务仅增加`SET LOCAL recursive_worktable_factor=1`，不改数据库全局或连接初始化的默认因子。池2、在途5、获取1秒、事务/语句5秒、work_mem=32MiB、jit=off、force_custom_plan、指标/质量/鉴权/快照语义及默认offline保持不变，没有新增结果缓存、索引或迁移。

完整后端回归退出0：634项中618通过、16项按显式启用条件跳过，零失败、零错误。新增真实数据库用例在服务读取期间检查事务活跃、只读、REPEATABLE READ及因子1；成功和质量异常之后各同时借出两条连接，确认因子均恢复调用前默认值、活跃连接回收为零。回归覆盖原权限、快照、质量、超时、并发、AI适配器及报告兼容；SQL源码/构建产物与已确认候选哈希相同。原始报告和汇总在backend/target/final-service-validation/full-regression-reports/及full-regression-summary.json。

HTTP对照使用相邻串行的两个独立PostgreSQL及实际Spring应用。基线为d1c8fbd独立worktree的原生产SQL/服务，候选为当前应用源码；两边使用哈希一致的OnlineAcceptanceHarness及OnlineResourceDiagnosticTest。仅增强测试工具：HTTP_ONLY跳过已经完成的独立SQL采样/计划，五组HTTP仍各60秒预热/120秒采样，顺序为写入、仅分析4、混合4、仅分析8、混合8，固定十种操作、最多5个驱动客户端、无排队/补发，模型为替身。原拒绝及驱动丢弃全部计未服务，写入20%保护线、资源及恢复条件不变。

每边负载前后均通过真实年度DAY/WEEK/MONTH接口核对80000根、800名去重签到用户、259200000使用秒数和固定asOf；完整period（含每日/桶/质量）保存哈希，要求同边前后及基线/候选一致。每组还核对实际服务dashboard成功请求的SQL计数，基线每次7条、候选8条，多出的事务内设置包含在实际开销内。测试工具的directSqlRecursiveFactor仅服务可选独立SQL模式，本轮HTTP设置由各自真实服务源码决定。

基线SQL SHA256为`20350427aa645f9f85ec165d8cfff14689bdfee641c46d6101e4ab4ad93d7bc9`，候选为`e239358c39342dfde34dbbbd3ea564713c825cca11f5892b0eb9551916382884`；代码、工具及隔离目录哈希在final-service-validation/http-ab-preflight.json。两边的输入结构相同、身份为同规模独立种子，未切换日常服务、操作日常库或调用付费模型。这里只完成一次相邻配对，不将跨日期历史结果拿来替代本轮基线，也不声称宿主状态波动已被完全消除。

基线于2026-12-10 16:17:25–16:32:39、候选于16:33:43–16:48:56（Asia/Shanghai）完成。两边负载前后年度事实及跨版本完整period哈希一致，所有业务/分析请求错误为零，资源峰值≤2连接/5在途，五组恢复均通过。HTTP未服务计数如下；所有未服务均为驱动丢弃，没有按未发出而排除分母：

| 组别 | 基线计划/已发/错误/丢弃 | 候选计划/已发/错误/丢弃 | 基线→候选未服务率 |
| --- | --- | --- | --- |
| analysis@4 | 480 / 480 / 0 / 0 | 480 / 480 / 0 / 0 | 0%→0% |
| mixed@4 | 480 / 480 / 0 / 0 | 480 / 480 / 0 / 0 | 0%→0% |
| analysis@8 | 960 / 865 / 0 / 95 | 960 / 960 / 0 / 0 | 9.90%→0% |
| mixed@8 | 960 / 853 / 0 / 107 | 960 / 956 / 0 / 4 | 11.15%→0.42% |

写入次数（均零业务及准备错误）：基线对照17000、混合4档16700、混合8档16620；候选对照17070、混合4档15328、混合8档16710。基线混合4/8档写入P95最大增幅分别5.86%/8.78%；候选分别29.73%/3.91%。**候选混合4档有五项超过原20%保护线，本轮不放行。** 具体数值均相对候选自己的写入对照，不使用另一版本的基线替代：

| 写入动作 | 候选写入对照P95 ms | 候选混合4档P95 ms | 增幅% |
| --- | --- | --- | --- |
| checkout | 3.8267 | 4.6823 | 22.36 |
| checkoutRenewalRoot | 4.3521 | 5.4224 | 24.59 |
| releaseAndNotify | 5.3680 | 6.6298 | 23.51 |
| waitlistConfirm | 5.7228 | 7.4243 | 29.73 |
| reservationMatch | 5.2350 | 6.5919 | 25.92 |

端到端成功P95也没有全面改善。4档仅分析看板/比较从212.07/90.26ms升到457.84/301.90ms，年度DAY从649.26升到824.63ms；混合4档分别从294.56/129.41/727.82升到574.24/416.81/1006.46ms。8档则改善：仅分析看板/比较450.47/401.02→327.50/256.70ms，年度DAY652.70→533.69ms；混合8档分别585.63/535.07/742.55→409.97/339.50/595.67ms。本轮全部成功及已发请求P95仍低于原七日1000ms/年度3000ms观察线；绝对时延未越线不能抵消写入保护失败或四档相对回退。

资源采样显示宿主负载有明显变化：仅分析4档基线/候选的全核归一化CPU均值5.30%/24.09%，混合4档13.81%/38.79%；各自写入对照为10.43%/9.59%，混合8档为16.4%/14.8%。IOwait也由基线约2.6%–3.0%变为候选4/8档约0.1%–0.7%。环境变化是影响因素的线索，不能据此证明代码造成或没有造成写入退化，也不将本轮8档差异全部归因于代码。没有选择性删除4档结果、放宽20%或重跑挑选通过样本。

两个压测Maven均退出0，表示按协议完成采集及事实校验；独立保护复核对基线退出0、候选退出1。候选verification.json保留五个mixed@4写入保护失败，comparison.json判定WITHDRAW_CANDIDATE_PENDING_WRITE_IMPACT_REVIEW。业务容量仍PENDING_CALIBRATION，performanceGatePassed及retirementEligible均false，第七阶段和离线退役仍未通过。

实际入口（两次串行）：

```sh
LIBSEAT_ONLINE_RESOURCE_DIAGNOSTIC=true \
LIBSEAT_ONLINE_RESOURCE_HTTP_ONLY=true \
LIBSEAT_ONLINE_RESOURCE_RECURSIVE_FACTOR=10 \
LIBSEAT_ONLINE_RESOURCE_OUTPUT="$PWD/backend/target/final-service-validation/http-baseline" \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q \
  -f backend/target/final-http-baseline/backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineResourceDiagnosticTest
LIBSEAT_ONLINE_RESOURCE_DIAGNOSTIC=true \
LIBSEAT_ONLINE_RESOURCE_HTTP_ONLY=true \
LIBSEAT_ONLINE_RESOURCE_RECURSIVE_FACTOR=1 \
LIBSEAT_ONLINE_RESOURCE_OUTPUT="$PWD/backend/target/final-service-validation/http-candidate" \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineResourceDiagnosticTest
```

证据位于忽略的backend/target/final-service-validation/：每边result.json、resources.jsonl、阶段记录、资源汇总、verification.json、日志及Surefire，另有完整回归、comparison.json、preflight和独立verify-http.py。两边实测源码及SQL/服务字节码已冻结在各自source-snapshot/，复核脚本据冻结快照验证，避免后续工作树恢复影响证据。完整候选保存为本地试验版本，随后恢复已验证生产实现，工具和本次失败记录保留；未修改日常环境或推送远端。

完整候选及真实事务设置回归用例保存于本地试验提交`cbff7af`。由于写入保护未通过，最终恢复online.sql、OnlineAnalyticsService和该集成测试文件至d1c8fbd，保留此前已验证的segments四列优化；恢复对应运行指南，未将质量过滤、sessions八列或因子1留在生产实现中。HTTP_ONLY、事实探针和原始失败证据保留，独立SQL控制的默认因子也恢复为10。后续应在宿主负载可比时针对写入对照和混合4档复核；本次失败不会被覆盖或重判。

恢复后对OnlineAnalyticsIntegrationTest、OnlinePhaseFourIntegrationTest、OnlineAdaptersHttpTest、OnlineSqlProjectionEvidenceTest定向复验61项全部通过、零跳过，不与候选完整回归叠加计数。再次核对三个恢复文件与d1c8fbd字节一致，构建SQL及服务字节码与实测基线冻结快照一致。withdrawal.json及withdrawal-regression-summary.json保存复验与恢复证据；基线和候选的独立脚本在恢复后仍分别返回0和1，五个原保护失败保持不变。

## 2026年12月10日 混合4档写入退化原因排查

重新分析上述完整HTTP对照的逐秒原始计数。宿主CPU以逻辑核数计，减去本次PostgreSQL容器CPU及测试JVM CPU后，得到“其余CPU”估计量；它也包含内核、代理和采样误差，不能直接视作某个外部进程的精确用量。

| 采样组 | 基线其余CPU平均核数 | 候选其余CPU平均核数 |
| --- | --- | --- |
| 写入对照 | 1.14 | 0.90 |
| 仅分析4档 | 0.71 | 6.62 |
| 混合4档 | 1.08 | 8.54 |
| 混合8档 | 0.98 | 0.81 |

候选混合4档的四个连续约30秒窗口，其余CPU依次约7.52、10.43、9.85、6.28核，并非仅一个尖峰。原基线和候选对应阶段均无新增死锁，分析连接活动采样主要为CPU执行或可运行；候选临时文件写入约226MB，基线约2554MB，减少约91%。这些证据不支持“候选临时文件IO显著增加”的解释。旧采样没有业务写连接等待、外部进程计数和逐笔写入时间，不能排除短锁等待，也无法恢复当时具体哪个进程造成负载，不能仅凭全阶段平均值认定唯一根因。宿主还有空闲CPU，不能把其余CPU上升直接等同于CPU总容量耗尽。

新增显式启用的OnlineWriteImpactDiagnosticTest，只执行写入对照与mixed@4，各30秒预热、60秒采样，沿用原十种业务和分析操作、4次/秒分析、最多5个驱动客户端及原资源配置。额外记录逐笔写入起止单调时钟，耗时与汇总使用同一数值，事件在负载结束后落盘。详细ResourceSampler仅在此入口启用：采集隔离库全部客户端的角色/状态/等待/阻塞者数量、可见宿主进程stat及GC累计时间；不采集查询内容、进程命令行或凭据。默认完整诊断仍只采分析连接。1Hz快照不能证明不存在毫秒级等待。

补测前冻结协议：候选cbff7af先测，原基线d1c8fbd后测，反转上次顺序；同组两版其余CPU平均差不超过1核、且每组平均不超过2核，才称宿主背景负载基本可比。该规则只限定本轮诊断可比性，不是容量或性能放行阈值。所有结果保留，不按写入是否通过来选择重跑。两边均使用相同哈希的工具，各自独立种子、PostgreSQL及真实HTTP应用；生产实现继续保持已回退版本，未切换日常环境。仍按原20%计算写入影响，并保留PENDING_CALIBRATION、performanceGatePassed=false、retirementEligible=false。

复用入口（当前生产源码运行的是基线；测候选须使用保留的候选隔离worktree）：

```sh
LIBSEAT_ONLINE_WRITE_IMPACT_DIAGNOSTIC=true \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineWriteImpactDiagnosticTest
python3 backend/scripts/analyze_online_write_impact.py <诊断输出目录>
```

analyze_online_write_impact.py按阶段和30秒窗口汇总资源与写入P95，核对逐笔事件数、错误数及P95与HTTP汇总完全一致；PID重用、计数器重置、缺失计数及不可用GC时间保持未知。分析不改变验收状态，缺少旧事件文件时明确标为writeTimelineAvailable=false。

本轮两边均按协议完成，候选于17:08–17:11、基线于17:12–17:15运行（Asia/Shanghai）。SQL及服务字节码分别与上次完整对照中对应版本的冻结产物完全一致，避免将不同实现混作复测。两边年度DAY/WEEK/MONTH完整period事实哈希在负载前后、跨版本及对照原完整测试均一致；分析240次计划、240次已发、零错误、零丢弃；所有业务和准备错误为零，连接/在途峰值未越2/5，恢复检查通过。真实dashboard每次SQL语句仍分别为候选8条、基线7条。

| 本轮短测 | 基线 | 候选 |
| --- | --- | --- |
| 写入对照次数 | 8490 | 8490 |
| 混合4档写入次数 | 8370 | 8400 |
| 十种写入P95最大增幅 | 14.09% | 6.74% |
| 写入对照其余CPU平均核数 | 1.15 | 0.89 |
| 混合4档其余CPU平均核数 | 0.59 | 1.45 |
| 混合4档看板成功P95 ms | 247.11 | 179.00 |
| 混合4档年度DAY成功P95 ms | 684.47 | 613.21 |

满足事先冻结的背景CPU可比规则；两边1Hz业务/分析活动采样均未捕获锁阻塞，逐笔事件计数及P95与HTTP汇总完全吻合。详细采样平均约14–16ms/秒、最大约33ms；包含宿主进程扫描的测量开销已记录，双方均启用，不能声称零开销。本次仅几十次每类分析请求，不将P95差值当作精确稳定收益。

结论：已确定原完整对照的4档存在明显宿主背景CPU不平衡；背景负载干扰是目前解释原异常的最强线索。在背景CPU基本可比、反转版本顺序的短测中，没有复现候选22%–30%的写入退化。仍无法确认原干扰的具体进程、调度/频率/缓存机制，也没有重复配对或受控干预来证明唯一因果关系；短测也不能排除长时运行、原阶段顺序或GC影响。因此不将原异常定性为已修复，不恢复候选、不重判完整验证通过，容量验收和离线退役状态保持不变。

证据位于忽略目录backend/target/write-impact-cause/：preflight.json含测试前版本/工具哈希及可比规则，previous-sha256.json保护原完整对照数据，candidate/及baseline/各含源码/字节码快照、真实HTTP结果、逐秒资源、逐笔写入、阶段记录、Surefire及cause-analysis.json。comparison.json及verify-cause.py独立复核事实、计数、真实语句数、写入影响和资源可比性，原完整对照全部JSON/JSONL哈希保持不变；original-*-cause-analysis.json可从旧采样重复得到上述线索。

工具定向回归ResourceSamplerTest及AcceptancePolicyTest共11项通过；两个需显式启用的诊断入口默认跳过，确认普通测试不会启动压力负载。每个版本实测的诊断入口及ResourceSamplerTest各2项通过。Python分析器及既有资源分析共11项通过，覆盖CPU单位、缺失/重置/PID重用、等待角色划分，以及混合组含分析请求时仅核对十种写入事件并拒绝漏记。生产SQL/服务与此前回退版本保持一致。

## 2026年12月10日 完整HTTP重跑与宿主进程留痕

按用户要求补齐完整入口的采集并重跑。OnlineResourceDiagnosticTest现在默认启用详细ResourceSampler，记录宿主可见进程的原始stat、可执行文件路径和cgroup，包含PID、名称、父PID、启动时钟及CPU累计计数；路径不可读时明确保存UNAVAILABLE，不读取命令行、环境变量或凭据。读取身份后复读stat，分析器仅在启动时钟一致时关联身份，拒绝采集期间PID复用或进程消失导致的错误归因。记录隔离数据库全部客户端的角色/状态/等待/阻塞者数量及测试JVM的GC累计时间；所有这些记录均为1Hz，不能覆盖每一次短等待或短命进程。

完整入口还记录纯写入、混合4档和混合8档逐笔写入的起止单调时钟、耗时、操作和结果，耗时与HTTP汇总使用相同数值；每组负载结束后追加落盘，异常退出路径也保存仍在内存的事件。分析器扩展到完整五组协议，从阶段标记识别三个写入组，独立核对全部事件数、错误数及P95，并输出十二个30秒写入窗口及对应资源、进程身份和CPU用量。旧的两组短诊断数据仍可读取。

本轮保留原五组顺序：写入、仅分析4、混合4、仅分析8、混合8，各60秒预热和120秒采样；基线d1c8fbd先测，候选cbff7af后测，两个独立应用/PostgreSQL串行运行。两版工具源码哈希一致，生产SQL/服务分别与原完整对照版本相同，仍沿用原池2、在途5、获取1秒、事务/语句5秒及20%写入保护线。仅运行HTTP_ONLY，不重复已完成的独立SQL与EXPLAIN采样。主工作树生产实现保持回退版本，不恢复候选、不调整容量目标。

测试前将协议、版本和工具哈希、宿主boot ID及背景CPU可比规则冻结在backend/target/full-http-process-trace/http-ab-preflight.json；背景CPU规则仍为每组各版本其余CPU均值不超过2核、同组两版差不超过1核，仅用于判断本轮背景CPU是否基本可比。原完整对照及短诊断44个JSON/JSONL文件哈希保存于previous-sha256.json，本轮独立存档，不覆盖历史失败。两个入口均需显式启用环境变量，普通回归不会运行压力负载。

基线于17:40:22–17:55:36、候选于17:56:06–18:11:18完成（Asia/Shanghai）。两边测试均退出0；源码、构建SQL及服务字节码分别与原完整对照冻结版本一致，真实dashboard成功请求的语句数仍为基线7条、候选8条。两边年度DAY/WEEK/MONTH的完整period哈希在负载前后、跨版本及对照原完整测试均一致。所有业务/准备/分析错误为零，连接/在途峰值未越2/5，五组恢复均通过，成功及已发请求P95均未超过原七日1000ms/年度3000ms观察线。

| 分析组 | 基线计划/已发/错误/丢弃 | 候选计划/已发/错误/丢弃 |
| --- | --- | --- |
| analysis@4 | 480 / 480 / 0 / 0 | 480 / 480 / 0 / 0 |
| mixed@4 | 480 / 480 / 0 / 0 | 480 / 480 / 0 / 0 |
| analysis@8 | 960 / 866 / 0 / 94 | 960 / 960 / 0 / 0 |
| mixed@8 | 960 / 851 / 0 / 109 | 960 / 954 / 0 / 6 |

全部驱动丢弃保留计入未服务：8档仅分析9.79%→0%，混合11.35%→0.625%。写入对照/混合4/混合8次数分别为基线17010/16785/16530、候选16980/16785/16580，全部零错误。

| 相对各自写入对照的P95最大增幅 | 基线 | 候选 |
| --- | --- | --- |
| mixed@4 | 6.65% | 4.32% |
| mixed@8 | 4.19% | 2.02% |

本轮两边写入保护均低于原20%线。混合4档看板/比较/年度DAY成功P95为基线287.56/116.11/705.37ms、候选171.36/81.92/596.06ms；混合8档对应583.81/545.55/738.48ms、候选433.20/363.07/605.20ms。候选本轮四组的上述端到端P95均低于本轮基线，没有复现原完整对照的4档回退。

| 采样组其余CPU平均核数 | 基线 | 候选 |
| --- | --- | --- |
| 写入对照 | 1.164 | 0.955 |
| 仅分析4档 | 0.871 | 0.776 |
| 混合4档 | 1.241 | 1.143 |
| 仅分析8档 | 1.023 | 0.815 |
| 混合8档 | 1.067 | 1.015 |

五组均满足测试前冻结的背景CPU规则。混合4档可见其余进程中，Cat进程均值约0.413/0.477核、各自测试docker-proxy约0.235/0.236核、kwin_wayland约0.191/0.164核、Firefox主进程约0.148/0.058核，未出现原候选约8.54核的持续背景用量。测试代理也包含在“其余CPU”估计中，不能将其全部视作无关负载；各进程PID、启动时钟、完整可读路径和原始cgroup保存在时间线及cause-analysis.json，不根据程序名称直接认定因果。两边业务/分析连接采样未捕获被阻塞的会话；基线其他阶段偶有BufferContent/WALWrite或临时文件IO等待，不能表述为绝无等待。

基线/候选分别保存908/906次快照、50325/50345笔写入事件；三个写入组的事件数量、错误数和P95逐项与HTTP汇总一致，数据库采样错误为零，十二个30秒写入窗口齐全。各采样组采集耗时均值约17–21ms/秒、最大约49ms，含身份读取的采样开销已保留。两个resources.jsonl约306/303MiB；不可读路径、消失进程和身份复读不匹配均显式保存，未伪造成可读数据。1Hz不能完全覆盖短命进程或毫秒级等待，也不能据此排除所有竞争。

结论：这次完整五组对照的写入保护、资源/恢复及既有时延观察条件均通过；候选8档未服务明显减少，混合8档仍有6次驱动丢弃。原先高背景CPU及4档退化没有复现，原干扰来源仍无法追认，不能声称找到了原始异常的唯一根因或已修复该进程。原失败记录保留，生产候选未恢复；本轮是完整HTTP诊断，不等于正常业务容量验收，PENDING_CALIBRATION、performanceGatePassed=false、retirementEligible=false保持不变。

证据位于backend/target/full-http-process-trace/：两个http-*/目录含source-snapshot/、result.json、resources.jsonl、write-events.jsonl、phase-markers.json、资源汇总、cause-analysis.json、verification.json、trace-verification.json及Surefire。顶层comparison.json保存配对结论，verify-http.py与verify-trace.py独立检查原保护条件、事实/计数/原生语句数、采集覆盖及事件一致性，analysis-tools/冻结本轮分析器，previous-sha256.json保护全部44份历史数据。源码/构建产物对照也确认主工作树生产实现仍为已回退基线。

工具定向回归12项通过、两个需显式启用的诊断入口默认跳过；实测每个版本各3项通过，零失败、零跳过。Python资源/写入分析共12项通过，新增覆盖完整三组写入、分析组不混入写入事件，以及身份读取期间PID复用的拒绝关联。两套独立复核均退出0。未重复运行已完成的全后端回归或独立SQL采样。

## 2026年12月10日 优化接回与本机试用启用

用户授权将已验证的1＋2＋3接回当前代码并启用试用。online.sql、OnlineAnalyticsService及真实事务设置回归用例从保留的cbff7af恢复，SQL及服务源码与上述完整HTTP候选冻结快照逐字节一致。SQL SHA256仍为e239358c39342dfde34dbbbd3ea564713c825cca11f5892b0eb9551916382884。质量检查保留完整src与原错误分类，sessions仅收窄投影；因子1仅在分析事务内生效，不修改连接初始化或数据库默认值。池、在途、超时、work_mem、默认模式及指标口径保持原配置。

针对性运行OnlineAnalyticsIntegrationTest、OnlinePhaseFourIntegrationTest、OnlineAdaptersHttpTest、OnlineSqlProjectionEvidenceTest，分别43/3/10/6项，共62项全部通过，零跳过、零失败。真实服务用例验证只读REPEATABLE READ事务内因子为1，成功和质量异常后两条池连接均恢复原默认因子，活跃连接归零。权限、快照、数据质量、故障/超时和HTTP适配器回归覆盖本次修改影响。沿用已完成的完整后端回归与完整HTTP对照，不重复压力负载。

构建可运行包后核对BOOT-INF/classes中的SQL和服务字节码，均与完整HTTP候选冻结产物完全一致。离线打包最初缺少maven-jar-plugin缓存，随后使用项目既定版本从配置的仓库完成打包，未修改依赖版本。针对性报告及接回证据保存在忽略目录backend/target/restore-verified-candidate/；完整HTTP失败和重跑记录均未覆盖。

由于本机没有运行中的libseat业务服务，启用独立本机试用，未改日常环境。数据库容器名libseat-online-trial-db、卷名libseat-online-trial-postgres；数据库/API/前端仅监听本机15432/18080/15173。初始化当前schema，使用同口径合成种子100000段/80000根/1000个预约用户/10000候补，补全候补过程样例；独立创建并授权分析只读账号。新实例不清空或复用既有业务卷。后端使用当前打包产物、analytics.mode=online与analytics.enabled=true配置、真实时钟及真实JWT，定时任务、AI和知识调用关闭；前端使用真实Vite代理，无接口模拟。

实际经前端代理登录管理员并读取用户身份，年度DAY/WEEK/MONTH均返回80000根、800名去重签到用户、259200000使用秒数及BUSINESS_DB来源；2026-11-30至12-06七日根数1533，候补过程接口成功。另用本机Chromium完成真实表单登录和年度MONTH看板浏览，页面显示80000根、无脚本错误、无错误提示，保存整页截图。试用配置最初生成了URL-safe JWT密钥，与服务要求的标准Base64不兼容，已在试用私有配置中改为标准Base64并重启后完成全部冒烟；未改认证实现。冒烟检查不调用付费模型，不是新增容量测试。

本机运行包/私有配置/进程身份、smoke-result.json、browser-result.json及dashboard.png在忽略目录logs/online-trial/。已启动的试用环境可供手动使用，入口与启停命令见[接入指南](online-analytics.md#本次工作区的本机试用)。本次仅接回已验证优化并启用合成数据试用，不将正常业务容量改判通过；PENDING_CALIBRATION及离线保留不变，未推送远端。

## 2026年12月10日 开发阶段离线退役收尾

按用户确认的开发范围，在线业务库成为唯一来源；本阶段不以生产环境、正常业务SLO或历史版本兼容为前置条件。移除data-platform及采集/dbt/Airflow/离线演示入口、旧数仓数据源与查询、发布状态工具、Legacy前端页面、旧周报模板和旧响应兼容分支。共用参数校验迁至AnalyticsValidation，指标说明迁至docs/reference/analytics-metrics.md，独立夹具与人工预期保留。旧设计移入归档，仅作历史材料，不作为运行指引。

默认analytics.mode=online，显式offline或其他值启动失败；analytics.enabled仍默认false，启用必须提供独立只读业务库身份。只生成和渲染weekly-online-v2，旧模板不再支持、不迁移旧报告。个人AI、模型提供商、Ollama/pgvector和业务功能保留。SQL与1＋2＋3设置未变，池/在途/超时及写入保护线未放宽，未重跑SQL性能矩阵。

清空classes/test-classes后执行后端全量回归，554项中540通过、14项按显式条件跳过，零失败/错误。删除的离线专用及兼容用例不计入此数；当前在线HTTP/SSE、v2报告/PDF及个人业务回归继续覆盖。后续资料和清理修改分别补测校验/知识9项、工具调用13项、当前报告与HTTP/PDF20项，全通过，不与全量结果叠加。知识同步验证只使用隔离pgvector及确定性嵌入，不改日常知识索引，不调用付费模型。

独立指标契约67项、前端单元176项均通过，前端类型检查和构建通过。浏览器在线探索、看板/助手、当前周报共12组通过，覆盖中英文及390/1440px；旧模板及离线演示用例删除。期间移除旧夹具后修正当前v2夹具及接口类型，最终检查不依赖已删除的工程或旧模板。

最终JAR确认不含旧AnalyticsService/AnalyticsConfig、离线分析提示词及v1报告指令。已将本机试用包更新至当前实现，保留原合成数据库和卷；真实管理员登录、年度DAY/WEEK/MONTH均核对80000根/800名签到用户/259200000使用秒数，候补接口和七日1533根通过，真实浏览器登录/查询无页面错误。试用仍为http://localhost:15173；定时任务、付费模型和知识调用关闭。未删除任何Docker数据卷。

开发阶段离线代码退役已完成。历史性能结果及原失败不重判，容量边界仍如实保留；旧测试记录中的生产门槛、保留离线与兼容要求是当时范围，当前以用户修订后的开发验收为准。证据在忽略目录backend/target/online-retirement/，运行配置与冒烟截图仍在logs/online-trial/。当前活动文档的本地文件链接检查通过。
