> 历史设计记录，离线链路已移除，不作为当前运行指南。

# 在线数据分析指标与接口契约草案

日期：2026-12-07。实现核对基线：`984f67d`，业务代码基线：`b92e187`。第一阶段固定契约，第二至六阶段已实现在线内核、三个入口、候补过程、看板探索、趋势事实及新版周报。默认 offline；online 的实际升级与验证见[接入指南](../guides/online-analytics.md)。

本契约供后端、前端和测试实现统一在线指标服务。看板、管理员 AI 和周报使用相同的输入规则、计算口径和返回类型。第一阶段只交付设计、独立样例与校验测试，不切换连接、不新增运行时类型、不修改数据库。

## 版本与数据边界

在线指标版本为 `2.0`，响应契约保持兼容扩展的 `online-v1`，来源为 `BUSINESS_DB`。原五项公式不变；weekly-online-v1 适配器继续输出五项投影和指标版本 `1.0`，离线契约不变。

在线查询读取业务库已提交记录及当前馆舍、座位属性，不还原过去任意时刻的状态。查询完成不证明历史采集或业务记录完整。记录使用时长不等于物理占座时长；第四阶段新增人数及候补过程，容量利用率仍不在范围内。

读取只使用明确字段和管理员权限，不向模型或普通用户暴露个人明细、密码、邮箱、学工号或 QR token。质量异常的对外响应只返回原因码及聚合数量，记录 ID 仅用于有权限的内部诊断。

## 时间与查询规则

- 业务时区为 `Asia/Shanghai`。目标日期取预约或候补的 `date`，不用创建日期；时段为 `[start, end)`。动作时间须带 UTC 偏移；响应时间统一 ISO 8601 UTC，页面按上海显示。`Z` 和 `+08:00` 表达同一时刻时含义相同。
- 服务端在只读 REPEATABLE READ 事务建立查询快照时固定一个 `asOf`，一份响应内的两期、所有馆舍、汇总和趋势共用该值；`queriedAt` 是计算完成时刻。模型调用在事务结束之后进行。
- 客户端不能提交 `asOf`；它是用时截点，不是状态时间旅行参数。固定样例的 `as_of` 是测试时钟，由第二阶段测试适配层注入，不成为公开请求参数。
- 服务端 `asOf` 先截断到微秒，再用于数据库绑定和 Metadata，避免 JDBC 将纳秒舍入到下一整秒；所有计算使用这一明确的截止时间。
- `dateFrom`、`dateTo` 必须同时提供，含两端，跨度为 1–366 个自然日；拒绝反向、缺失或未来日期。AI 两个日期均省略时解释为今天之前七个完整自然日；只省略一个日期仍拒绝。
- `libraryId` 可选 UUID，存在性按当前馆舍检查；不存在返回资源不存在。`floor` 可选有符号 smallint；`area` 可选 `QUIET`、`DISCUSSION`、`COMPUTER`。空字符串不能冒充合法值；缺省表示全部。
- 有效但没有匹配记录的楼层或区域组合返回空数据。过滤选项来自当前馆舍和座位，不依赖是否曾发布分析结果。
- `dateTo` 早于 `asOf` 对应的上海日期时，`periodStatus=COMPLETE`；包含当天为 `IN_PROGRESS`。这里 COMPLETE 仅指自然日已结束，不表示预约状态均已判定。
- 分析不修改业务状态，也不按当前时间把 ACTIVE 算作 NO_SHOW。现有预约调度每五分钟、候补调度每分钟处理到期状态；开启自动刷新也不能消除业务调度延迟。

## 八项指标与计算精度

| 指标 | 精确定义 | 空值与说明 |
| --- | --- | --- |
| 根预约数 | 过滤范围内 `parent_id IS NULL` 的有效预约数，含取消、爽约与 ACTIVE | 无记录为 0；续约不增加次数 |
| 签到率 | C / (C + N)，C 为状态 CHECKED_IN、IN_USE、COMPLETED 且存在签到时间的根数，N 为 NO_SHOW 根数 | ACTIVE、CANCELLED 不进分母；分母 0 为 null |
| 爽约率 | N / (C + N) | 与签到率同分母；不用用户累计爽约次数 |
| 记录使用分钟数 | 各根链合并有效区间后向下取整秒，再合计，最后除以 60 | 未使用为 0；不能把预约时长当作已使用时长 |
| 候补记录转化率 | V / (V + E)，V 为 CONVERTED 候补数，E 为 EXPIRED 候补数 | WAITING、NOTIFIED 不进分母；分母 0 为 null |

新增 `checkedInUserCount`：符合现有签到口径的根预约按用户去重。每日、整期、每日单馆、整期单馆独立计算，跨日及跨馆不能相加，用户 ID 不离开数据库聚合。新增 `usageMinutesPerCheckedInUser`：记录秒数÷60÷同期签到人数，人数零为 null。新增 `rootCancellationRate`：取消根预约数÷全部根预约数，保留 `rootCancellationNumerator`、`rootCancellationDenominator`，续约子段不另计取消。

续约链必须属于同一用户、座位、馆和日期。对于 CHECKED_IN、IN_USE、COMPLETED 段，有效起点为预约开始与签到时间的较晚者；有效终点为预约结束、完成时间（存在时）与 `asOf` 的最早者。非正区间为零；其他状态为零。提前签到不增加用时，提前签退截断用时，未来预签到续约段未开始时为零。

每根链先求区间并集、累计微秒，再向下取整为秒，最后跨根求和。跨根或跨座位不合并。小时分摊按每根链按小时排序后的累计微秒取整差分配，确保小时秒数之和等于日秒数。例如 09 点 0.4 秒、10 点 0.6 秒，共 1 秒，小时分配为 0 和 1，不能逐小时各取整为 0。两个不同根各 0.6 秒，则日用时为 0 秒。

比例在除法后 ROUND_HALF_UP 至八位小数；保留分子和分母。签到率和爽约率的精确分数互补，分别舍入后可能有末位差。分钟由整数秒除以 60 后保留八位小数，展示可格式化为两位。跨日、跨馆、跨楼层或跨区域时先汇总计数和秒，再计算比率，禁止平均百分比。计数和秒要求精确相等，分钟相对精确分数的绝对误差小于 `1e-8`。

候补主动取消和到期当前均为 EXPIRED，普通预约也可能转换匹配候补，故此指标不命名为通知点击转化率，不从现有状态推断终结原因。

## 结果类型与状态

以下公共类型已在 Java 和 TypeScript 中实现。数值以 JSON number 表达，计算采用整数及十进制类型；若计数或秒数超出 JavaScript 安全整数范围，应拒绝交付并记录诊断，不允许静默精度损失。

| 类型 | 字段与含义 |
| --- | --- |
| Metadata | `contractVersion="online-v1"`、`metricVersion="2.0"`、`source="BUSINESS_DB"`、`timezone="Asia/Shanghai"`、`asOf`、`queriedAt` |
| Filter | `libraryId: UUID或null`、`libraryName: string或null`、`floor: integer或null`、`area: enum或null`；全馆时馆 ID 和名称均为 null，展示层翻译“全部馆” |
| Quality | `status: PASS或WARN`、`issues: [{code, count}]`；按原因码排序、数量为正整数。PASS 的 issues 为空；WARN 只含警告 |
| Period | `dateFrom`、`dateTo`、`periodStatus: COMPLETE或IN_PROGRESS`、`dataStatus: EMPTY或HAS_RECORDS`、`quality: Quality`、`summary: Metrics`、`daily: Day[]` |
| Day | `businessDate`、`periodStatus`、`dataStatus`、`metrics: Metrics`；补齐每个请求日期并升序返回 |
| Hour | `businessDate`、`hour: 0..23`、`usageSeconds`；启用时补齐每日 24 槽，无用时为 0，按日期与小时升序 |
| Change | `delta`、`percentagePoints`、`relativeChange`、`reasonCode`；不适用或不可计算的数值为 null |
| RankingItem | `rank`、`libraryId`、`libraryName`、`value`、`numerator`、`denominator`、`smallSample`、`previousValue`、`change` |

`Metrics` 保留现有 camelCase 数值字段：`rootReservationCount`、`checkedRootCount`、`noShowRootCount`、`activeRootCount`、`cancelledRootCount`、`usageSeconds`、`usageMinutes`、`convertedWaitlistCount`、`expiredWaitlistCount`、`pendingWaitlistCount`，以及 `checkinNumerator`、`checkinDenominator`、`checkinRate`、`noShowNumerator`、`noShowDenominator`、`noShowRate`、`waitlistNumerator`、`waitlistDenominator` 和 `waitlistConversionRate`。2.0 兼容追加上述五个字段；人数为整数，人数零时人均分钟 null，分母零时对应 Rate 为 null。旧响应可能缺少新字段，显示为空，不伪造零。

`dataStatus` 仅反映过滤后是否有根预约或候补记录：总数为零为 EMPTY，否则 HAS_RECORDS。无记录时 summary 仍是完整 Metrics：计数与秒为零，四个比率及人均分钟为 null；不沿用“无批次时 summary=null”。正常返回不含用户明细。

错误沿用现有 Result 包装和 HTTP 处理习惯，业务消息按请求语言生成。失败响应 `data=null`，不能伪造 PASS、空数据或零指标：

| 情况 | 业务码 | 稳定原因码 |
| --- | --- | --- |
| 日期、筛选或范围不合法 | A0400 | ANALYTICS_INVALID_QUERY |
| 未来业务日期 | A0400 | FUTURE_BUSINESS_DATE |
| 馆舍不存在 | A0410 | LIBRARY_NOT_FOUND |
| 无权限或登录限制 | 沿用现有鉴权业务码 | 沿用现有鉴权规则 |
| 数据质量存在严重错误 | C0002 | ANALYTICS_DATA_INVALID |
| 分析关闭、连接不可用或查询超时 | C0002 | ANALYTICS_DISABLED、ANALYTICS_UNAVAILABLE、ANALYTICS_TIMEOUT |
| 分析并发限额已满 | C0002 | ANALYTICS_BUSY |
| 整数不能安全交付 | C0002 | ANALYTICS_NUMERIC_OVERFLOW |

严重错误包括重复主键、缺失关联或父预约、续约循环或缺失根、链身份或日期不一致、非法时段或枚举、缺失必要动作时间、完成早于签到。受数据库约束直接防止的情况也保留为质量契约。查到与所选日期或座位相关的链时，必须校验完整父链，不能先丢弃跨界父记录再汇总。有效使用区间重叠为 OVERLAPPING_USAGE 警告，合并去重后仍交付结果；警告不会自动禁止比较。

## 公开接口与内部工具

全路径前缀为 `/api/v1`。第三阶段在明确在线模式下一次接入看板、AI、周报，不在同一响应中混用离线和在线数据，也不因故障自动切换来源。第三阶段已实现以下 online 行为，offline 仍保留原响应。

| 入口 | 待实现的请求与结果 |
| --- | --- |
| GET `/admin/analytics/filters` | 保留现有 libraries、locations 结构；查询当前业务维度 |
| GET `/admin/analytics/dashboard` | 保留五个筛选参数；增加 `includeHours` 布尔参数，默认 false。返回 `{metadata, filter, period, hours}`，未请求 hours 时为 [] |
| GET `/admin/analytics/comparison` | 新增；当前日期与筛选同上，可选 previousFrom、previousTo，必须同时提供；未提供则自动取紧接当前区间之前的等长区间。增加 metric、groupBy、direction；返回 `{metadata, filter, current, previous, comparable, comparisonReason, changes, ranking, excludedLibraries, totalLibraries}` |
| AI `queryMetrics` | 复用统一服务的 Period 和 Metadata；支持 TOTAL、LIBRARY 分组，LIBRARY 可查询今日排名；所有结果标注进行中与样本量 |
| AI `comparePeriods` | 复用 comparison，与页面同一计算路径；一次返回两期及各馆数据 |
| AI `getAnalyticsFilters` | 保留分页与名称筛选，批量取得当前馆位置，不逐馆扫描聚合表 |
| AI `getPublicationStatus` | 在线模式不再注册，替换为 `getAnalyticsStatus`，只返回配置启用和连接可用状态，不提供发布批次或改变统计结果 |
| 周报内部调用 | 使用同一服务，在一份快照中获取两周五项指标、每日点及 Metadata，随后释放事务再调用模型 |

`metric` 枚举为 ROOT_RESERVATIONS、CHECKIN_RATE、NO_SHOW_RATE、USAGE_MINUTES、WAITLIST_CONVERSION_RATE、CHECKED_IN_USERS、USAGE_MINUTES_PER_CHECKED_IN_USER、ROOT_CANCELLATION_RATE，默认 ROOT_RESERVATIONS；`groupBy` 为 TOTAL 或 LIBRARY，默认 TOTAL；`direction` 为 ASC 或 DESC，默认 DESC。`changes` 以全部八个指标枚举为键，值为 Change。排名只针对 metric，TOTAL 时 ranking=[]、excludedLibraries=0、totalLibraries=0。

两期都必须等长，长度不合法返回参数错误；包含今天时返回 `comparable=false`、`comparisonReason=PERIOD_IN_PROGRESS`，两期汇总和趋势仍可读，changes 的五个值均为 null，ranking=[]。不提供同期进度比较。只要两个周期均已结束就可比较，即使没有记录；空分母对单个指标的 Change 单独处理，不把整个周期认作缺失。

可计算时 delta=当前值−前期值；比例的 percentagePoints=delta×100，计数和分钟的 percentagePoints=null。relativeChange=delta/前期值，保留八位小数，展示为百分比。任一期比例为 null 时三个变化值为 null，reasonCode=ZERO_DENOMINATOR；前期值为零时保留 delta 和适用的 percentagePoints，relativeChange=null，reasonCode=ZERO_BASELINE；其余 reasonCode=null。对重叠周期不做跨期加总。

LIBRARY 排名包含当前筛选匹配的馆；按 value 排序，同值并列并采用 1、1、3 名次，馆名和 UUID 为稳定次序。只排除比例分母为零的馆，计入 excludedLibraries；小样本不排除。固定返回前 10 项，totalLibraries 为候选馆数。`analytics.small-sample-threshold` 默认 20，合法正整数；`0 < denominator < threshold` 时 smallSample=true，计数与分钟的 numerator、denominator 为 null、smallSample=false。

## 旧字段与报告兼容

| 旧内容 | 在线替代 |
| --- | --- |
| partitions、recentRuns、modelRunId、inputRunId、generatedAt | 在线响应移除；数据时效用 Metadata；数据库内部日志不伪装成发布批次 |
| published、publishedDays、publishedDates、missingDates、coverage | 用 periodStatus、dataStatus 表达查询周期和实际记录；不生成假发布记录 |
| asOfFrom、asOfTo | 同响应统一 metadata.asOf；禁止混合多个截点 |
| quality 字符串 | Quality 对象，显示稳定原因及数量，不展示个人记录 ID |
| queriedAt | 在线数据使用 metadata.queriedAt；AI 外层 AiQueryResult 的查询完成时间使用同值 |
| summary=null | 成功但无记录改为完整零计数和 null 比率；错误走失败 Result |
| 周报 CHECK_PUBLICATION 建议 | 新报告改为针对实际质量或进行中周期的建议，不再检查已退役批次 |

第三阶段同时修改前端类型、页面、工具提示、知识资料和报告渲染，不仅修改分析 SQL。服务端已支持 `analytics.mode=offline|online`，过渡期缺省为 offline，保留 `analytics.enabled` 开关；第三阶段部署时显式设置 online，`analytics.url/user/password` 指向业务库只读身份，不自动继承业务写账号。客户端不能请求任意数据源；旧离线入口在退役前仅用于隔离环境比对，不作为自动回退。第七阶段删除 offline 选项及失效配置。

已有 `weekly-v1` 报告的 document、selection、语言及指标快照不变，继续使用原渲染器；第三阶段在线报告模板使用 `weekly-online-v1`（第六阶段新建改用 `weekly-online-v2`），持久化完整 Metadata 与事实。按版本分发 PDF 渲染，不仅替换单一 VERSION 常量。历史下载不查业务库、不调用模型，后续业务记录变化不重算旧报告。保留原请求幂等和归属规则。

## 独立样例与可执行校验

[样例目录](../../test/fixtures/analytics/README.md)以 [provenance.json](../../test/fixtures/analytics/provenance.json)记录来源提交、文件 SHA256 和数量。原始 [cases.json](../../test/fixtures/analytics/cases.json)有 18 个快照，[invalid.json](../../test/fixtures/analytics/invalid.json)有 4 个异常场景，两份逐字节保留；原离线样例继续留在原位供旧测试使用。

[extensions.json](../../test/fixtures/analytics/extensions.json)增加 9 个指标快照和 9 个策略场景，所有预期为人工指定，不由待测聚合算法反算：

| 场景 | 人工预期 |
| --- | --- |
| cross_hour | 10:30–11:15 为 2700 秒，小时分别 1800、900 |
| microsecond_chain | 同根的 0.4+0.6 秒为 1 秒，小时分配 0、1 |
| microsecond_separate_roots | 两个根各 0.6 秒，按根取整再求和为 0 |
| overlap_warning | 根链 09–11 与 10–12 的并集 10800 秒，保留警告 |
| weighted_libraries | 两馆签到率 1/1 与 1/3，合计 2/4=0.5 |
| empty_records | 成功但无记录：计数和秒数 0，三个比率 null |
| today_in_progress | 10:00 签到，固定时间 10:30，已使用 1800 秒 |
| sample_19 与 sample_20 | 19 条与 20 条签到根分别为 68400 与 72000 秒，覆盖默认阈值两侧 |

策略场景分别固定零基数变化、空分母变化、百分点与相对变化、今日不比较、完整日可比较、拒绝未来日期及样本量 0、19、20 的结果。指标样例的 library_id 是已关联的虚构维度投影，第二阶段真实库适配器应按独立馆、用户、座位表装载，不向业务预约表添加该列。

扩展指标快照的 expected_hours 为 24 个整数秒槽；未出现的小时填 0。expected_by_library 仅在跨馆场景提供。策略样例不伪装成业务行，单独保存 input 与 expected。样例中的同组不同截点是独立快照，不能同时装载后作为总量计算。

[校验器](../../test/helpers/analytics_contract.py)只检查投影字段白名单、时间、父链质量及人工预期之间的约束，不实现使用时长聚合或在线查询。浮点 JSON 由 Decimal 读取。测试会把样例和校验器复制到仓库外临时目录，以隔离解释器及禁用网络执行，证明没有原离线工具的隐式依赖。

仓库根目录执行：

```sh
uv run --frozen --project test pytest test/tests/test_analytics_contract.py
```

该命令使用现有 Python 测试环境，API 登录 fixtures 未被请求；不需要数据库、Docker、dbt、Airflow 或模型。第二阶段必须以这些输入及人工预期验证真实 PostgreSQL 计算，第一阶段校验通过不代表在线 SQL 已正确。

## 性能基准与后续验收

以下是初步目标，第二阶段结合实际机器基线校准，不是已测性能承诺。

| 项目 | 初步目标 |
| --- | --- |
| 数据规模 | 十万条预约段，包含续约、取消、爽约、候补关联；生成固定种子并记录根数、候补数、馆数和日期分布 |
| 并发 | 5 个并发分析客户端，同时 5 个并发预约写入客户端；独立于用户的调用限额记录等待及拒绝数 |
| 七日汇总与比较 | 每个操作的端到端 P95 ≤1 秒，包括排队等待 |
| 年度聚合 | P95 ≤3 秒；小时热力图单独测量，不强制并入首屏请求 |
| 业务写入影响 | 写入 P95 相对无分析负载基线上升 ≤20%，无新增业务错误；预设的座位冲突另计 |
| 看板渲染 | 收到响应后至主要图表可交互 P95 ≤1 秒；初始不加载小时热力图，七日和年度范围分别测量 |

测量使用相同数据和客户端负载，对比无分析、只有分析、混合负载三组。每组预热 60 秒，正式采样至少 5 分钟；七日和年度查询分别测量，按操作统计 P50、P95、失败率、连接池等待和超时。记录 CPU、内存、PostgreSQL 配置、索引、网络、工具版本、命令与缓存条件。冷启动首请求单列，不与稳态采样混合；无缓存是在线首版默认条件。

页面渲染先以本地产物、Chromium、1440px 视口测量，记录机器和浏览器版本，第五阶段增加移动端及交互细项；第二阶段先提供查询耗时和响应大小基线。分析连接、语句超时、并发上限及数据库权限在第二阶段实现，缓存仅在执行计划和并发测量证明必要时增加。性能校准结果需记录目标变更原因，不能把降低目标写成通过原目标。

### 2026-12-08 验收规则澄清

上述5+5客户端持续密集负载保留为历史压力基线，尚无业务证据证明它是正常峰值。七日1秒、年度3秒、写入影响20%及渲染1秒数值不变；不根据旧拒绝率选择新的允许失败率。按用户选择，正常负载与可用性目标保持待校准，先使用预先固定的1、2、4、8分析工作流/秒网格测量容量，合成等比例操作不代替业务分布。容量拒绝仍计失败，超时/未知错误、业务错误、资源泄漏与写入影响超标仍失败；任何容量档位结果均不自动形成业务性能通过或退役资格。正式协议和结果字段见[整体验收指南](../guides/online-analytics-acceptance.md)。历史结果不重新判定。

## 当前入口与后续依赖清单

| 入口或依赖 | 当前实现 | 后续处理 |
| --- | --- | --- |
| 看板读取 | AnalyticsService（原路径：`backend/src/main/java/com/libseat/service/AnalyticsService.java`，已退役）、AnalyticsConfig（原路径：`backend/src/main/java/com/libseat/config/AnalyticsConfig.java`，已退役）、[AnalyticsController](../../backend/src/main/java/com/libseat/controller/AnalyticsController.java) | 第二阶段建立只读业务连接和统一计算，第三阶段切换 |
| 前端看板与类型 | [AnalyticsPage](../../frontend/src/pages/admin/AnalyticsPage.vue)、[analytics API](../../frontend/src/api/admin/analytics.ts) | 更新响应和时效展示，后续按需加载小时数据 |
| AI 运营工具与说明 | [AiAnalyticsTools](../../backend/src/main/java/com/libseat/ai/analytics/AiAnalyticsTools.java)、[AiAnalyticsAnswer](../../backend/src/main/java/com/libseat/ai/analytics/AiAnalyticsAnswer.java) | 复用统一服务，调整状态工具、模板文字与历史结果处理 |
| 通用 AI 流程 | AiService、AiGateway、AiConversations、SpringAiGateway、AiToolExecution、KnowledgeAdvisor | 保留用途隔离，更新在线事实与元数据，不影响个人助手 |
| 周报与 PDF | [AiReportService](../../backend/src/main/java/com/libseat/ai/report/AiReportService.java)、[ReportContent](../../backend/src/main/java/com/libseat/ai/report/ReportContent.java)、[AiReportPdf](../../backend/src/main/java/com/libseat/ai/report/AiReportPdf.java) | 保留旧报告并增加在线模板分发 |
| 前端 AI 与报告 | admin AI/reports API、AiAnalyticsCard、AiReportDocument、AI 运营与周报页面 | 同步新结果、旧报告兼容和双语资源 |
| 业务数据 | libraries、seats、users、reservations、waitlists | 最小只读权限；现有索引需按在线查询检查执行计划 |
| SQL 升级 | [i18n 迁移](../../backend/sql/migrations/20261201_i18n.sql)同时涉及用户偏好和报告表 | 后续追加兼容迁移，不能随分析改造删除用户语言偏好 |
| 知识资料 | 中英文指标指南、管理员指南、目录、检索样例和索引 | 第三阶段更新在线说明并同步索引 |
| 离线平台 | ingestion、warehouse、modeling、orchestration、Airflow 及专用演示和验证脚本 | 保留到第七阶段；退役前迁完测试及质量规则 |
| 保留依赖 | Ollama、pgvector、PDFBox、报告字体、POI | 仍服务知识检索、报告及 Excel，不属于本次删除范围 |

完整实施顺序见[七阶段草稿](online-analytics-plan.md)，当前运行方式仍见[现行文档索引](../README.md)。

## 候补过程接口（2.0）

管理员 GET `/admin/analytics/waitlist-process` 和只读 AI `getWaitlistProcess` 接受相同日期/馆/楼层/区域，AI 可省略双日期使用默认周期。仅 online 提供，offline 明确拒绝 C0002 / ANALYTICS_ONLINE_ONLY，不注册该 AI 工具。日期按候补目标业务日，维度采用当前业务关系。所有聚合在一次独立只读快照内，统一 Metadata/asOf，读取前后均校验管理员权限。HTTP 和工具均使用同一 `kind=WAITLIST_PROCESS` 结果。

| 字段 | 定义 |
| --- | --- |
| metadata/filter/dateFrom/dateTo/periodStatus | 与统一在线查询规则一致 |
| coverage | collectionStartedAt、completeCount（有创建事件）、incompleteCount（无创建事件）、status=SUFFICIENT/INSUFFICIENT、reasonCodes |
| terminalReasons | 仅完整且已终结过程，`{reason,count}[]`；无完整样本时 [] |
| notifiedConversion | numerator、denominator、rate、sources={waitlistConfirm,reservationMatch} |
| pendingNotifiedCount | 完整、曾通知、未终结的记录数 |
| creationToTermination / creationToConversion | `{averageMinutes,sampleCount}`，分别针对终结与转换；无样本平均值为 null |

coverage 原因码包括 BEFORE_COLLECTION、INCOMPLETE_PROCESS、NO_COMPLETE_SAMPLES。采集起点一次性保存，迁移重跑不重置；旧候补后续真实动作可以记录，但缺少创建事件不进入完整过程指标。覆盖不足时聚合只代表已覆盖完整样本，不补零历史。

通知后转化率分母为完整、曾通知且已终结的候补，分子为其中成功转换者。多次通知只计一次。来源 WAITLIST_CONFIRM（候补确认）及 RESERVATION_MATCH（普通预约匹配）均计入并分别披露；sources 针对该通知后转换群体，未经通知的转换可进入终结分布和转换等待时长。终结原因 CANCELLED、WAIT_EXPIRED、OFFER_EXPIRED、INELIGIBLE、CONVERTED。等待时长从创建事件至终结事件，秒数÷60 后平均至八位小数。进行中周期照常披露状态，不把未终结样本算作失败。

事件保存前后状态、时间、类型、适用的通知时段与截止、预约及来源。创建/实际通知/终结与业务事务同提交，临时撤回通知无事件，失败整体回滚。部分唯一索引保证最多一条终结；随候补生命周期删除。不新增客户端来源参数或锁，保留状态枚举。

## 第五阶段兼容扩展

指标2.0、online-v1及原 daily/summary 不变，新增 granularity=DAY/WEEK/MONTH 与 buckets；桶使用上海日/周/月边界，边缘裁剪，人数独立 SQL 去重，比例从累计分子分母计算。comparison 新增 compare（默认true）和 excludeSmallSamples（默认false）；排除样本先于排序及前十截取，计入 excludedLibraries。counts 排名没有比例样本分母，人均分钟以去重签到人数披露样本。

管理员只读下钻采用专用 reservation-records、waitlist-records 及候补 events 接口，仅在线。列表不含身份信息；总数与当前页共享本次快照，不保证与先前看板相等。根预约筛选不含续约子段；候补过程群体与第四阶段定义一致，重复通知计一次。历史无创建事件保持不完整，原因/来源群体不推断旧记录。分页、完整字段和枚举见[接口参考](../reference/api.md#在线聚合与业务下钻第五阶段)。

页面 URL 保存已提交筛选和比较条件；旧请求不得覆盖新查询，权限失效清除结果，BUSY 手动重试。小时按需、七天分页，比较两期按各自真实日期展示。CSV 使用已查询事实，提供实际来源与截止、分子分母及覆盖，不导出明细，最多5000条数据行/5 MiB。原报告投影剔除 granularity/buckets，模型上下文不携带 buckets；第六阶段已增加报告与模型趋势能力，见下文。


## 第六阶段兼容扩展

queryTrends 仅 online 管理员可调用，复用现有日期/馆/楼层/区域规则与八项 Metric。trend-v1 保留完整每日序列、所有并列极值/最大日升降/最长严格连续升降（至少三日），持平/null/日期缺口打断；今日不纳入并明示排除日期，无记录不生成有意义趋势，小样本保留。率差为百分点，计数/分钟为数值变化，零基数相对变化为空。模型副本去除每日点，长并列集合传前十及总数/截断；完整事实保存在卡片与成功会话历史。

多结果最终文字由服务端逐个渲染范围、指标、截止及结果/事实ID，完全重复事实去重，不同截止保留，不相加重叠范围，不推测因果。仅增加一个只读工具，六轮/八次调用、连接池和超时预算不变。

新建在线报告使用 weekly-online-v2 / weekly-select-v2 / 指标2.0。两周八项指标、两周趋势及候补过程共享一次只读快照/asOf，模型调用前事务结束。报告事实ID带本报告命名空间，摘要/变化/建议各至多三项；READY 前校验引用、重复、类别、数量与建议白名单，小样本及覆盖限制适用建议。保存八项指标、四图与两周过程证据，原两模板历史 JSONB 和 PDF 不重算，未知版本拒绝。无新表迁移或授权扩展；更新双语知识后对指定环境同步，测试只用隔离库与替身。具体字段见[接口参考](../reference/api.md#trendresult第六阶段)。
