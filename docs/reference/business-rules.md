# 业务规则与状态流转

2026-11-26 补充核对：同字段待审去重已由用户锁和部分唯一索引共同保障，验证见[测试指南](../archive/reports/testing-history.md#2026-11-26-一致性修复验证)。

文档核对日期：2026-11-25；业务基线：`7a0db25`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。依据 ReservationService、WaitlistService、AuthService、UserService、AdminService、AccountPolicy 和 ReservationScheduler。字段与错误码见[接口契约](api.md)。

## 时间、规则和账号

业务日期和时间以 `Asia/Shanghai` 为准，同一预约不能跨日，时段采用 `[startTime, endTime)`；相邻时段可衔接。创建预约、续约和候补要求整分钟，秒和纳秒必须为零，开始早于结束，开始不能早于服务端当前时间。

优先使用座位所属馆的 system_rules 整条记录，缺失时使用全局记录。馆级覆盖包含全部十项参数，不逐字段合并；删除馆级记录后恢复全局。读取馆级有效规则时，返回的 `libraryId=null` 表示当前使用全局规则。

| 规则 | schema 全局默认 | 开发种子“中心图书馆” |
| --- | --- | --- |
| 开放时间 | 07:00–22:00 | 08:00–21:00 |
| 提前预约上限 | 7 天 | 3 天 |
| 单次最短 / 连续最长 | 30 分钟 / 4 小时 | 相同 |
| 每日累计上限 | 8 小时 | 相同 |
| 可提前签到 / 迟到宽限 | 10 / 15 分钟 | 相同 |
| 爽约阈值 / 暂停天数 | 3 次 / 7 天 | 相同 |

这些是初始化值；运行中的规则以数据库和管理接口为准。调整规则会影响后续动作和定时处理，不为每份预约保存规则快照。

| 账号条件 | 登录、刷新、受保护访问 | 创建预约、续约、加入/确认候补 |
| --- | --- | --- |
| INACTIVE | 拒绝 A0603 | 拒绝 |
| LOCKED 或 lockedUntil 尚未到期 | 拒绝 A0601 | 拒绝 |
| SUSPENDED 或 suspendedUntil 尚未到期 | 可以 | 拒绝 A0602 |
| ACTIVE 且无有效限制 | 可以 | 继续校验其他规则 |

暂停账号仍可查看、取消、签到和签退已有预约，但操作本身仍受状态和时间限制。显式 `LOCKED` / `SUSPENDED` 状态不会因为截止时间过去自动变为 ACTIVE；管理员设为 ACTIVE 会清除 lockedUntil、suspendedUntil 与失败登录计数。

## 预约与额度

创建需要座位 AVAILABLE、日期在当天至提前天数上限以内、开放时间内、时长合规、每日额度未超限，且同座位同日期没有重叠占用。当前冲突查询以座位为维度，不提供“同一用户不同座位不能同时预约”的保证。

```mermaid
stateDiagram-v2
    [*] --> ACTIVE: 创建预约
    ACTIVE --> CHECKED_IN: 有效二维码和签到窗口
    ACTIVE --> CANCELLED: 用户或管理员取消
    ACTIVE --> NO_SHOW: 调度确认超时未签到
    CHECKED_IN --> COMPLETED: 签退或调度到期
    IN_USE --> COMPLETED: 兼容状态的签退或到期
```

占用状态为 ACTIVE、CHECKED_IN、IN_USE；COMPLETED、CANCELLED、NO_SHOW 不阻挡新预约。正常服务不会将 CHECKED_IN 再转为 IN_USE，该枚举保留兼容读取与完成处理。

每日累计按用户和日期计算，覆盖不同馆的预约，以本次目标馆的 dailyMaxHours 为上限。ACTIVE/CHECKED_IN/IN_USE 计完整预订时长；CANCELLED/NO_SHOW 计零；COMPLETED 取原结束时间与 completedAt 较早者，最少零秒。新时段按秒加入后比较上限。提前签退因此退回未使用额度，续约新增段也占额度。

## 取消与签到

用户取消仅限 ACTIVE；恰好开始前 30 分钟允许，晚于该时刻返回 B0301。非 ACTIVE 返回 B0300。管理员取消同样要求 ACTIVE，但不受提前 30 分钟约束；写取消原因、站内通知和审计日志。取消后在同事务触发候补递补。

签到要求预约归本人、状态 ACTIVE、二维码字符串与该座位 qrToken 完全匹配。签到窗口是：

```text
start - checkinEarlyMinutes <= now <= start + checkinLateMinutes
并且 now < end
```

宽限终点仍可签到，但到达预约结束时刻必定不能签到。成功状态 CHECKED_IN，记录 checkinAt；重复签到返回 B0400。二维码错误返回 A0400。公开座位响应不包含二维码，管理员从专用接口获取。

## 签退与续约链

签退接口为 `POST /api/v1/reservations/{reservationId}/checkout`，返回更新后的预约。

- 仅本人可以操作。COMPLETED 重复签退直接返回当前记录；其他非已签到状态返回 B0700。
- CHECKED_IN 或 IN_USE 可以签退；未来尚未开始的续约子段不能提前单独签退。已有开始生效的占用子段时，应对当前生效子段操作。
- 本段改为 COMPLETED，completedAt 不晚于原结束时刻，原 date/startTime/endTime 保留。未开始的占用后续段改为 CANCELLED，原因“签退取消未使用续约”；链释放范围用于一次连续候补计算。
- 服务端响应重新计算 canCancel、canCheckin、canRenew、canCheckout。按钮权限为即时快照，下一次请求仍可能因为时间或并发变化失败。

续约要求本段已签到、座位可用、账号允许分配、新结束晚于原结束、没有占用中的直接子段，而且在 `[原结束-15分钟, 原结束)` 内操作。新增段从原结束起，新段本身也要满足开放时间、最短/最长时长和每日额度；从链根开始到新结束的连续总时长不能超过 singleMaxHours。

续约创建新的 CHECKED_IN 记录，`parentId` 指向当前段，checkinAt 写为续约时刻，用户无须再次签到。原段不会被改写成更长时段。续约占用冲突返回 B0500；窗口或状态不允许返回 B0501。

## 候补与递补

```mermaid
stateDiagram-v2
    [*] --> WAITING: 加入候补
    WAITING --> NOTIFIED: 释放时段可满足最短时长
    WAITING --> EXPIRED: 取消或到期
    NOTIFIED --> CONVERTED: 成功创建预约
    NOTIFIED --> EXPIRED: 取消或通知到期
```

加入候补校验账号、座位和时段，拒绝本人相同座位、日期、起止时间下的 WAITING/NOTIFIED 重复记录（B0600）。当前接口不要求该时段已经满座，也不在加入时预占每日额度。WAITING 截止时间为等待结束减去该馆最短预约时长。

释放源包括用户取消、管理员取消、未签到爽约和提前签退。服务按重叠时段查找 WAITING，以 createdAt、id 升序递补，跳过或过期无分配资格账号，计算与释放范围相交的实际可用连续片段；开始取不早于当前时间的下一整分钟。createdAt 相同时以 id 排序。

同一释放范围存在尚有效的重叠 NOTIFIED 时不再发第二条。通知只提醒一位用户，不锁座；其他正常预约仍可能成功。offeredStartTime/offeredEndTime 是本次可确认范围，expiresAt 取“通知后 5 分钟”和“可用结束减最短时长”的较早值，响应中的 expiresAt 才是实际截止时间。

确认要求本人、NOTIFIED、`now < expiresAt`。若原 offeredStartTime 已过去，则抬高至当前下一整分钟，再调用普通创建预约的全部校验。预约创建与候补 CONVERTED 在同一事务完成；创建失败则保留原状态，可能返回冲突、额度或时长错误。普通预约成功也会将该用户包含本次完整预约范围的同座位候补改为 CONVERTED。

取消 WAITING/NOTIFIED 实际写 EXPIRED。取消 NOTIFIED 会立即递补；取消 WAITING 不触发额外通知。超时调度处理 WAITING 和 NOTIFIED 后递补。不存在独立的候补锁座或保留名额接口。

## 账号、邮件和审核

注册建立 STUDENT/INACTIVE 账号并发送激活邮件。密码要求 8–100 字符，含字母和数字；现有开发种子 `password` 是历史例外。登录连续失败 5 次设置 30 分钟 lockedUntil 并将失败计数清零；触发的当次仍为 A0600，锁定期间后续请求 A0601。成功登录清空失败计数与临时锁定，更新 lastLoginAt。

JWT access 默认 2 小时、refresh 默认 7 天，刷新重新读取账号状态与角色。logout 只返回成功，客户端丢弃令牌；当前没有服务端令牌黑名单、刷新令牌轮换存储或密码变更后的统一撤销机制。

邮件令牌默认 24 小时，随机 48 字节编码为 64 字符，包含类型、到期与使用时间。消费按用户加锁、刷新并再次校验，重复使用返回 A0202。激活遇显式/临时锁定不消费令牌、不标记邮箱验证；只把 INACTIVE 改为 ACTIVE，保留其他状态与暂停限制。

换邮箱先将目标写入 pendingEmail 和令牌 targetEmail，作废此前未用的换邮箱令牌，确认时要求目标仍与当前 pendingEmail 相同并检查唯一性。原邮箱在确认前保持生效。忘记密码请求无论邮箱存在与否均返回成功；重置密码消费令牌并更改密码，不解除账号状态。

phone 直接修改；密码通过 oldPassword 验证后修改；userNo、realName、department 需提交审核，长度上限分别 20、50、100。提交时先锁定并刷新申请人，再检查同字段 PENDING 和保存；部分唯一索引保证同用户同字段最多一条待审。重复提交返回 A0400，不同字段可分别申请，批准或拒绝后可重新提交。旧值从锁后用户读取，未填写院系时 oldValue 为 null。审核只接受 APPROVED/REJECTED，对申请人和申请串行处理，已处理记录不能再次决定；批准时重新验证字段并写入用户，再写审计记录。

## 调度、通知与审计

| 任务 | 周期 | 实际动作 |
| --- | --- | --- |
| 预约到期处理 | fixedDelay 300 秒 | 未签到超过宽限或到达结束转 NO_SHOW；已签到到期转 COMPLETED，完成时间为原结束 |
| 候补到期处理 | fixedDelay 60 秒 | 过期与递补 |
| 邮件令牌清理 | 每天上海时间 03:00 | 删除已过期且未使用的令牌，已使用记录保留 |

fixedDelay 从上一次执行结束后计时，因此状态落库可能滞后于边界；签到和确认候补接口自身仍校验时间。爽约累计达到阈值时计数清零，设置 suspendedUntil 为当前时间加 suspendDays，发送暂停通知，不强制将 status 改为 SUSPENDED。

实际生成的站内通知包括预约成功/取消、续约、候补、爽约、锁定和暂停。CHECKIN_REMINDER 与 SYSTEM 虽有枚举值，当前没有自动提前签到提醒任务或通用系统通知发送接口。签退、审核结果和任意管理员编辑也不都自动发送通知。

审计当前覆盖管理员编辑用户、取消预约、审核、更新或删除规则；图书馆与座位 CRUD 没有统一审计写入。具体限制和核查状态见[已知问题](known-issues.md)。

## 业务事实与运营分析

上述规则决定业务动作、状态和额度；分析模块只读取已采集记录，不修改业务规则，也不将 ACTIVE 推断成已落库的 NO_SHOW。运营分析的根预约、签到/爽约、使用分钟和候补转化口径统一见[在线分析说明](../guides/online-analytics.md)，不能用原管理概览的 ACTIVE 列表总数代替这些指标。

分析按上海目标业务日期归属；续约段与根链区分，未判定/未结案不进入比例分母，零分母为 null。as_of 只裁剪计算时间，不还原源历史状态；当前维度与日快照不能冒充任意历史时刻属性。接口结构见[管理员运营分析](api.md#管理员运营分析)。本次仅衔接文档，不重新审计或改动业务行为。
