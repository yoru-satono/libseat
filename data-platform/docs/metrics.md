# V1 指标契约 v1.0

核对日期：2026-11-25；业务基线：`7a0db25`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。本契约在 M0 确定，M2 已实现正式指标 SQL，M3 已提供分析接口及页面；本次补齐说明不改变 v1.0 公式或业务行为。

## 公共约定

- 业务时间统一 `Asia/Shanghai`。源 `date + time` 解释为上海本地时间，动作时间为带时区的时间点；区间均为 `[start, end)`。
- 日归属使用预约或候补目标 `date`，不按 `created_at` 分组。基本汇总粒度为 `(library_id, business_date)`；根预约链须属于同一用户、座位、馆和日期。
- 预约段粒度为 `reservation_id`；根预约为 `parent_id IS NULL`，续约通过父链定位根；候补粒度为 `waitlist_id`。
- `as_of` 是用时裁剪截点，不是源状态的时间旅行参数。源最新状态已经包含后续变化时，不能据此还原过去。样例各自是明确的源当前快照。
- 指标契约版本为 v1.0。M0 本身不新增业务端点；现行 M3 分析接口按日期返回业务日期、源/模型批次、`asOf`、生成时间及质量状态，字段以[统一接口契约](../../docs/reference/api.md#管理员运营分析)为准。
- 计数为非负整数；使用时长保存非负整数秒。源时间可能精确到微秒，先合并区间并累加同一根链的时长，再向下取整到秒，不逐段舍入。
- M2 的分钟值由整数秒除以 60，存为 `numeric(30,8)`；与精确除法结果的绝对误差小于 `1e-8` 分钟。计数与整数秒必须精确相等，展示时才将分钟格式化为两位小数。小时分配采用累计微秒取整差，确保小时秒数之和等于根链和日报秒数。
- 比例是 `0–1` 数值，保留分子分母；数据库采用 `numeric(18,8)`，在除法后四舍五入至八位小数；分母零为 SQL NULL / JSON null。页面展示百分比并将空值显示为“暂无可判定数据”。不能把各馆百分比直接平均，跨馆必须重算分子之和 / 分母之和。

## 五个核心指标

### 根预约数 `root_reservation_count`

对目标日期内 `parent_id IS NULL` 的有效记录去重计数，包含取消、爽约与未判定的 ACTIVE。续约新增段不增加次数。取消数 `cancelled_root_count` 与待判定数 `active_root_count` 同时保留；主键重复属于质量错误，不通过静默去重掩盖。

字段：`reservation_id, parent_id, date, status`，由 `seat_id → seats.library_id` 归属图书馆。来源：[ReservationService.createReservation / renew](../../backend/src/main/java/com/libseat/service/ReservationService.java)。`renew` 创建新的 CHECKED_IN 子段，不能直接以预约表行数计预约次数。

### 签到率 `checkin_rate`

记 `C` 为有 `checkin_at` 且状态属于 CHECKED_IN/IN_USE/COMPLETED 的根预约数，`N` 为 NO_SHOW 根预约数。

`numerator = C`，`denominator = C + N`，`value = C / (C + N)`。ACTIVE 未判定和 CANCELLED 均排除。这里的“已判定”指签到结果已知，不表示全部预约已经使用结束。

字段：根定位字段及 `status, checkin_at`。来源：[checkIn / processExpiry](../../backend/src/main/java/com/libseat/service/ReservationService.java)。只读取源状态，不因当前时间超过宽限就由数仓擅自把 ACTIVE 改为爽约；调度延迟需要通过未判定数披露。

### 爽约率 `no_show_rate`

`numerator = N`，`denominator = C + N`，`value = N / (C + N)`。与签到率使用同一分母，非空时两者之和为 1（展示舍入前）。来源同签到率。不得使用用户累计 `no_show_count` 代替明细：业务达到阈值时会清零这个计数。

### 系统记录的使用分钟数 `usage_minutes`

仅对 CHECKED_IN/IN_USE/COMPLETED 段计算：

```text
segment_start = max(date + start_time, checkin_at)
segment_end   = min(date + end_time, completed_at（如存在）, as_of)
区间为空或 segment_end <= segment_start 时，用时为 0
按同一根预约将上述区间求并集，累加区间长度后取整秒
usage_seconds = 各根链整数秒之和
usage_minutes = usage_seconds / 60
```

提前签到不增加时长；迟到从实际签到开始；尚未开始的预签到续约段为零；取消/爽约段为零；提前签退由 `completed_at` 截断。用时不按用户跨座位求并集，跨座位重叠是否允许属于业务规则，而不是在分析中擅自修正。根链时段重叠要记录质量异常，求并集用于防止重复累计，不能替代异常报告。

字段：根定位字段、`date, start_time, end_time, status, checkin_at, completed_at`。来源：[renew / checkout / cancelDescendants / processExpiry](../../backend/src/main/java/com/libseat/service/ReservationService.java)、[BusinessTime](../../backend/src/main/java/com/libseat/common/BusinessTime.java)。

COMPLETED 却缺少签到/完成时间属于严重质量错误，不猜测补齐。IN_USE 是兼容状态，按已签到处理。热力图在小时槽位内裁剪有效区间，小时合计与日明细保持一致。

这是“系统记录的使用”，不等于物理占座时长或真实在馆人数。`usage_minutes` 展示保留两位小数，计算与核对使用秒。

### 候补记录转化率 `waitlist_conversion_rate`

记 `V` 为 CONVERTED 记录数，`E` 为 EXPIRED 记录数。

`numerator = V`，`denominator = V + E`，`value = V / (V + E)`。WAITING/NOTIFIED 不进入分母，保留 `pending_waitlist_count`。归属候补自身目标日期与座位馆舍。

来源：[WaitlistService.convert / cancelWaitlist / expire](../../backend/src/main/java/com/libseat/service/WaitlistService.java)、[ReservationService.convertMatching](../../backend/src/main/java/com/libseat/service/ReservationService.java)。普通预约也可能把匹配候补置为 CONVERTED；取消候补与到期都写 EXPIRED。因此不能将指标命名为通知点击转化率，也不能从状态推断用户主动取消还是超时。

## 样例格式与人工预期

[cases.json](../fixtures/cases.json) 包含 16 组、18 个独立快照。`boundary_start/middle/end` 属于同组的三个截点；每个快照的 UUID 基于其 case_id 隔离，便于同时载入，不能将三个快照相加作为业务总量。

每条 case 包含：`case_id, scenario_group, title, explanation, business_date, as_of, reservations, waitlists, expected_metrics, expected_probe`。所有 ID 为固定 UUID5，用户/馆/座位均为虚构。UUID 命名空间与版本存于 JSON 顶层。

`expected_metrics` 保存五个核心指标、比例分子分母及三个上下文计数；`expected_probe` 保存人工指定的预约段/根/候补输入计数。JSON 中的 `library_id` 是已关联的馆归属，业务源 reservations/waitlists 表本身没有这个字段。

| 组 | 场景 | 根数 | 签到 C / 爽约 N | 用时秒 | 转化 V / 过期 E / 未结案 |
| --- | --- | ---: | --- | ---: | --- |
| 1 | 正常 10:00–11:00 | 1 | 1 / 0 | 3600 | 0 / 0 / 0 |
| 2 | 用户取消 | 1 | 0 / 0 | 0 | 0 / 0 / 0 |
| 3 | 爽约 | 1 | 0 / 1 | 0 | 0 / 0 / 0 |
| 4 | 09:50 提前签到 | 1 | 1 / 0 | 3600 | 0 / 0 / 0 |
| 5 | 10:25 提前签退 | 1 | 1 / 0 | 1500 | 0 / 0 / 0 |
| 6 | 一次续约 | 1 | 1 / 0 | 5400 | 0 / 0 / 0 |
| 7 | 两次续约 | 1 | 1 / 0 | 7200 | 0 / 0 / 0 |
| 8 | 签退取消未来子段 | 1 | 1 / 0 | 3300 | 0 / 0 / 0 |
| 9 | 候补过期 | 0 | 0 / 0 | 0 | 0 / 1 / 0 |
| 10 | 候补转化与对应预约 | 1 | 1 / 0 | 3600 | 1 / 0 / 0 |
| 11 | 未判定预约、未结案候补 | 1 | 0 / 0 | 0 | 0 / 0 / 2 |
| 12 | 开始 / 中途 / 结束 | 各 1 | 各 1 / 0 | 0 / 1800 / 3600 | 各 0 / 0 / 0 |
| 13 | 一签到、一爽约 | 2 | 1 / 1 | 3600 | 0 / 0 / 0 |
| 14 | 10:10 迟到签到 | 1 | 1 / 0 | 3000 | 0 / 0 / 0 |
| 15 | 10:00:30 签到 | 1 | 1 / 0 | 3570 | 0 / 0 / 0 |
| 16 | 混合候补状态 | 1 | 1 / 0 | 3600 | 1 / 1 / 2 |

比例的手算规则为本表 C/(C+N)、N/(C+N)、V/(V+E)，零分母为 null；具体说明写在每个 case 的 `explanation`。这些业务输入是人工给定的黄金值，不是通过被测 SQL 反算。M0 只检验结构、质量和比值表示的一致性；业务 SQL 与黄金值的逐项验证已由 M2 专用验收实现，历史结果见[M2 验收记录](m2-acceptance.md)。

[invalid.json](../fixtures/invalid.json) 的四种错误必须分别报告 `DUPLICATE_PRIMARY_KEY`、`MISSING_PARENT`、`RENEWAL_CYCLE`、`INVALID_INTERVAL`。只用于负向质量检查，不进入数据库或指标汇总。
