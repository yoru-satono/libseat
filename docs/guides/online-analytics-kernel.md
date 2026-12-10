# 在线分析内核开发与验证

日期：2026-12-07。第一阶段基线：`ccf90ae`。第二阶段交付统一在线指标内核；第三阶段已通过统一入口接入看板、管理员 AI 和周报，升级见[在线接入指南](online-analytics.md)。数据与响应定义见[契约草案](../drafts/online-analytics-contract.md)。

## 内核与连接

`backend/src/main/java/com/libseat/analytics/online/` 提供类型、配置和服务。服务的 filters、dashboard、query、compare、report 为可信内部方法，均校验当前管理员身份；公开路由由第三阶段统一入口提供。授权复用当前账号检查，读取前后各检查一次，避免降权后交付结果。

默认 `analytics.mode=offline`、`analytics.enabled=false`。`ANALYTICS_MODE=online` 且 `ANALYTICS_ENABLED=true` 时注册独立的 onlineAnalyticsDataSource、onlineAnalyticsTransactionManager 和 OnlineAnalyticsService；旧 analyticsDataSource 不创建。`ANALYTICS_URL`、`ANALYTICS_USER`、`ANALYTICS_PASSWORD` 必须显式填写，不继承业务写账号。第三阶段已支持三个公开入口同时在线查询；启用前按接入指南准备专用只读身份及索引。旧 AnalyticsService 仍只处理 offline，不会向业务库执行数仓 SQL。

在线连接池最大 2、最小空闲 0，获取连接最多等待 1 秒。单次只读事务和语句超时均为 5 秒，最多接纳 5 个并发调用；超额立即返回 ANALYTICS_BUSY。查询使用独立 REQUIRES_NEW、REPEATABLE READ 事务，先建立快照再固定服务端 Clock 截止时间；不持有业务记录写锁，不跨模型请求持有事务。

连接池与事务内关闭 PostgreSQL JIT，使用 force_custom_plan 按日期和筛选重新规划，并设置分析会话 work_mem=32MB。短测执行计划显示此递归聚合的 JIT 编译开销很高；这些设置仅作用于分析连接。work_mem 是每个执行节点的预算，不是整个查询的内存硬上限；因此仍保留小连接池和并发上限。

分析事务还使用`SET LOCAL recursive_worktable_factor=1`，影响递归工作表的行数估算，不限制实际递归深度。该值只在本次分析事务内生效，提交和回滚后恢复连接默认值，不修改数据库默认配置。真实服务回归验证了只读、REPEATABLE READ及设置回收；合成规模/深链验证覆盖2.5万至20万段和续约深度12，结果与基线一致，详情见[测试记录](testing.md)。这些测量不构成正式业务容量结论。

核心 SQL 位于 `backend/src/main/resources/analytics/online.sql`。先定位日期和座位范围，再从范围边界递归补齐完整链；普通根预约直接定位，不做无效的递归遍历，检测跨日期及身份异常；预约、候补分别聚合后组合，避免重复计数。使用区间并集、按根取整和小时累计差分配时长。小时数据默认不计算；两期及所有馆共用一次聚合查询，筛选选项批量取得。

segments只保留根ID、父ID及有效起止时间，sessions只保留下游使用的八列，完整源字段仍在src供质量检查使用。父子身份检查显式过滤非空父ID，以便缩小连接输入；原内连接已要求父ID匹配，错误分类和校验范围均保留。

严重质量错误拒绝整次响应，details 只含原因码与数量；重叠使用区间保留警告并求并集。质量警告按所属日期归入各周期。读库失败、语句超时、质量错误和并发限额均有稳定原因码，外部消息沿用双语业务错误。计数、秒数与分母检查 JavaScript 安全整数上限。

## 数据库准备

以下命令只在计划使用的业务数据库执行，管理员自行提供安全的连接方式；验证测试自动创建独立数据库，不执行这些命令到日常数据库。

```sh
psql -v ON_ERROR_STOP=1 -f backend/sql/migrations/20261207_waitlist_process.sql
psql -v ON_ERROR_STOP=1 -f backend/sql/analytics/01_reader.sql
psql -v ON_ERROR_STOP=1 -f backend/sql/migrations/20261207_online_analytics_indexes.sql
```

权限脚本可重复执行，只创建 NOLOGIN 的 libseat_analytics_reader 权限角色，授予 public schema USAGE 和业务事实表所需列的 SELECT。第四阶段扩展 `waitlist_events` 聚合所需列及 `waitlist_collection_config`，执行权限脚本前须完成 `20261207_waitlist_process.sql` 迁移。不会创建带密码的账号或修改业务写账号。数据库管理员为部署创建专用登录账号并加入该角色，例如在交互式 psql 中执行：

```sql
CREATE ROLE libseat_analytics_app LOGIN IN ROLE libseat_analytics_reader;
\password libseat_analytics_app
```

通过交互输入密码，不在 SQL 文件、命令参数或日志中保存密码。部署账号不应另有表级 SELECT、写权限、建表权限、超级用户属性或其他业务角色。已有环境若向 PUBLIC 或其他继承角色授予过广权限，需要先由数据库管理员核对并收紧；仅设置 JDBC readOnly 不能替代真实权限。

新增索引包括预约 `(date, seat_id)`、非空 `parent_id`、候补 `(date, seat_id)`；空库初始化也包含同样定义。已有库脚本采用普通 CREATE INDEX，可能等待或阻塞写入，应在适当维护窗口执行。索引不包含秘密字段，不修改业务行。

## 固定样例与回归

Maven 将 `test/fixtures/analytics/` 直接加入测试 classpath，不再维护一套 Java 专用黄金值。集成测试使用真实 PostgreSQL 17 及初始化业务表，显式命名 `libseat-test-online-analytics-*` 容器，验证完成后关闭，不使用根 Compose 数据卷。

```sh
mvn -o -f backend/pom.xml test -Dtest=OnlineAnalyticsIntegrationTest,OnlineAnalyticsConfigurationTest -Dspring.profiles.active=prod
uv run --frozen --project test pytest test/tests/test_analytics_contract.py -q
```

检查覆盖五项指标、全部正常样例、小时与日用时一致、微秒分配、零分母与零基数、今日不比较、排名与小样本，以及完整链的质量异常。原始重复主键与缺失父记录在真实业务 schema 中先由约束拒绝；循环、非法时段、缺失动作及链身份不一致由服务检测。故障测试验证读库不可用时业务连接仍可写，六个并发请求的限流与许可归还，快照建立后外部提交不改变本次结果，以及交付前再次鉴权。

构建若因本机 Maven 镜像与缓存来源不一致而离线失败，应使用匹配缓存来源的临时 settings，或在可用网络下补齐依赖；不要为环境问题修改项目依赖版本或覆盖用户 settings。所有正式记录写明实际使用的 settings 路径与命令。

## 显式性能验证

性能入口默认跳过，开启后只创建独立测试库，执行真实 ReservationService.createReservation 和 cancelReservation，不启动收费模型。每个写客户端先预约再取消同一固定时段，报告延迟为这一对业务操作的总耗时；五个客户端各用独立座位和 64 个用户轮换，避免预设冲突及单用户累积过多取消记录。每组开始清理仅负载产生的当天预约及通知，保留十万条历史输入，保证组间初始状态一致。

```sh
LIBSEAT_ONLINE_BENCHMARK=true mvn -o -f backend/pom.xml test -Dtest=OnlineAnalyticsBenchmarkTest -Dspring.profiles.active=prod
```

默认依次执行仅写入、仅分析、混合负载，每组预热 60 秒、正式采样 300 秒。五个写客户端每次操作后等待 50ms；五个分析客户端每次请求后等待 100ms，交替查询七日比较及年度汇总。计入每种操作的所有尝试，包括失败请求的等待时间，失败原因另列，不能把失败从 P95 样本中剔除。该入口衡量应用内服务、数据库及连接等待，不含 HTTP 网络与页面渲染。

可用 `LIBSEAT_ONLINE_BENCHMARK_MODES=analysis,mixed` 选择部分组，结果记录实际组别；单独复测只读优化时可对照此前未变的写入组，须分别记录两次命令与时间。诊断时可显式缩短 `LIBSEAT_ONLINE_WARMUP_SECONDS`、`LIBSEAT_ONLINE_SAMPLE_SECONDS`，但短测不构成正式性能验收。产物写入忽略的 `backend/target/online-analytics-benchmark/`，含 result.json 及年度 EXPLAIN ANALYZE BUFFERS。记录数据库设置、数据分布、Java、处理器与堆预算、连接获取时间、峰值活跃连接与等待客户端数。

负载用例不以延迟目标作为 JUnit 断言，测试通过只说明测量流程完成。本阶段记录实际测量及与初步目标的差距，不将功能测试通过等同于达到 P95 目标；第七阶段继续按部署机器、HTTP 客户端和页面执行整体负载验收。不要在采样期间同时运行全套集成测试，以免额外容器负载干扰对照。

## 2026年12月7日 验收与性能记录

环境：Linux、Java 25.0.5.1、Maven 3.10.2、PostgreSQL 17.12；JVM 可见 32 个处理器、最大堆约 3.86GiB。输入为 100000 个预约段（80000 个根、20000 个续约段）、10000 条候补、10 个馆及 1000 个座位，业务日期为 2025-12-07 至 2026-12-06。另建独立负载账号；业务 Clock 固定为 2026-12-07 上海 09:00，不代表采样的真实墙钟时间。测试未调用真实模型。

实际使用 `/tmp/libseat-online-maven-settings.xml` 指向 Maven Central 匹配本机缓存，未覆盖用户 Maven 配置。执行命令为：

```sh
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dspring.profiles.active=prod
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dtest=OnlineAnalyticsIntegrationTest,OnlineAnalyticsConfigurationTest,OnlineModeIsolationTest -Dspring.profiles.active=prod
uv run --frozen --project test pytest test/tests/test_analytics_contract.py -q
LIBSEAT_ONLINE_BENCHMARK=true mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dtest=OnlineAnalyticsBenchmarkTest -Dspring.profiles.active=prod
LIBSEAT_ONLINE_BENCHMARK=true LIBSEAT_ONLINE_BENCHMARK_MODES=analysis,mixed mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dtest=OnlineAnalyticsBenchmarkTest -Dspring.profiles.active=prod
```

全量回归共 540 项，530 通过、10 项按默认配置跳过。随后在线查询优化及微秒精度保护的针对性测试共 43 项全部通过；独立契约测试 67 项通过。两类检查范围分别记录，不将后续针对性检查描述为再次执行完整回归。

首轮正式负载完成写入与分析组后暴露瓶颈，在混合组预热期间停止。保留其写入对照；优化只涉及分析 SQL 和分析连接，不改变写入业务实现、负载生成方式或写连接设置。最终另起隔离环境，复测分析及混合组。表中每组均预热 60 秒、正式采样 300 秒，短测不计入最终结果。

| 正式组与操作 | 尝试数 | 失败数 | P50 毫秒 | P95 毫秒 |
| --- | --- | --- | --- | --- |
| 仅写入的预约与取消对照 | 25335 | 0 | 9.02 | 10.48 |
| 优化后仅分析的七日比较 | 651 | 1 | 875.48 | 1059.21 |
| 优化后仅分析的年度汇总 | 648 | 106 | 1134.74 | 1967.66 |
| 混合组的预约与取消 | 25460 | 0 | 8.70 | 10.16 |
| 混合组的七日比较 | 569 | 92 | 1000.85 | 1085.12 |
| 混合组的年度汇总 | 567 | 40 | 1896.17 | 2021.00 |

分析失败均为 ANALYTICS_BUSY，并非数据库不可用或缺失数据；失败请求仍计入上表时延。仅分析组的连接获取尝试平均耗时 591.89ms，混合组为 691.86ms；两组峰值活跃连接均为 2，峰值等待客户端均为 3。业务操作未出现新增错误，混合 P95 相对写入对照变化约 -3.05%，本轮未观察到超过 20% 的退化，不能据此推断分析能加快写入。

年度 SQL 最终单独 EXPLAIN ANALYZE 执行约 1139ms。优化前短测曾有约 1758ms 的 JIT 编译开销；优化关闭 JIT，并减少根预约递归与中间结果溢写。优化前正式分析组年度请求 802 次、限流 334 次；优化后为 648 次、限流 106 次，说明开销有所下降，仍存在密集查询排队。

**性能目标尚未全部达到。** 七日比较 P95 超过 1 秒，且年度 P95 虽低于 3 秒，仍有分析请求被限流。本轮交付功能正确性、隔离和可复核基础性能证据，不宣称分析吞吐或上线 SLA 通过。第三阶段接入要明确展示 BUSY、避免重复提交；第七阶段继续验证限流策略、查询成本和真实 HTTP 负载，不通过延长超时或扩大连接池掩盖问题。

产物位于忽略的 `backend/target/online-analytics-benchmark/`：`result.json` 为最终分析及混合结果，`before-optimization.json` 保留写入对照及优化前分析结果，`annual-explain.txt` 保存最终查询计划。后续只运行针对性功能测试，不覆盖这些性能产物。日常业务库、现有数据卷和公开分析入口未切换。

## 第五阶段只读权限补充

已有第四阶段业务库无新增结构迁移，更新后端前需重跑 `backend/sql/analytics/01_reader.sql`。补充列仅为 seats.seat_no、候补的通知/截止/提供时段、事件编号/前后状态/提供时段/通知截止/预约关联；身份字段、QR 与写权限不授予分析角色。角色仍为 NOLOGIN 权限组，部署登录身份沿用原授权。

周月桶与原每日/全期/逐馆事实在同一聚合 SQL 和快照取得，签到人数按各桶重新 count(distinct user_id)，用户标识不进入公共结果。下钻共用内核的限流、5秒事务/语句超时和前后鉴权；每页计数与项目查询在同一 REPEATABLE READ 事务内。没有增加写锁、连接池大小或超时。

第五阶段短测产物独立写入 `backend/target/phase5-benchmark/`，保留原正式基线；新增可选 `LIBSEAT_ONLINE_BENCHMARK_OUTPUT` 与 `LIBSEAT_ONLINE_BENCHMARK_GRAIN`（年度DAY/WEEK/MONTH，默认DAY）。实际短测与局限见[第五阶段测试记录](testing.md#2026年12月7日-在线分析第五阶段验收)。


## 第七阶段观测与有界优化

在线只读请求计数 `libseat.analytics.requests` 和耗时 `libseat.analytics.duration` 现在带固定入口 `operation`、结果 `outcome` 与受控原因 `reason` 标签；并发门槛处立即拒绝的 BUSY 也同时记录次数与耗时。保留 `libseat.analytics.inflight` 与 Hikari 的连接获取、活跃/等待指标。标签不包含日期、馆ID、用户ID或SQL。此变更不新增公开监控端点或修改鉴权；部署监控导出仍由现有环境配置负责。

同一次查询内，SQL直接处理根预约及一级续约的常见链，深链、循环与缺失引用仍走完整校验；无签到续约段的根用时直接计算，有多个段的根继续按区间并集计算。已证明不相交的种子与外部关联集合不再重复去重。Java对已由SQL去重的人数建立按周期/馆/日期/桶的请求内索引，排名只构造逐馆汇总，避免生成不需要的完整日序列。没有跨请求缓存、历史回填、指标口径或资源限额变化。

完整门槛、可复现命令及退役顺序见[整体验收指南](online-analytics-acceptance.md)。只有正式性能和功能验收均通过才删除离线链路；短测成功不构成退役依据。


## 第七阶段第二轮评估

2026-12-08 评估了窄根集合、DAY桶复用和筛选标记传播的候选，源码保存在本地提交 `5961862`。候选通过功能回归，但正式负载未证明两组失败率均下降，已按计划撤回；最终运行SQL和DAY查询路径恢复 `ea450a9` 的实现，不把候选当作已生效的性能优化。

保留AI_OWNER_BUSY / AI_CONCURRENCY_LIMIT拒绝分类、HTTP/SSE失败原因采集及跨粒度去重回归测试。分类不增加名额、不延长超时、不自动重试，拒绝仍计入失败率。详情、候选哈希和实际结果见[测试记录](testing.md#2026年12月8日-在线分析第二轮失败率优化)。


## 验收规则校准状态

2026-12-08 将5+5客户端历史密集压力负载与业务正常峰值区分。运行内核与资源限额未调整，BUSY仍计失败，不按旧拒绝率设置放行线。正常峰值及可用性目标待校准，先按固定1、2、4、8分析工作流/秒测量；容量结果不产生业务性能通过或离线退役资格。当前版本化协议、驱动丢弃计数和保留历史判定的方法见[整体验收指南](online-analytics-acceptance.md)。

## 2026-12-09 分段计时与异常诊断

在线分析使用内部`onlineAnalyticsObservedDataSource`装饰层；只读事务管理器和JdbcTemplate使用同一个实例，保持事务连接复用。原`onlineAnalyticsDataSource`仍是2连接Hikari池，名称、池指标、关闭流程及业务数据源均不变；两个分析数据源bean均非默认候选。默认offline和分析关闭时不创建这套在线bean。

新增`libseat.analytics.stage.duration`，标签仅为固定`operation`、`stage`及`outcome=success/failure`：

| stage | 计时边界 | 样本单位 |
| --- | --- | --- |
| acquire | 借连接调用开始至返回或抛出异常 | 每次借连接尝试；失败也计时 |
| hold | 成功借出至第一次归还连接调用结束 | 每条成功借出的连接；未借到连接没有hold样本 |
| sql | JDBC `execute*`开始至返回或抛出异常 | 每次语句执行，包括事务设置、维度读取及聚合SQL |

hold包含SQL执行、结果处理和事务收尾，不能将三类时间相加当成请求耗时。sql不含`ResultSet.next`后续读取及Java组装，按语句统计的平均值也不是整个HTTP工作流耗时。stage的outcome表示该阶段调用是否抛错；例如SQL失败但连接正常归还，会产生sql.failure与hold.success，后者不代表请求成功。已有请求总耗时、结果计数与在途指标继续保留。

每次只读调用建立可嵌套的线程上下文，退出时恢复父上下文或清除；连接和语句代理将数据记到借用时的上下文。事务管理器与查询共享资源键，代理保留SQLException身份、标准unwrap行为及连接归还语义。不跨线程继承请求上下文，不包装业务连接。

新增受控诊断事件及对应WARN日志包含随机关联编号、实际发生时间、固定内核入口、失败阶段、原因、请求耗时及阶段累计值。异常链最多32个去重节点，覆盖cause、SQLException.nextException和Spring回滚包装中的applicationException；每节点只保留异常类型、合法五位SQLSTATE、数据库错误码及最多8个类名/方法/行号帧。新增诊断不保存原始异常消息、SQL、参数、文件路径、凭据或用户身份，不增加公开端点或响应字段。诊断观察者失败不覆盖原业务结果。

分类不再依赖捕获异常时的活跃连接快照：

- 原准入拒绝仍为ANALYTICS_BUSY。
- 明确事务超时或异常链中的SQLSTATE 57014为ANALYTICS_TIMEOUT，包括被回滚异常包裹的原始超时。
- 只有借连接阶段捕获、仍属于本次抛出异常链的Hikari 7池等待异常（确切类型SQLTransientConnectionException，且无cause、nextException、SQLSTATE或非零数据库错误码）才判ANALYTICS_BUSY。
- 底层连接/认证故障、其他运行异常或缺乏上述证据均保持ANALYTICS_UNAVAILABLE，不因连接池正满而降级；权限、质量及参数等业务异常保持原语义。

此规则对Hikari 7.0.2的异常结构有明确依赖，升级连接池时需复验。它采用保守判定：即使超时异常携带的是较早的连接故障证据，也不擅自忽略该证据而判BUSY。旧正式运行的不可用事件缺少原始异常链，不能用新规则追溯改判，亦不能将分类变化声称为失败率下降。

压测证据兼容增加`diagnosticVersion=diagnostics-v1`、`stageTimers`及`diagnosticFailures`，原字段与验收规则保持不变。每组阶段计时为采样前后计数/累计毫秒之差，失败事件取本组新增事件；二者不含本组恢复探测，顶层汇总另含首次调用、预热与恢复。失败事件关联编号可对应日志，但不含日期条件或客户端工作流身份；入口粒度是内核operation。分组stageTimers含count、totalMs及averageMs，顶层保留count/totalMs，不伪称阶段P95。观察与验证结果见[诊断验证记录](testing.md#2026年12月9日-在线分析诊断与分类修正)。

## 硬件与SQL专项诊断入口

`OnlineResourceDiagnosticTest`默认跳过，显式设置`LIBSEAT_ONLINE_RESOURCE_DIAGNOSTIC=true`启用。它与原HTTP验收共用`OnlineAcceptanceHarness`，但独立于CAPACITY验收策略；不要同时开启两个负载入口。默认运行写入基线、4/8工作流每秒的仅分析与混合5组，各60秒预热/120秒采样；仍为原种子、原操作顺序、2连接及5客户端，不用于校准业务峰值或退役。

采集器每秒保存/proc的每核CPU、内存、swap、压力和磁盘计数，测试JVM与PostgreSQL进程、容器cgroup计数和限额。完整入口默认额外记录宿主可见进程stat、可读执行路径、cgroup及身份复读，隔离库全部客户端的角色/等待/阻塞者数量、GC计数和逐笔写入时间；不采SQL文本、进程命令行或凭据。新进程、PID重用、缺失权限和计数器重置不能解释为零负载。通过单条持续复用的管理连接读取pg_stat_activity、pg_stat_database与pg_stat_io。仅隔离数据库开启track_io_timing，所有对照阶段都使用相同采集配置。原始采样、单调时钟阶段标记和采样读取耗时均保留；samplerMs不包含随后JSON序列化与文件写出，不能当作采集器完整CPU开销。数据库统计存在刷新延迟，阶段差分不等同于逐请求归因。采集增强及完整对照见[测试记录](testing.md#2026年12月10日-完整http重跑与宿主进程留痕)。

HTTP负载之后直接执行原内核SQL：七日看板、七日比较、年度DAY/WEEK/MONTH。每种先预热5次，单并发采样30次，两并发每客户端每种30次，保持相同轮换顺序。分别保存借连接和SQL执行/取得结果的客户端耗时，以及整体调用耗时；后者还含设置、结果验证和事务收尾。年度根预约数、签到去重人数、使用秒数按固定预期验证。每种SQL另存3次EXPLAIN ANALYZE/BUFFERS/SETTINGS JSON，计划采样不混入普通执行统计；不清缓存，不变更索引或SQL。

```sh
LIBSEAT_ONLINE_RESOURCE_DIAGNOSTIC=true \
LIBSEAT_ONLINE_RESOURCE_RECURSIVE_FACTOR=1 \
LIBSEAT_ONLINE_RESOURCE_OUTPUT="$PWD/backend/target/resource-diagnostic-RUN_ID" \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineResourceDiagnosticTest
python3 backend/scripts/analyze_online_resources.py \
  backend/target/resource-diagnostic-RUN_ID/resources.jsonl
```

独立SQL的因子由`LIBSEAT_ONLINE_RESOURCE_RECURSIVE_FACTOR`控制，当前应用版本应显式传1；冻结基线对照传10。它不改变HTTP服务事务的设置，HTTP使用实际服务源码中的因子。`LIBSEAT_ONLINE_RESOURCE_HTTP_ONLY=true`只运行五组HTTP，跳过独立SQL/计划；逐笔写入及进程关联可用`python3 backend/scripts/analyze_online_write_impact.py <输出目录>`复核。

已有result.json时拒绝覆盖。默认协议预计20–30分钟；仅冒烟时可缩短`LIBSEAT_ONLINE_RESOURCE_WARMUP_SECONDS`、`SAMPLE_SECONDS`、`SQL_WARMUP`、`SQL_SAMPLES`，实际数值记录在protocol中。CPU进程口径100%代表一个逻辑CPU，宿主口径按全部逻辑CPU归一化。容器CPU优先参考cgroup累计计数；混合负载含短命数据库进程，无法完整匹配的逐PID区间标未知，不能把它当成PostgreSQL总CPU。磁盘与宿主压力还可能包含其他进程，不单凭平均CPU、SQL占时或临时文件数量判断硬件不足。实际证据和限制见[专项诊断记录](testing.md#2026年12月9日-硬件与sql专项诊断)。
