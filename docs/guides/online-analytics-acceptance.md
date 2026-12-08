# 在线分析整体验收与退役门槛

当前规则版本：`capacity-v1`（2026-12-08）；运行内核基线 `cf48a25`。第七阶段仍未完成，正常峰值与可用性目标保持**待校准**，离线链路继续保留。此前两轮压力结果与原判定均保留，不据新规则追溯改判通过，见[第一轮记录](testing.md#2026年12月7日-在线分析第七阶段验收)与[第二轮记录](testing.md#2026年12月8日-在线分析第二轮失败率优化)。

仓库没有业务正常峰值流量或可用性目标的可靠依据。按用户选择，先按独立容量档位测量；不能从当前拒绝率反推允许失败率，也不能把某个测得档位直接指定为业务峰值。本轮不切换日常环境、修改运行配置、停止旧服务或删除持久数据卷。

## 分开的验收规则

| 范围 | 要求与判定 |
| --- | --- |
| 正确性与权限 | 指标及人工预期、快照、权限、只读限制、业务事务与历史报告兼容继续要求零错误；功能回归单独执行 |
| 业务写入保护 | 同种写入操作相对无分析基线的成功 P95 上升≤20%，业务错误和工作流准备错误为零；本夹具没有预设冲突 |
| 资源与恢复 | 分析池2连接、最多5个在途请求、获取连接1秒、事务/语句5秒；记录峰值及等待，负载结束后5秒内许可/连接归零，再经真实HTTP筛选查询验证可恢复；不扩池、不延时、不加结果缓存 |
| 容量测量 | 固定1、2、4、8个分析工作流/秒，各测仅分析与混合负载；报告成功、拒绝、超时、驱动丢弃和延迟，没有新增“允许失败率”或容量通过线 |
| 正常峰值验收 | **PENDING_CALIBRATION**。需先有独立业务依据，明确峰值速率、操作比例、并发/持续时间及可用性目标和统计窗口，再按事先固定的规则正式复测 |
| 页面渲染 | 收到响应至图表与导出可交互 P95≤1秒，中英文及390/1440px分别检查，初始不请求小时数据 |

七日汇总/比较 P95≤1秒、年度日/周/月 P95≤3秒继续作为延迟目标，容量档位按这些数值列出观察项，不因已有结果放宽。在正常峰值与可用性目标确认之前，即使全部档位零拒绝、延迟达标，也不能给出业务性能通过或离线退役结论。

BUSY仍是未完成服务，完整计入失败率，不能当成功或从分母扣除。在容量/压力测量中，`ANALYTICS_BUSY`、`AI_OWNER_BUSY`、`AI_CONCURRENCY_LIMIT`及周报终态`BUSY`属于可识别的容量拒绝，单列数量而不要求所有压力下零拒绝；它们也不构成正常峰值可用性达标的依据。超时、不可用、无完整SSE结果、质量错误和未知原因仍使安全检查失败。过载时还必须满足业务写入保护、资源有界与恢复要求；短期观测不代替确定性的取消/限流回归。

## 隔离 HTTP 测量协议

`OnlineAcceptanceBenchmarkTest` 仅在 `LIBSEAT_ONLINE_ACCEPTANCE=true` 时启用，创建显式命名的隔离 PostgreSQL 17、真实只读分析角色和随机端口后端。它使用本机真实HTTP、JWT鉴权和业务事务；聊天与报告writer为确定性替身，不请求付费模型，不启用知识嵌入。结束只清理由本测试创建的容器，不测量外部模型的性能或可用性。

固定数据为80000根预约、20000续约段、1000名历史用户、1000个历史座位、10馆、10000候补及30000过程事件，日期为2025-12-07至2026-12-06。另有5组写入用户/座位和5名管理员。种子身份确定，候补来源分配稳定；年度人工预期800名签到用户、259200000使用秒，在负载前校验。

分析轮换十类工作流：七日看板、七日比较、签到人数排名、七日小时、趋势工具SSE、候补过程、新版周报，以及年度DAY/WEEK/MONTH。一个档位单位是**分析工作流/秒**，不是底层HTTP总QPS；周报包括保存、替身模型、轮询至终态与删除，趋势包含会话及SSE。写入仍为5客户端、工作流间隔50ms，覆盖创建/取消、签到/签退、续约/根签退、候补加入/释放通知/确认转换/普通预约匹配转换。续约根由SQL准备，准备与每轮清理不计入单次HTTP延迟，但在对照和混合组中产生相同类型的数据库负载，准备失败不能忽略。

两种独立profile：

- `CAPACITY`：固定倍增网格1、2、4、8，数值不来源于旧拒绝率。先测无分析写入基线，再依次测每档的仅分析、混合组，共9组，每组60秒预热/300秒采样，约54分钟加准备与执行计划时间。十种分析工作流等比例轮换，这是合成测量比例，不是实际业务分布。
- `LEGACY_STRESS`（兼容默认）：保留原5分析客户端闭环、请求后间隔100ms，写入基线/仅分析/混合三组各60/300秒，约18分钟。它是历史密集压力基线，未经校准不能代表正常峰值。新运行另列`legacyZeroFailureGateFailures`和`legacyZeroFailureGatePassed`供原标准对照，不覆盖旧文件或旧结论。

`CAPACITY`按单调时钟固定节拍发起，与响应完成速度无关；最多5个客户端，不建立待发队列。无空闲客户端记为`DRIVER_SATURATED`，调度迟到至少一个节拍记为`SCHEDULE_LATE`，均不补发突发流量。每项满足`offered = attempts + driverDropped`，`unservedRate = (errors + driverDropped) / offered`，另保留服务端尝试的`errors / attempts`。存在驱动丢弃时`load.driverLimited=true`，不能将实际发出速率当成该档服务端已承载的速率，也不能将未发请求推断为服务端拒绝。

成功请求和全部已发请求分别计算P50/P95；容量延迟从预定节拍计时，包含驱动调度延迟。驱动丢弃没有服务延迟，单列计数，不给其填造0ms。各入口首次调用单列，可能共享已热缓存，不称为独立冷库测量。记录环境、数据、数据库与只读设置、SQL/内核哈希、连接获取时间、峰值活跃/等待与在途数量，以及每组负载后的恢复探测。

```sh
# 仓库根目录；settings 可替换为环境自己的离线设置；每次使用新输出目录
LIBSEAT_ONLINE_ACCEPTANCE=true \
LIBSEAT_ONLINE_ACCEPTANCE_PROFILE=CAPACITY \
LIBSEAT_ONLINE_ACCEPTANCE_OUTPUT="target/capacity-v1-$(date +%Y%m%d-%H%M%S)" \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test \
  -Dspring.profiles.active=prod -Dtest=OnlineAcceptanceBenchmarkTest
```

默认输出为忽略的`backend/target/analytics-capacity-v1/`或`analytics-legacy_stress-v1/`。已有`result.json`时在造数前拒绝覆盖，需指定新目录。每组完成即保存证据；另保存七日/年度EXPLAIN ANALYZE/BUFFERS及真实页面响应。历史`phase7-acceptance/`与`phase7b-acceptance/`保留原样。

结果字段分开解释：`measurementStatus=COMPLETE`仅表示正式时长的测量计数完整，`safetyValidationPassed`仅表示本次业务保护/恢复/证据检查通过。安全或计数检查失败时JUnit退出失败并保留结果；容量拒绝本身仍记录为错误，但不让测量程序因未知业务SLO而伪造业务结论。`businessAcceptanceStatus`固定`PENDING_CALIBRATION`，`businessTrafficProfile=null`，`performanceGatePassed=false`，`retirementEligible=false`。测试进程正常退出也不表示上线性能通过。

诊断可另加`LIBSEAT_ONLINE_WARMUP_SECONDS=1 LIBSEAT_ONLINE_SAMPLE_SECONDS=30`，仍覆盖全部固定档位。低于60/300秒时`formal=false`、`measurementStatus=DIAGNOSTIC`；短测仅验证工具和观察行为，不估计稳定拒绝率，也不代替正式采样或业务校准。

## 页面与功能验证

压测同时在 `ui/` 保存真实看板、候补过程与筛选响应；年度响应保留365个每日点，页面按既有AUTO规则显示周桶。使用构建产物运行单独的preview，再执行：

```sh
# frontend/；另一个终端先启动 pnpm exec vite preview --host 127.0.0.1 --port 4173 --strictPort
LIBSEAT_ONLINE_RENDER_EVIDENCE=/absolute/path/backend/target/capacity-v1-run-id/ui \
PLAYWRIGHT_BASE_URL=http://127.0.0.1:4173 \
pnpm exec playwright test e2e/online-render-acceptance.spec.ts --workers=1 --retries=0
```

每种语言和屏幕宽度对七日与年度各采样20次，从浏览器资源 `responseEnd` 计时到图表节点存在、导出启用，再等待两帧；含驱动断言调度开销，作为可交互延迟上界。每例保存 `render-evidence.json` 并打印P95；这测量页面渲染，不把固定响应路由算作真实HTTP服务性能。浏览器路径适配只能放本机临时配置，不提交机器路径。

并发业务集成测试在真实续约、签退和两种候补转换期间，验证小时总秒等于同快照汇总、签到人数不相加、每条候补单次终结。保留异常链、重叠时长、只读权限、完整快照、降权、连接失败、超时与限流回归。全量测试还覆盖初始化及已有迁移重跑、知识库、个人AI和三版历史周报/PDF；普通回归不联系外部模型。

## 退役顺序与数据保留

仅当正常业务峰值与可用性目标先行校准，其正式HTTP验收、页面门槛及功能回归均通过，才执行离线退役和最终复验。容量测量完成或历史压力组的安全检查通过均不能触发退役。未通过时保留 `data-platform/`、offline模式与旧脚本，记录差距，第七阶段不标为完成。

达标后先迁出仍有价值的定义/样例/质量测试，再移除数仓查询、dbt/Airflow、采集编排及专用配置和测试；保留三版报告快照类型、历史PDF、个人AI与Ollama/pgvector。运行路径统一online但分析默认关闭；显式旧offline配置应拒绝启动并指向升级说明。退役前记录当前与原业务基线Git版本，历史资料用版本定位。

旧演示任务的停止及卷保留操作在具体部署环境单独执行：先记录现有服务、任务与卷清单，停止调度并确认无新任务，再停止离线服务；业务库、知识库、报告历史和所有旧卷保留。不得执行 `down -v`、卷删除或数据清空来“完成迁移”。未明确目标环境前不执行这些命令；代码退役不会自动清理运行环境。回退使用记录的Git版本和原环境配置，保留已有追加迁移及数据，不反向删除表。


## 历史第二轮对照与拒绝分类

第二轮继续使用同样种子、固定截止时间、十类操作轮换、5+5客户端、请求间隔、模型替身及60/300秒时长，输出目录改为 `target/phase7b-acceptance`，保留第一轮证据。诊断目录中的旧SQL对照只替换构建产物中的SQL资源，使用相同Java/HTTP工具，结束后通过正常Maven生命周期恢复当前源资源；它不修改仓库源文件，不是另一轮正式验收。短测波动及执行计划只用于选择候选，不能把不同日期机器状态下的单次时延换算成优化百分比。

准入拒绝仍计入失败率；HTTP错误优先记录reason，其次code。趋势SSE按事件解析error的reason/code，只有取得queryTrends结果且收到done、没有error才算完成；不完整流单列SSE_INCOMPLETE。AI_OWNER_BUSY与AI_CONCURRENCY_LIMIT区分原泛化C0002的拒绝原因，不改变名额或错误提示。第一轮C0002没有细分原因，不能据新增分类追溯推断其历史成因。


第二轮候选正式负载未达到“两组失败率均下降”的改善标准，窄根集合和DAY桶性能改写已撤回，运行路径恢复 `ea450a9`。候选源码保留于本地 `5961862`；需要复现时，在隔离工作副本中以本轮最终提交为基础，仅从该提交取回 `backend/src/main/resources/analytics/online.sql` 和 `backend/src/main/java/com/libseat/analytics/online/OnlineAnalyticsService.java`，即可同时使用最终的拒绝分类和候选内核。不要在日常部署直接恢复试验代码。输出目录为 `target/phase7b-acceptance`，实际数字及退出状态见测试记录；第七阶段仍未完成，离线链路继续保留。
