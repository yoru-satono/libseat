# 在线运营分析接入与升级

核对日期：2026-12-07；第四阶段已增加在线八项指标与候补过程，周报仍保留五项指标。第二阶段基线 `dea13c7`。第三阶段使看板、管理员 AI 工具和新周报共用 `AnalyticsFacade`，按服务端启动配置统一读取在线业务库或原离线数仓。默认仍为 `offline` 且关闭分析；本次开发没有切换日常环境、修改其数据库或知识索引。

## 启用顺序

1. 备份目标业务库并核对已有迁移。已有 AI3、AI5 及中英文功能的库需要的迁移仍按[部署指南](deployment.md#数据库升级与备份)执行；已有用户语言偏好和 `ai_reports` 原样保留。
2. 在计划查询的业务库应用第二阶段[只读角色与索引](online-analytics-kernel.md#数据库准备)，创建独立只读登录身份。新空库已包含索引，仍需授予分析只读身份。索引脚本可能阻塞写入，应在维护窗口执行。第四阶段需先执行 `backend/sql/migrations/20261207_waitlist_process.sql`，再重跑 `backend/sql/analytics/01_reader.sql` 授予事件及覆盖配置的只读权限。迁移原子创建两张表并持久化采集起点，重跑不会重置，也不推测旧记录。空库已包含同样结构。报告仍存于已有 JSONB 字段，`template_version` 区分渲染路径。
3. 给后端进程显式设置下面的配置，更新后端和前端并重启。三个入口同时切换；客户端没有模式选择参数。不能把业务写账号用作分析账号。
4. 在目标知识环境更新中英文指标及管理员说明，执行 `./scripts/ai-knowledge.ps1 sync`；已有嵌入模型未变时无需 rebuild。该命令会写目标知识索引，应在计划升级的环境执行。日常索引本次没有同步；隔离的 pgvector 同步、双语检索及权限验证见下文。
5. 使用管理员验证看板、AI 问答、新周报和一份旧周报 PDF。在线分析不要求启动数仓、dbt 或 Airflow；个人预约助手及 Ollama/pgvector 仍保留。

| 环境变量 | 在线部署值 |
| --- | --- |
| `ANALYTICS_ENABLED` | `true` |
| `ANALYTICS_MODE` | `online` |
| `ANALYTICS_URL` | 目标业务库的 JDBC URL |
| `ANALYTICS_USER` / `ANALYTICS_PASSWORD` | 专用只读身份，通过部署环境注入 |
| `ANALYTICS_SMALL_SAMPLE_THRESHOLD` | 默认 `20`，正整数 |

本机 Maven 后端可使用 `jdbc:postgresql://localhost:5432/libseat`；根 Compose 后端连接同一 Compose 的业务库时使用 `jdbc:postgresql://db:5432/libseat`，数据库名按实际环境替换。根 Compose 透传上述变量，不会把 `DB_USER/PASSWORD` 自动复用为分析凭据。示例见 [backend/.env.example](../../backend/.env.example)；Compose 从项目根 `.env` 插值，本机 Java/Maven 只读取进程环境，不自动加载该文件。不要将密码放入 `VITE_*`、命令参数或提交文件。

返回离线模式需要重启并将 `ANALYTICS_MODE=offline`、连接地址与身份同时改回原数仓。故障时没有自动切换。保存的新旧报告继续按自身模板读取和导出；本阶段保留离线平台及原数据卷，退役另见第七阶段计划。

## 页面、工具与报告

看板保留日期、馆、楼层和区域筛选、原五项指标、日趋势与小时分布，并新增签到人数、人均记录使用分钟、根预约取消率及候补过程区域。人数在各日期和馆范围内重新去重，不能累加。旧指标1.0响应不请求新候补接口，新增字段缺失显示为空。候补过程独立请求、展示自己的截止时间；整次刷新成功后共同更新显示，失败保留并标记上次结果。默认查询前七个完整上海自然日，小时数据点击后才查询；再次查询不携带小时数据。页面显示实际已提交的筛选、统一统计截止时间及查询完成时间。读取失败保留上次结果并明确标注，权限拒绝清除正文；BUSY 提示手动重试，不进行自动刷新或重发；离页取消未完成请求。

在线返回 `online-v1`、指标版本 `2.0`、来源 `BUSINESS_DB`。成功但无记录为 `EMPTY`，计数为零、零分母比例为 null；包含今天为 `IN_PROGRESS`，不能计算周期差值或比较排名。`COMPLETE` 只表示自然日结束，不证明业务状态全部判定。质量警告使用原因码及数量，严重质量错误拒绝整次查询。只读连接池与限额沿用[内核配置](online-analytics-kernel.md#内核与连接)。

在线 AI 注册 `getAnalyticsFilters / queryMetrics / comparePeriods / getAnalyticsStatus / getWaitlistProcess`；离线继续注册 `getPublicationStatus`。状态工具仅说明配置和当前连接可用性，不能证明数据完整。数值仍来自工具；服务端渲染最终数字结论，模型自由文本不能取代事实。稳定的 `ANALYTICS_*` 原因从工具错误传到 SSE `error`，BUSY 中止本轮，不再次调用模型或工具。个人 AI 不改变工具集合和确认流程。

在线周报使用 `weekly-online-v1`，适配器冻结原五项投影与指标版本 `1.0`，新增字段不会写入 summary/daily/changes；一次只读事务取两周事实，释放连接后再调用模型。证据保存完整 Metadata，PDF 显示业务来源和截止时间。已存 `weekly-v1` 继续使用原发布日期、批次和事实；历史读取/PDF 不查询指标库、不调用模型。报告语言由首次生成确定，切换界面语言不重算正文。BUSY 生成终止为 `FAILED / failureCode=BUSY`，用户手动“重新生成”创建新请求；同一请求 ID 重复提交仍返回原记录。

## 第四阶段候补过程与新增指标

`checkedInUserCount` 在根预约满足既有签到状态与时间口径时按用户去重。SQL 分别计算每日、整期、每日单馆及整期单馆，跨日及跨馆不累加；公共结果没有用户 ID。`usageMinutesPerCheckedInUser` 为记录秒数÷60÷同期人数，零人数为 null。`rootCancellationRate` 为取消根数÷全部根数，披露分子分母；续约子段不另计取消。原五项公式不变，比较、排名和 AI 使用相同内核。

`GET /admin/analytics/waitlist-process` 与 AI `getWaitlistProcess` 仅在线提供；离线返回 C0002 / `ANALYTICS_ONLINE_ONLY`，工具不注册。复用日期和馆/楼层/区域规则，日期按候补目标业务日期。覆盖显示采集起点、含创建事件的完整过程数量和无创建事件的不完整数量；查询涵盖采集前时间或存在不完整过程时标注不足。缺少完整样本时比率为空、分布为空，并披露 `NO_COMPLETE_SAMPLES`，不能据此说历史没有候补。

终结原因分布只含完整且已终结记录。通知后转化率以完整、曾通知且已终结记录为分母，转换成功为分子；重复通知计一次，包含候补确认 `WAITLIST_CONFIRM` 和普通预约匹配 `RESERVATION_MATCH`，分别披露数量。曾通知而未终结的完整记录单列。创建至终结、创建至转换平均分钟各带样本量，无样本为 null。与原 V/(V+E) 候补记录转化率不同。

事件在原业务事务和锁顺序内写入，不增加外部调用或新锁。创建、实际通知、主动取消、等待/通知机会到期、资格不符和成功转换均可追溯。确认入口以服务内部参数传来源，不接受客户端来源；普通预约匹配共用同一记录逻辑。部分唯一索引保证一个终结事件，随候补删除级联清理；事件写入失败时状态、预约和站内通知一起回滚。

升级顺序为业务库备份与迁移、只读授权、后端及前端更新、重启、知识索引同步与管理员验收。不要把迁移或知识 sync 指向日常环境来做测试。回退应用前保留事件表与采集起点；回退期间发生的无事件动作不能被当成完整过程。已有报告和 PDF 继续按保存版本读取；第六阶段才引入新版报告。没有扩大池、延长超时、切换默认模式或退役离线平台。

## 隔离验证与限制

从仓库根目录执行后端及固定口径测试；前端命令从 `frontend/` 执行：

```sh
mvn -f backend/pom.xml test -Dspring.profiles.active=prod
uv run --frozen --project test pytest test/tests/test_analytics_contract.py -q
cd frontend
pnpm run build
pnpm exec vitest run --no-file-parallelism
# 另一个终端启动 pnpm exec vite preview --host 127.0.0.1 --port 4173
PLAYWRIGHT_BASE_URL=http://127.0.0.1:4173 pnpm exec playwright test e2e/online-analytics.spec.ts --workers=1 --retries=0
```

`OnlineAdaptersHttpTest` 启动真实 HTTP 服务与独立 PostgreSQL 17，仅使用业务 schema 和专用只读身份，不创建数仓或 Airflow。模型替身避免付费请求；验证五项摘要贯通看板、工具、SSE 和报告，比较、空数据、今日状态、小时按需、BUSY、不可信模型数字、请求幂等、报告不被后续业务修改、归属、普通用户拒绝，以及关闭 AI 后旧快照和 PDF 兼容。实际 Spring AI 工具循环另测 BUSY 中止、回调集合及个人工具隔离。

知识验证将实际中英文目录同步到独立 pgvector，并用确定性嵌入替身验证索引发布、语言和管理员访问过滤、章节版本及更新正文。没有运行真实 Ollama 嵌入召回评测，也没有改写日常索引。部署前可按[知识库指南](ai-knowledge.md)同步后执行显式本地嵌入验收。

浏览器使用固定 API 事实验证交互，覆盖中文/英文及 390/1440px 四种组合；真实数据库、SSE 和 PDF 由后端 HTTP 测试验证。截图输出在忽略的 `frontend/test-results/online-analytics/`。本次使用本机 Chromium 151.0.7922.34：当前 Playwright 默认下载不支持 Ubuntu 26.04，临时配置仅在 `/tmp/libseat-phase3-playwright.config.mjs` 指定已安装浏览器路径，没有把本机路径写入仓库。Node 26 运行 Vitest 使用 `NODE_OPTIONS=--no-experimental-webstorage`，避免 Node 的全局存储覆盖 jsdom；不修改项目依赖。

实际命令、测试数量和限制见[第三阶段测试记录](testing.md#2026年12月7日-在线分析第三阶段接入验收)。本阶段不重复长时间性能采样：第二阶段的密集请求限流、七日比较 P95 略超 1 秒仍未解决，不宣称上线 SLA 通过。
