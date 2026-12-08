# 接口契约

2026-11-26 补充核对：更新空白校验、待审去重和响应空值约定；下列 V1 基线标识保留。实际修复验证见[测试指南](../guides/testing.md#2026-11-26-一致性修复验证)。

核对日期：2026-11-26；业务基线：`7a0db25`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。原 V1 为 9 个 Controller、60 个方法/路径组合（58 个业务接口、2 个分析接口）。AI0 增加1个控制器、6个接口，AI2 增加1个控制器、1个来源读取接口，AI3 增加1个控制器、4个确认操作接口，AI4 增加1个控制器、6个管理员接口，当前合计 **13 个控制器、77 个方法/路径组合**。本文件是当前接口入口；历史规范仅归档。

导航：[约定与认证](#约定与认证) · [响应与错误](#响应与传输错误) · [查询和时间](#查询参数与时间格式) · [路由清单](#路由清单) · [请求结构](#请求结构) · [响应结构](#响应结构) · [枚举](#枚举) · [错误码](#错误码)

## 约定与认证

- 普通业务开发基址为 `http://localhost:8080/api/v1`；专用 V1 演示为 `http://localhost:18081/api/v1`，见[V1 交付说明](../guides/v1-delivery.md)。下表路径省略 `/api/v1`。路径中的 id、seatId、userId、reservationId、waitlistId、requestId 均为必填 UUID；JSON 字段使用 camelCase，枚举使用大写字符串。
- 匿名表示不必带认证；登录表示携带 `Authorization: Bearer <accessToken>`，管理员也可访问本人接口；ADMIN 需要数据库当前角色为管理员。refresh token 只放刷新接口请求体，不能充当 access token。停用、锁定、暂停的权限差异见[业务规则](business-rules.md#时间规则和账号)。
- 七个公开认证接口：register、activate、login、refresh、password/reset-request、password/reset、email/confirm。logout 需登录；GET seats/libraries 公开，座位写入仅管理员。
- 除明确可选外，请求体 DTO 本身必需；无请求体接口不要包装空 data。业务列表筛选通常可选，分析 dashboard 的 dateFrom/dateTo 必填，分页默认值见下表；路径与主体中的标识不存在通常 A0410，访问他人记录通常 A0301。
- 下表“行为 / 主要失败”列列出主要业务错误；所有接口仍可能出现统一参数、鉴权、完整性或服务器错误。未承诺所有失败都只限于该列。

## 响应与传输错误

请求使用 `Accept-Language` 选择显示语言，支持中文和英文语言范围，分别映射到 `zh-CN` 和 `en-US`。缺失、无效或无支持语言时使用中文。HTTP 鉴权、校验、SSE 提示与 Excel 表头遵循该规则。业务错误码、reason、details、状态、时间和排序不随语言改变。

```json
{
  "code": "00000",
  "message": "success",
  "data": null,
  "timestamp": "2026-11-19T12:00:00+08:00"
}
```

成功 data 的结构见各接口和下方 schema；无返回值时为 null。失败 data 也为 null，message 可能被具体校验描述覆盖。timestamp 是响应生成时间，不是业务完成时间。分页 data 为 `{items: [...], total: 0, page: 1, pageSize: 20, totalPages: 0}`。

应用的统一异常处理及 Security 鉴权/无权限处理通常仍返回 **HTTP 200 + 非 00000 的 code**，因此客户端必须检查 code。JSON 格式/类型错误通常 A0402，Bean Validation 失败 A0400。MissingServletRequestParameterException 当前映射 A0402，不能仅因错误枚举存在 A0401 就假定所有缺参都返回 A0401。

HTTP 非 2xx、网络错误、反向代理失败和 CORS 拒绝属于独立传输失败，不能假定一定包含 Result JSON。当前统一 CORS 仅接受 http://localhost 的任意端口，生产同域代理无需跨域。

导出成功为 `application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`，Content-Disposition 为 attachment，文件名 `reservations-YYYY-MM-DD.xlsx` / `reservations-admin-YYYY-MM-DD.xlsx`，没有 Result 包装。超过 5000 行返回 A0420 JSON；即使以 blob 请求也必须检查 Content-Type 并解析错误。用户表含完成时间等 15 列，管理员表另加学号和姓名共 17 列；“时长”列仍为原预订起止差值，实际使用/额度应结合 completedAt。

结构化错误字段按场景出现。预约时长 B0202 的 `reason` 为
`RESERVATION_TOO_SHORT`、`RESERVATION_TOO_LONG` 或 `RENEWAL_CHAIN_TOO_LONG`，
对应 `details.minMinutes` 或 `details.maxMinutes`（整数分钟）。重复待审 A0400
返回 `CHANGE_REQUEST_ALREADY_PENDING`，省略 details。例如（省略 timestamp）：

```json
{"code":"B0202","message":"预约时长不得少于 30 分钟","data":null,"reason":"RESERVATION_TOO_SHORT","details":{"minMinutes":30}}
```

Bean Validation 错误增加 `fieldErrors`，每项包含 `field`、`reason`、`message`，
长度错误另带 `details.minLength/maxLength`。字段原因包括 REQUIRED、INVALID_FORMAT、
SIZE_OUT_OF_RANGE 和 INVALID_VALUE。旧客户端可继续展示顶层 message。


## 查询参数与时间格式

| 简写 | 参数与约束 |
| --- | --- |
| P | page: integer，默认 1 且 >=1；pageSize: integer，默认 20，范围 1–100；越界 A0400 |
| R | status: ReservationStatus；dateFrom/dateTo: YYYY-MM-DD，分别包含起止日期；不提供时不限制该边界 |
| SeatQuery | libraryId: UUID，floor: short，area: SeatArea，hasComputer/hasPower/hasWindow: boolean；availableOnly: boolean 默认 true；date: YYYY-MM-DD，startTime/endTime: HH:mm；P |
| AuditQuery | adminId: UUID；targetType/targetId: string；dateFrom/dateTo: YYYY-MM-DD 或带偏移 ISO 日期时间；targetType 转小写后精确匹配 |
| AnalyticsQuery | 必填 dateFrom/dateTo: YYYY-MM-DD，包含两端，共 1–366 天；可选 libraryId: UUID、floor: integer（-32768–32767）、area: QUIET/DISCUSSION/COMPUTER、includeHours: boolean（在线默认 false，离线忽略）；无分页 |

SeatQuery 的 date/startTime/endTime 须全有或全无，且开始早于结束，否则 A0400。匿名座位列表始终仅包含状态 AVAILABLE；availableOnly=false 允许显示时段已占用座位，不能显示停用座位。提供时段时 availableForPeriod 是占用判断，未提供时为 null；它不表示账号资格、额度、开放时间等全部预约条件已满足。座位详情不计算指定时段可用性。

业务使用 Asia/Shanghai。日期为 YYYY-MM-DD；JSON LocalTime 推荐 HH:mm，也可反序列化 HH:mm:ss，但预约、续约、候补必须整分钟。响应 LocalTime 按 ISO 时间解析，不假定永远只有五个字符。动作时间为带偏移 ISO 字符串（可含小数秒）；按偏移转换，不硬编码所有返回值均为 +08:00。

AuditQuery 纯日期 dateFrom 转上海当日 00:00，dateTo 转该日最后时刻；带偏移时间直接解析，边界均包含。服务未统一拒绝反向日期范围，此类查询通常无结果，客户端宜预先校验。

## 路由清单

各请求/响应类型的全部字段见[请求结构](#请求结构)和[响应结构](#响应结构)。复杂动作的时间窗口、状态、锁与额度见[业务规则](business-rules.md)。

### 认证

来源：[AuthController](../../backend/src/main/java/com/libseat/controller/AuthController.java)。

| 方法 | 路径 | 权限 | 输入 | 成功 data | 行为 / 主要失败 |
| --- | --- | --- | --- | --- | --- |
| POST | `/auth/register` | 匿名 | RegisterRequest | `null` | 注册 STUDENT/INACTIVE 并发送激活邮件；A0500/A0501 |
| POST | `/auth/activate` | 匿名 | ActivateRequest | `null` | 消费激活令牌；锁定 A0601，过期 A0201，失效 A0202 |
| POST | `/auth/login` | 匿名 | LoginRequest | `TokenPairResponse` | 登录；A0600/A0601/A0603；失败计数和临时锁定见业务规则 |
| POST | `/auth/logout` | 登录 | 无请求体 | `null` | 无状态退出，仅客户端丢弃令牌，不撤销 JWT |
| POST | `/auth/refresh` | 匿名 | RefreshTokenRequest | `TokenPairResponse` | 请求体携带 refresh token；无效/过期 A0202，账号限制 A0601/A0603 |
| POST | `/auth/password/reset-request` | 匿名 | ForgotPasswordRequest | `null` | 存在邮箱则发邮件，不存在也返回成功 |
| POST | `/auth/password/reset` | 匿名 | ResetPasswordRequest | `null` | 一次性消费重置令牌；A0201/A0202，不解除账号限制 |
| POST | `/auth/email/confirm` | 匿名 | ActivateRequest | `null` | 确认目标邮箱，须匹配最新 pendingEmail；A0201/A0202/A0501 |

### 本人资料与申请

来源：[UserController](../../backend/src/main/java/com/libseat/controller/UserController.java)。

| 方法 | 路径 | 权限 | 输入 | 成功 data | 行为 / 主要失败 |
| --- | --- | --- | --- | --- | --- |
| GET | `/users/me` | 登录 | 无查询参数 | `UserProfileResponse` | 读取本人资料 |
| PATCH | `/users/me` | 登录 | UpdateProfileRequest | `UserProfileResponse` | 邮箱先确认再生效；新密码须验证旧密码；A0501/A0600 |
| POST | `/users/me/change-requests` | 登录 | ChangeFieldRequest | `ChangeRequestResponse` | userNo/realName/department 申请；待审重复或字段内容不合法 A0400，未知字段 A0402 |
| GET | `/users/me/change-requests` | 登录 | P | `PageResult<ChangeRequestResponse>` | 本人申请，createdAt 降序 |

### 图书馆与座位

来源：[SeatController](../../backend/src/main/java/com/libseat/controller/SeatController.java)、[LibraryController](../../backend/src/main/java/com/libseat/controller/LibraryController.java)。

| 方法 | 路径 | 权限 | 输入 | 成功 data | 行为 / 主要失败 |
| --- | --- | --- | --- | --- | --- |
| GET | `/libraries` | 匿名 | 无查询参数 | `List<LibraryResponse>` | 全部馆，不分页；未承诺排序 |
| GET | `/libraries/{id}` | 匿名 | 路径 id | `LibraryResponse` | 指定馆；A0410 |
| GET | `/seats` | 匿名 | SeatQuery | `PageResult<SeatResponse>` | 只列 AVAILABLE，默认过滤占用；日期时段须全有或全无；A0400 |
| GET | `/seats/{seatId}` | 匿名 | 路径 seatId | `SeatResponse` | 可读取停用座位的详情；不返回二维码；A0410 |
| POST | `/seats` | ADMIN | CreateSeatRequest | `SeatResponse` | 新建 AVAILABLE 并生成二维码；A0410/A0503 |
| PUT | `/seats/{seatId}` | ADMIN | 路径 seatId；UpdateSeatRequest | `SeatResponse` | 按非 null 字段局部更新，不能换馆；A0410/A0503 |
| DELETE | `/seats/{seatId}` | ADMIN | 路径 seatId | `null` | 无预约/候补历史才删除，否则 A0400；不存在 A0410 |

### 本人预约

来源：[ReservationController](../../backend/src/main/java/com/libseat/controller/ReservationController.java)。

| 方法 | 路径 | 权限 | 输入 | 成功 data | 行为 / 主要失败 |
| --- | --- | --- | --- | --- | --- |
| GET | `/reservations` | 登录 | R + P | `PageResult<ReservationResponse>` | 仅本人，createdAt 降序 |
| GET | `/reservations/export` | 登录 | R | `XLSX` | 本人预约导出，不分页；超过 5000 条 A0420 |
| GET | `/reservations/{reservationId}` | 登录 | 路径 reservationId | `ReservationResponse` | 本人详情；不存在 A0410，他人 A0301 |
| POST | `/reservations` | 登录 | CreateReservationRequest | `ReservationResponse` | 时段、账号、额度和占用校验；A0400/A0402/A0602/B0100/B0200/B0201/B0202/B0203/B0210 |
| DELETE | `/reservations/{reservationId}` | 登录 | 路径 reservationId；可选 CancelReservationRequest | `null` | ACTIVE 且至少提前 30 分钟；B0300/B0301；可不带请求体 |
| POST | `/reservations/{reservationId}/checkin` | 登录 | 路径 reservationId；CheckInRequest | `null` | 二维码和签到窗口校验；A0400/B0400；重复签到不幂等 |
| POST | `/reservations/{reservationId}/checkout` | 登录 | 路径 reservationId；无请求体 | `ReservationResponse` | 完成当前已签到段并释放剩余链；COMPLETED 幂等；B0700 |
| POST | `/reservations/{reservationId}/renew` | 登录 | 路径 reservationId；RenewRequest | `ReservationResponse` | 返回新续约子段；B0500/B0501，另有普通分配与连续时长校验 |

### 本人候补

来源：[WaitlistController](../../backend/src/main/java/com/libseat/controller/WaitlistController.java)。

| 方法 | 路径 | 权限 | 输入 | 成功 data | 行为 / 主要失败 |
| --- | --- | --- | --- | --- | --- |
| POST | `/waitlists` | 登录 | JoinWaitlistRequest | `WaitlistResponse` | 加入 WAITING，校验分配规则；B0600，当前不要求座位已被占用 |
| GET | `/waitlists` | 登录 | 可选 status: WaitlistStatus；P | `PageResult<WaitlistResponse>` | 本人候补，createdAt 降序 |
| POST | `/waitlists/{waitlistId}/convert` | 登录 | 路径 waitlistId；无请求体 | `ReservationResponse` | NOTIFIED 且未过期，原子创建预约；失效 A0400，另有普通创建失败 |
| DELETE | `/waitlists/{id}` | 登录 | 路径 id | `null` | WAITING/NOTIFIED 改为 EXPIRED；NOTIFIED 立即递补；B0601 |

### 本人通知

来源：[NotificationController](../../backend/src/main/java/com/libseat/controller/NotificationController.java)。

| 方法 | 路径 | 权限 | 输入 | 成功 data | 行为 / 主要失败 |
| --- | --- | --- | --- | --- | --- |
| GET | `/notifications` | 登录 | 可选 isRead: boolean；P | `PageResult<NotificationResponse>` | 本人通知，createdAt 降序 |
| GET | `/notifications/unread-count` | 登录 | 无查询参数 | `{count: long}` | 本人未读数量 |
| PATCH | `/notifications/{id}/read` | 登录 | 路径 id；无请求体 | `null` | 标记已读，重复调用保留原 readAt；A0410/A0301 |
| PATCH | `/notifications/read-all` | 登录 | 无请求体 | `null` | 本人全部未读标记为已读 |
| DELETE | `/notifications/{id}` | 登录 | 路径 id | `null` | 删除本人通知；A0410/A0301，重复删除 A0410 |

### 管理员

来源：[AdminController](../../backend/src/main/java/com/libseat/controller/AdminController.java)。

| 方法 | 路径 | 权限 | 输入 | 成功 data | 行为 / 主要失败 |
| --- | --- | --- | --- | --- | --- |
| GET | `/admin/seats` | ADMIN | 可选 libraryId: UUID、status: SeatStatus；P | `PageResult<SeatResponse>` | 管理列表包含停用；floor/seatNo 升序，不计算指定时段可用性 |
| GET | `/admin/seats/{id}/qr-token` | ADMIN | 路径 id | `{qrToken: string}` | 读取签到令牌；A0410，不提供刷新/轮换接口 |
| GET | `/admin/libraries/{id}/system-rules` | ADMIN | 路径 id | `SystemRulesResponse` | 返回该馆有效规则，可回退全局；A0410 |
| PUT | `/admin/libraries/{id}/system-rules` | ADMIN | 路径 id；UpdateSystemRulesRequest | `SystemRulesResponse` | 整组创建/替换馆级覆盖；A0410/A0400，写审计 |
| DELETE | `/admin/libraries/{id}/system-rules` | ADMIN | 路径 id | `null` | 删除覆盖恢复全局；无覆盖 A0410，写审计 |
| GET | `/admin/users` | ADMIN | 可选 keyword: string、role: UserRole、status: UserStatus；P | `PageResult<AdminUserResponse>` | keyword 匹配 userNo/realName，忽略大小写，去首尾空格；createdAt 降序 |
| GET | `/admin/users/{userId}` | ADMIN | 路径 userId | `AdminUserResponse` | 读取用户；A0410 |
| PATCH | `/admin/users/{userId}` | ADMIN | 路径 userId；UpdateUserRequest | `AdminUserResponse` | 非 null 字段更新；ACTIVE 清除临时限制；A0410，写审计 |
| GET | `/admin/reservations` | ADMIN | R + P | `PageResult<AdminReservationResponse>` | 全部用户，createdAt 降序；列表没有 userId 筛选参数 |
| GET | `/admin/reservations/export` | ADMIN | R；可选 userId: UUID | `XLSX` | 全部或指定用户预约；超过 5000 条 A0420 |
| GET | `/admin/reservations/{reservationId}` | ADMIN | 路径 reservationId | `AdminReservationResponse` | 任意用户预约详情；A0410 |
| DELETE | `/admin/reservations/{reservationId}` | ADMIN | 路径 reservationId；无请求体 | `null` | 仅 ACTIVE，可绕过提前 30 分钟；B0300/A0410，写通知与审计 |
| GET | `/admin/change-requests` | ADMIN | P | `PageResult<AdminChangeRequestResponse>` | 仅待审 PENDING，createdAt 降序，无其他状态筛选 |
| PATCH | `/admin/change-requests/{requestId}` | ADMIN | 路径 requestId；HandleChangeRequestRequest | `AdminChangeRequestResponse` | 批准/拒绝，已处理 A0400；A0410/A0500；写审计 |
| GET | `/admin/system-rules` | ADMIN | 无查询参数 | `SystemRulesResponse` | 全局规则；未配置 A0410 |
| PUT | `/admin/system-rules` | ADMIN | UpdateSystemRulesRequest | `SystemRulesResponse` | 整组更新全局规则；不合理 A0400，写审计 |
| GET | `/admin/libraries` | ADMIN | 无查询参数 | `List<LibraryResponse>` | 全部馆，不分页；与公开列表相同服务 |
| GET | `/admin/libraries/{id}` | ADMIN | 路径 id | `LibraryResponse` | 馆详情；A0410 |
| POST | `/admin/libraries` | ADMIN | CreateLibraryRequest | `LibraryResponse` | 馆名已存在 A0502 |
| PUT | `/admin/libraries/{id}` | ADMIN | 路径 id；UpdateLibraryRequest | `LibraryResponse` | 非 null 字段更新；A0410/A0502 |
| DELETE | `/admin/libraries/{id}` | ADMIN | 路径 id | `null` | 仍有座位或馆级规则 A0400；不存在 A0410 |
| GET | `/admin/audit-logs` | ADMIN | AuditQuery + P | `PageResult<AuditLogResponse>` | 按筛选精确匹配，createdAt 降序；日期格式错误 A0402 |

### 管理员运营分析

来源：[AnalyticsController](../../backend/src/main/java/com/libseat/controller/AnalyticsController.java)、[统一入口 AnalyticsFacade](../../backend/src/main/java/com/libseat/analytics/AnalyticsFacade.java)、[在线类型](../../backend/src/main/java/com/libseat/analytics/online/OnlineAnalytics.java)和[前端分析类型](../../frontend/src/api/admin/analytics.ts)。启动配置选择 online/offline，响应按模式区分；客户端不可指定来源。

| 方法 | 路径 | 权限 | 输入 | 成功 data | 行为 / 主要失败 |
| --- | --- | --- | --- | --- | --- |
| GET | `/admin/analytics/filters` | ADMIN | 无查询参数 | `AnalyticsFilters` | online 查询当前业务馆和座位位置；offline 查询数仓维度/DWS；关闭或不可用 C0002 |
| GET | `/admin/analytics/dashboard` | ADMIN | AnalyticsQuery | online: `OnlineDashboard`；offline: `AnalyticsDashboard` | 同一只读快照；范围/楼层/区域错误 A0400，日期/UUID 类型或缺参 A0402，无此馆 A0410，不可用 C0002 |
| GET | `/admin/analytics/waitlist-process` | ADMIN | 日期、馆、楼层、区域同 AnalyticsQuery | WaitlistProcess | 仅 online；offline C0002 / ANALYTICS_ONLINE_ONLY；历史过程未知明确披露 |
| GET | `/admin/analytics/reservation-records` | ADMIN | 日期/馆/楼层/区域、cohort、page/pageSize | OnlineRecords | 仅 online；根预约分页，不含用户身份 |
| GET | `/admin/analytics/waitlist-records` | ADMIN | 日期/位置、cohort、state、reason、conversionSource、page/pageSize | OnlineRecords | 仅 online；按过程群体筛选，历史不完整明确标注 |
| GET | `/admin/analytics/waitlist-records/{id}/events` | ADMIN | 候补编号、page/pageSize | OnlineEvents | 仅 online；实际事件分页；不存在 A0410 |
| GET | `/admin/analytics/comparison` | ADMIN | 日期和筛选同上，另有 previousFrom/previousTo、metric、groupBy、direction、granularity、compare、excludeSmallSamples | online: `OnlineComparison`；offline: 既有 AI 比较结构 | 两期等长；省略前期时使用紧接当前区间之前的等长周期；同一快照计算 |

沿用 ADMIN 权限和 Result 包装；未登录 A0100、令牌过期 A0201、普通用户 A0301。后端默认关闭分析功能，返回 C0002“运营分析尚未启用”；连接或读取失败返回 C0002“分析服务暂时不可用，业务功能仍可使用”，不自动切换到另一来源。在线 C0002 另含稳定 reason：ANALYTICS_DISABLED / UNAVAILABLE / BUSY / TIMEOUT / DATA_INVALID / NUMERIC_OVERFLOW（均带 ANALYTICS_ 前缀），严重质量错误的 details 仅含原因码及数量。启用配置见[配置参考](configuration.md#分析连接与数据平台配置)。

### AI 基础聊天

来源为 AiController 和 KnowledgeController，均要求登录；管理员只访问自己的会话。AI1 沿用六个聊天接口，AI2 增加来源读取及知识证据事件，AI3 增加操作事件与下节四个接口。启用与容量见 [AI 助手使用说明](../guides/ai-assistant.md)。

| 方法 | 路径 | 输入 | 成功 data 或事件 |
| --- | --- | --- | --- |
| GET | `/ai/status` | 无 | `{enabled: boolean}`；关闭时仍可读取 |
| POST | `/ai/conversations` | 无 | `AiConversation` |
| GET | `/ai/conversations/{id}` | UUID 路径 | 本人 `AiConversation` |
| DELETE | `/ai/conversations/{id}` | UUID 路径 | null，取消该会话生成并删除 |
| POST | `/ai/conversations/{id}/messages` | `{message: string}`，非空白且长度最多 2000 | `text/event-stream` |
| POST | `/ai/conversations/{id}/cancel` | `{requestId: UUID}`，必填 | null，只取消对应当前生成；已结束或旧请求幂等忽略 |
| GET | `/ai/knowledge/sources/{source}/sections/{section}` | 来源与章节编号，必填 query `version` | `{sourceId, sectionId, title, heading, version, body}`；按当前角色和活动内容版本校验 |

`AiConversation` 为 `{id: UUID, expiresAt: ISO instant, messages: [{role: "user"|"assistant", content: string, results: AiQueryResult[], knowledge: KnowledgeEvidence|null}], generating: boolean, actions: AiActionView[]}`。actions 为该会话最近10条操作，按时间升序。没有业务查询结果时 results 为空数组；前端兼容旧响应缺少这些新增字段。知识访问范围因角色变更而变化时，旧会话失效返回 A0410，当前生成被取消，待确认项关闭。

| SSE 事件 | JSON data | 语义 |
| --- | --- | --- |
| `start` | `{requestId: UUID, conversationId: UUID}` | 接受生成，供停止操作关联 |
| `delta` | `{text: string}` | 增量文本，按顺序拼接 |
| `tool_result` | `AiQueryResult` | 服务端实际执行工具后的查询快照，可先于文字到达；成功回答后与历史一起保存 |
| `knowledge_sources` | `KnowledgeEvidence` | 本轮知识检索证据或不可用状态，成功回答后与历史一起保存 |
| `action_proposed` | `AiActionView` | 已持久化的操作卡；不代表业务执行成功，独立于本轮 done/error；重复事件按 id 合并 |
| `done` | `{inputTokens: integer, outputTokens: integer, usageKnown: boolean}` | 完整成功并保存历史；用量未知时计数为 0 且 usageKnown=false |
| `error` | `{code: "C0002", message: string, reason?: string}` | 超时、生成失败或空回答；reason 分别为 AI_RESPONSE_TIMEOUT、AI_GENERATION_FAILED、AI_EMPTY_RESPONSE；不会再发送 done |

AI聊天、运营聊天和周报共享的并发准入被拒绝时，仍返回C0002和原本地化提示，新增稳定reason：`AI_OWNER_BUSY`（该用户已有生成任务）或`AI_CONCURRENCY_LIMIT`（全局生成名额已满）。两者同时成立时按同用户占用分类；不包含其他用户或任务标识。该拒绝发生在流开始前时为普通JSON错误，预算、超时和手动重试规则不变，不会自动重试。

`KnowledgeEvidence` 为 `{status: "available"|"empty"|"unavailable", indexVersion: string|null, sources: [{number, sourceId, sectionId, title, heading, version, excerpt, url, score}]}`。sources 最多5章，由服务端按本轮语言和角色过滤后检索，不由模型提供。url 是站内阅读地址 `/ai/knowledge/{sourceId}/{sectionId}?version=...`；前端根据经过编码的来源标识重新构造站内链接，不执行任意 URL。英文来源 ID 带 `en-` 前缀，与中文保留相同的章节 ID。阅读链接使用来源自己的版本和内容，界面切换不改变旧链接；读取过期、删除或无权访问的来源统一返回 A0410；库故障为 C0002。知识事件不消耗业务工具调用预算，但检索时间计入回答总期限。

`AiQueryResult` 为 `{id: UUID, type: string, query: object, queriedAt: OffsetDateTime, data: object}`，不由模型生成。type 为 listLibraries、searchAvailableSeats、getEffectiveRules、listMyReservations、getMyReservation 或 listMyWaitlists。列表 data 沿用 PageResult，座位仅保留编号、馆、楼层、区域、设施和时段可用性；预约与候补复用用户端 DTO。规则 data 含 requestedLibraryId/name、source（GLOBAL/LIBRARY）、rules（SystemRulesResponse）及业务服务统一定义的 cancelBeforeMinutes、renewBeforeMinutes。query 为实际工具入参，未填项为 null，默认页码见 data.page。

每次回答最多 6 轮模型调用、8 次工具执行（含准备操作）；结果页大小固定为馆 20、座位 5、预约/候补 10，页码范围 1–1000。业务工具通过服务端用户上下文执行，不另提供公共工具 HTTP 接口。参数与归属校验失败不产生 tool_result，模型可根据业务提示追问；系统异常经 SSE 统一脱敏。失败或取消的本轮文字和查询快照不保存，页面标记为未完成；完整操作卡仍存数据库并可独立确认。

进入 SSE 前的鉴权、参数、会话和容量错误仍是 HTTP 200 Result JSON；客户端先判断 Content-Type。聊天关闭时，聊天接口除 status 外返回 C0002；来源读取单独受知识功能开关控制。无效输入 A0400、UUID 格式错误 A0402。流关闭不代表成功，必须收到 done；断流不自动重发消息。生成总超时默认 60 秒，仅 AI 路径已经认证请求的 ASYNC 继续派发放行，首次请求仍须 JWT。

### AI 确认操作

来源：[AiActionController](../../backend/src/main/java/com/libseat/ai/action/AiActionController.java)。以下路径均要求登录；用户及管理员只操作本人记录。准备和确认要求 AI 已启用，关闭时返回 C0002；读取回执和关闭待确认项不要求模型在线。

| 方法 | 路径 | 输入 | 成功 data |
| --- | --- | --- | --- |
| POST | `/ai/conversations/{conversation}/actions` | `{type: "CREATE"|"CANCEL", sourceResultId: UUID, targetId: UUID}` | `AiActionView`，仅准备方案，无预约写入 |
| GET | `/ai/actions/{id}` | 操作 UUID | 本人 `AiActionView`，可独立于内存会话读取 |
| POST | `/ai/actions/{id}/confirm` | 不带请求体或 `{}`，不能携带任何业务字段 | `AiActionView`，业务重校验后执行或返回已有终态 |
| DELETE | `/ai/actions/{id}` | 不带请求体 | `AiActionView`，只关闭 PENDING，不取消已创建预约 |

准备接口要求当前会话未生成中，sourceResultId 必须来自该会话保存的成功查询；CREATE 的 targetId 必须是对应 searchAvailableSeats 返回的座位，CANCEL 必须是 listMyReservations/getMyReservation 返回的本人预约。日期时段由可信查询推导。模型的两个准备工具也使用相同来源成员校验，每轮最多准备一项，不向模型暴露确认工具。无效来源、目标或确认体附加字段为 A0400；跨用户读取、确认或关闭与不存在统一为 A0410。

`AiActionView` 为 `{id: UUID, conversationId: UUID, type: "CREATE"|"CANCEL", status, target, createdAt, expiresAt, completedAt, result: ReservationResponse|null, error: {code, message, reason?, details?}|null}`。三个时间为 ISO instant，completedAt 未完成时为 null。target 为 `{seat: {id, libraryId, libraryName, seatNo, floor, area, hasPower, hasComputer, hasWindow}, reservationId: UUID|null, date, startTime, endTime}`；CREATE 的 reservationId 为 null，执行成功后的预约编号在 result.id。

| status | 含义 |
| --- | --- |
| PENDING | 等待用户点击；创建后5分钟到期，不锁座 |
| SUCCEEDED | 本次业务操作已提交；result 是原始回执，重复确认复用；当前预约状态应另行查询 |
| FAILED | 业务校验拒绝，error 包含原业务码和说明；源异常有结构化原因时附带 reason/details，旧回执可能无此字段；不允许修改此操作参数重试 |
| EXPIRED | 到期后不能再执行，须重新查询并生成 |
| CANCELLED | 主动关闭、被新方案替换、对话关闭或角色访问范围变化；不表示业务预约已取消 |

已知操作状态（包括 FAILED/EXPIRED/CANCELLED）返回 **Result.code=00000 + AiActionView**，必须检查 data.status；只有 SUCCEEDED 表示写入成功。身份、无效参数等接口错误仍按常规 Result 错误返回。系统异常可能返回服务器/传输错误，业务事务回滚，不能据此推断执行成功；按同一 id GET 状态或重试确认，不自动创建新操作。

确认不依赖模型或原聊天存活，按数据库锁串行执行，预约/通知和成功回执同事务提交。每用户每会话最多一个 PENDING；相同目标重复准备复用原 id 与有效期，不同目标替换旧项。停止模型不关闭已完整生成的卡片；显式删除会话会关闭该会话待确认项。详细流程和升级见 [AI3 使用说明](../guides/ai-actions.md)。

### AI 管理员运营助手

来源：[AiAnalyticsController](../../backend/src/main/java/com/libseat/ai/analytics/AiAnalyticsController.java)。所有路由要求当前数据库角色为 ADMIN，匿名 A0100、普通用户 A0301；同角色其他用户、跨用途会话与不存在的会话均 A0410。

| 方法 | 路径 | 输入 | 成功 data 或事件 |
| --- | --- | --- | --- |
| GET | `/admin/ai/status` | 无 | `{enabled: boolean, analyticsEnabled: boolean, analyticsMode: "online"|"offline"}`，只报告配置，不证明连接健康 |
| POST | `/admin/ai/conversations` | 无 | `AiConversation`，绑定 ANALYTICS 用途，actions 为空 |
| GET | `/admin/ai/conversations/{id}` | UUID | 本人运营会话，包含成功文字、运营工具快照和知识来源 |
| DELETE | `/admin/ai/conversations/{id}` | UUID | null，删除会话并停止生成 |
| POST | `/admin/ai/conversations/{id}/messages` | `{message: string}`，非空白、最多2000字符 | SSE，沿用 start/delta/tool_result/knowledge_sources/done/error |
| POST | `/admin/ai/conversations/{id}/cancel` | `{requestId: UUID}` | null，仅停止对应当前生成 |

除 status 外沿用 AI 开关及会话预算。分析关闭仍可建立会话或解释口径，但数据工具返回 C0002；页面根据 analyticsEnabled 禁用发送。分析故障不返回伪造空数据，也不自动切换来源。运营入口与原 `/ai/conversations` 不交叉访问，不注册个人查询或预约准备工具。

运营 `tool_result` 沿用 `{id, type, query, queriedAt, data}`；type 为 getAnalyticsFilters/queryMetrics/comparePeriods，以及 offline 的 getPublicationStatus 或 online 的 getAnalyticsStatus/getWaitlistProcess/queryTrends；在线外层 queriedAt 与 metadata.queriedAt 为同一完成时刻。完整数据直接展示并随成功历史保存。模型的工具响应及后续历史副本去除每日序列和批次明细；queryTrends 保留服务端趋势事实，长并列集合传前十项、总数与截断标记。运营文本先缓冲，取得工具结果时由后端按事实生成最终 delta 和历史文字；无结果的追问或知识解释使用模型文本。

| 工具参数 | 字段 |
| --- | --- |
| getAnalyticsFilters | 可选 name、page（1–1000，默认1）；固定每页20馆 |
| queryMetrics | 可选 dateFrom/dateTo、libraryId、floor、area、metric、groupBy、direction |
| comparePeriods | 同上，另加可选 previousFrom/previousTo；两期须等长 |
| getPublicationStatus | 仅 offline 注册，可选 dateFrom/dateTo |
| getWaitlistProcess | 仅 online 注册，日期及筛选同 queryMetrics；返回覆盖、完整终结原因、通知后转化（含普通预约匹配来源）、待判定、平均等待分钟及样本量 |
| queryTrends | 仅 online 注册，可选 dateFrom/dateTo、libraryId、floor、area、metric；日期默认与 queryMetrics 相同，返回 trend-v1 每日趋势事实 |
| getAnalyticsStatus | 仅 online 注册，无参数，返回 `{kind:"STATUS", mode:"online", enabled, available, reason}`；不含指标或发布批次 |

日期两端同时省略时默认上海最近七个完整自然日；只给一端 A0400，每期1–366天。前期两端省略时取上一等长周期。floor 为 short 范围整数，area 为 QUIET/DISCUSSION/COMPUTER。metric 为 ROOT_RESERVATIONS（默认）/CHECKIN_RATE/NO_SHOW_RATE/USAGE_MINUTES/WAITLIST_CONVERSION_RATE；online 还支持 CHECKED_IN_USERS/USAGE_MINUTES_PER_CHECKED_IN_USER/ROOT_CANCELLATION_RATE，groupBy 为 TOTAL（默认）/LIBRARY，direction 为 DESC（默认）/ASC。工具拒绝额外参数与未知枚举；库中不存在的 libraryId 为 A0410。身份由服务端传入，不属于工具参数。

queryMetrics/comparePeriods 的 data 包含 kind（METRICS/COMPARISON）、metric、groupBy、direction、filter（libraryId/libraryName/floor/area）、current、previous、comparable、comparisonReason、change、ranking、excludedLibraries、totalLibraries。getPublicationStatus 的 data 为 `{kind: "PUBLICATION", current}`。getAnalyticsFilters 返回 `{items: [{id,name}], total, page, pageSize, locations: [{libraryId,floor,area}]}`。

以下周期字段及缺失发布规则只适用于 offline；online 使用下文 OnlinePeriod/Metadata，不含发布字段。每期 current/previous 包含 dateFrom/dateTo、publishedDays/publishedDates、missingDates、coverage（COMPLETE/PARTIAL/NONE）、quality（PASS/WARN/null）、asOfFrom/asOfTo 及 partitions。partitions 沿用分析接口的业务日期、模型/输入批次、截点与发布时间。指标查询另带 summary（复用 Metrics 或 null）和所选指标的 daily（businessDate、published、value、numerator、denominator）。previous 在非比较时为 null。

change 为 `{delta, percentagePoints, relativeChange, reason}`，均为后端计算。change 可选 reasonCode 为 ZERO_DENOMINATOR 或 ZERO_BASELINE，分别表示比例不可判定及无法计算相对变化。可计算时省略，历史数据也可能无此字段。比例的 percentagePoints 是百分点值，relativeChange 为小数比例；分母零则变化字段为空，前期零则仅相对变化为空。任一期未完整发布时 change=null、ranking=[]、comparable=false，已发布汇总仍保留。排名行含 rank、libraryId/libraryName、value、numerator/denominator、previousValue、change；最多10行，并列采用竞赛名次，按馆名/ID稳定排序，当前比例分母零不参与排名。空值与发布边界见 [AI4 指南](../guides/ai-analytics.md)。

### TrendResult（第六阶段）

queryTrends 的 data 包含 kind=`TREND`、trendVersion=`trend-v1`、metadata、filter、metric、完整 period，以及顶层 dateFrom/dateTo/periodStatus/dataStatus/quality/smallSampleThreshold、validSampleCount、excludedDates、reasonCodes、facts。进行中日不参加事实计算，excludedDates 明示；NO_BUSINESS_RECORDS / NO_VALID_SAMPLES / IN_PROGRESS_POINTS_EXCLUDED 是明确原因，不能解释为零。

每条 fact 为 `{id,type,value,dates,spans,samples,text}`。type 为 MAXIMUM/MINIMUM/MAX_RISE/MAX_FALL/LONGEST_RISE/LONGEST_FALL；极值 value 为原指标值（比例为小数），MAX_RISE/MAX_FALL 的 value 在比例指标中为百分点差、其他为数值差，LONGEST_* 的 value 为连续天数。text 为服务端本地化事实；dates 保留所有极值日期，spans 保留所有并列区间，samples 保留对应日样本。Observation 为 `{date,value,numerator,denominator,smallSample}`，人均指标 denominator 为签到人数、numerator 为空。Span 为 `{start,end,pointCount,delta,percentagePoints,relativeChange,reasonCode}`，rate 的 percentagePoints 为百分点，其他指标为 null；零基数 relativeChange=null / ZERO_BASELINE。连续段至少三天，持平/null/日期缺口中断；无符合事实时不伪造升降。完整数据在 SSE/卡片/成功历史，模型副本移除 period，dates/spans/samples 超十项时增加相应 `Total`/`Truncated` 字段并截为十项。同轮多个数值结果由服务端逐个注明 resultID、scope、metric、asOf/factID；完全重复去重，不同截止保留，重叠范围不相加。

## 请求结构

表中“必填”指字段值必须存在且非 null；NotBlank 还要求至少一个非空白字符。可选字段传 null 通常不修改当前值；字符串空串与 null 不等价。除规则 PUT 外，现有更新 DTO 多采用非 null 字段局部修改，即使方法名是 PUT。

通用说明：password/newPassword 为密码明文输入，仅经 TLS/可信本地环境传输；email 校验邮箱格式；phone 只限制长度，没有手机号正则。坐标为 JSON number，数据库精度见[数据库参考](database.md)。

### RegisterRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/auth/RegisterRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `userNo` | String | 是 | 非空白；长度 max=20 |
| `realName` | String | 是 | 非空白；长度 max=50 |
| `password` | String | 是 | 非空白；长度 min=8, max=100；含字母和数字 |
| `email` | String | 是 | 非空白；长度 max=100；邮箱格式 |
| `phone` | String | 否 | 长度 max=20 |
| `department` | String | 否 | 长度 max=100 |

### ActivateRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/auth/ActivateRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `token` | String | 是 | 非空白 |

### LoginRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/auth/LoginRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `userNo` | String | 是 | 非空白 |
| `password` | String | 是 | 非空白 |

### RefreshTokenRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/auth/RefreshTokenRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `refreshToken` | String | 是 | 非空白 |

### ForgotPasswordRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/auth/ForgotPasswordRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `email` | String | 是 | 非空白；邮箱格式 |

### ResetPasswordRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/auth/ResetPasswordRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `token` | String | 是 | 非空白 |
| `newPassword` | String | 是 | 非空白；长度 min=8, max=100；含字母和数字 |

### UpdateProfileRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/user/UpdateProfileRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `email` | String | 否 | 长度 max=100；邮箱格式 |
| `phone` | String | 否 | 长度 max=20 |
| `preferredLocale` | String | 否 | 仅 `zh-CN` 或 `en-US`；省略或 null 不修改 |
| `oldPassword` | String | 否 | — |
| `newPassword` | String | 否 | 长度 min=8, max=100；含字母和数字 |

提供 newPassword 时必须同时提供正确 oldPassword；email 与当前不同则发确认邮件，返回仍是原邮箱。当前 DTO 不返回 pendingEmail。

### ChangeFieldRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/user/ChangeFieldRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `fieldName` | String | 是 | 非空白；长度 max=50 |
| `newValue` | String | 是 | 非空白；长度 max=255 |

fieldName 只接受 userNo、realName、department；服务进一步限制 newValue 非空白，最大长度分别 20、50、100。

同用户同字段仅允许一条 PENDING：提交时锁定用户后检查，数据库部分唯一索引兜底；重复返回 A0400“该字段已有待审核申请”。不同字段可以分别待审；原申请批准或拒绝后可重新提交。

### CreateReservationRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/reservation/CreateReservationRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `seatId` | UUID | 是 | — |
| `date` | LocalDate | 是 | — |
| `startTime` | LocalTime | 是 | — |
| `endTime` | LocalTime | 是 | — |

date/startTime/endTime 还受整分钟、未来、开放时间、提前天数、时长、额度与冲突限制。

### CancelReservationRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/reservation/CancelReservationRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `cancelReason` | String | 否 | 长度 max=200 |

### CheckInRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/reservation/CheckInRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `qrToken` | String | 是 | 非空白 |

### RenewRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/reservation/RenewRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `newEndTime` | LocalTime | 是 | — |

必须晚于原结束、整分钟，并满足窗口、新段最短时长和续约链总长。

### JoinWaitlistRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/waitlist/JoinWaitlistRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `seatId` | UUID | 是 | — |
| `date` | LocalDate | 是 | — |
| `startTime` | LocalTime | 是 | — |
| `endTime` | LocalTime | 是 | — |

与创建预约相同的基本时段约束；加入不预占每日额度。

### CreateSeatRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/seat/CreateSeatRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `libraryId` | UUID | 是 | — |
| `seatNo` | String | 是 | 非空白；长度 max=20 |
| `floor` | Short | 是 | — |
| `area` | SeatArea | 是 | — |
| `hasComputer` | Boolean | 否 | 缺省 false |
| `hasPower` | Boolean | 否 | 缺省 false |
| `hasWindow` | Boolean | 否 | 缺省 false |
| `posX` | BigDecimal | 否 | — |
| `posY` | BigDecimal | 否 | — |

### UpdateSeatRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/seat/UpdateSeatRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `seatNo` | String | 否 | 非 null 时不能空白；长度 max=20 |
| `floor` | Short | 否 | — |
| `area` | SeatArea | 否 | — |
| `hasComputer` | Boolean | 否 | — |
| `hasPower` | Boolean | 否 | — |
| `hasWindow` | Boolean | 否 | — |
| `status` | SeatStatus | 否 | — |
| `posX` | BigDecimal | 否 | — |
| `posY` | BigDecimal | 否 | — |

不接受 libraryId 换馆；null 不清除坐标。seatNo 省略或 null 表示不修改；非 null 的空串、空格、制表符、换行等由服务按 String.isBlank() 拒绝，返回 A0400；有效值原样保存，不自动裁剪。

### CreateLibraryRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/library/CreateLibraryRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `name` | String | 是 | 非空白；长度 max=100 |
| `address` | String | 否 | 长度 max=255 |
| `logoUrl` | String | 否 | 长度 max=500 |

### UpdateLibraryRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/library/UpdateLibraryRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `name` | String | 否 | 非 null 时不能空白；长度 max=100 |
| `address` | String | 否 | 长度 max=255 |
| `logoUrl` | String | 否 | 长度 max=500 |

name 省略或 null 表示不修改；非 null 的空串或纯空白由服务拒绝，返回 A0400。其他可选字段仍可单独更新，有效名称不自动裁剪。

### UpdateUserRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/admin/UpdateUserRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `role` | UserRole | 否 | — |
| `status` | UserStatus | 否 | — |
| `newPassword` | String | 否 | 长度 min=8, max=100；含字母和数字 |
| `resetNoShowCount` | Boolean | 否 | — |

### HandleChangeRequestRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/admin/HandleChangeRequestRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `action` | ChangeRequestStatus | 是 | 仅 APPROVED/REJECTED |
| `handleNote` | String | 否 | 长度 max=255 |

### UpdateSystemRulesRequest

[字段来源](../../backend/src/main/java/com/libseat/dto/admin/UpdateSystemRulesRequest.java)

| 字段 | 类型 | 必填 | 约束 / 默认 |
| --- | --- | --- | --- |
| `openTimeStart` | LocalTime | 是 | — |
| `openTimeEnd` | LocalTime | 是 | — |
| `advanceDaysMax` | Short | 是 | >=1；<=30 |
| `singleMinMinutes` | Short | 是 | >=15 |
| `singleMaxHours` | Short | 是 | >=1；<=12 |
| `dailyMaxHours` | Short | 是 | >=1；<=24 |
| `checkinEarlyMinutes` | Short | 是 | >=0 |
| `checkinLateMinutes` | Short | 是 | >=0 |
| `noShowThreshold` | Short | 是 | >=1 |
| `suspendDays` | Short | 是 | >=1 |

十个参数全部必填。额外要求 openTimeStart < openTimeEnd、singleMinMinutes <= singleMaxHours*60、singleMaxHours <= dailyMaxHours；Short 输入不能超出 short 范围。

没有独立的“修改密码”路由；虽然源码存在 ChangePasswordRequest，实际入口为 PATCH /users/me 的 oldPassword/newPassword。

## 响应结构

Java 类型映射：UUID/String → JSON string；LocalDate → 日期字符串；LocalTime → 时间字符串；OffsetDateTime → 带偏移字符串；short/int/long/BigDecimal → number；boolean/Boolean → boolean；枚举 → 下面的枚举字符串。关联时间、原因、可选资料和坐标可能为 null，不要以类型名推断非空。

### TokenPairResponse

[字段来源](../../backend/src/main/java/com/libseat/dto/auth/TokenPairResponse.java)

| 字段 | 类型 |
| --- | --- |
| `accessToken` | String |
| `refreshToken` | String |
| `expiresIn` | long |

expiresIn 为 access token 有效秒数，默认 7200；refresh 有效期不作为单独字段返回。

### UserProfileResponse

[字段来源](../../backend/src/main/java/com/libseat/dto/user/UserProfileResponse.java)

| 字段 | 类型 |
| --- | --- |
| `id` | UUID |
| `userNo` | String |
| `realName` | String |
| `email` | String |
| `phone` | String |
| `department` | String |
| `preferredLocale` | String 或 null；null 表示账号未设置，界面跟随浏览器 |
| `role` | UserRole |
| `status` | UserStatus |
| `noShowCount` | short |
| `lastLoginAt` | OffsetDateTime |
| `createdAt` | OffsetDateTime |

### ChangeRequestResponse

[字段来源](../../backend/src/main/java/com/libseat/dto/user/ChangeRequestResponse.java)

| 字段 | 类型 |
| --- | --- |
| `id` | UUID |
| `fieldName` | String |
| `oldValue` | String / null |
| `newValue` | String |
| `status` | ChangeRequestStatus |
| `handleNote` | String |
| `createdAt` | OffsetDateTime |
| `handledAt` | OffsetDateTime |

### LibraryResponse

[字段来源](../../backend/src/main/java/com/libseat/dto/library/LibraryResponse.java)

| 字段 | 类型 |
| --- | --- |
| `id` | UUID |
| `name` | String |
| `address` | String |
| `logoUrl` | String |
| `createdAt` | OffsetDateTime |

### SeatResponse

[字段来源](../../backend/src/main/java/com/libseat/dto/seat/SeatResponse.java)

| 字段 | 类型 |
| --- | --- |
| `id` | UUID |
| `libraryId` | UUID |
| `libraryName` | String |
| `seatNo` | String |
| `floor` | short |
| `area` | SeatArea |
| `hasComputer` | boolean |
| `hasPower` | boolean |
| `hasWindow` | boolean |
| `status` | SeatStatus |
| `posX` | BigDecimal |
| `posY` | BigDecimal |
| `availableForPeriod` | Boolean |

不含 qrToken。列表带日期范围时 availableForPeriod 有值，详情或未指定时段时通常 null。

### ReservationResponse

[字段来源](../../backend/src/main/java/com/libseat/dto/reservation/ReservationResponse.java)

| 字段 | 类型 |
| --- | --- |
| `id` | UUID |
| `seatId` | UUID |
| `seatNo` | String |
| `libraryName` | String |
| `floor` | short |
| `area` | SeatArea |
| `date` | LocalDate |
| `startTime` | LocalTime |
| `endTime` | LocalTime |
| `status` | ReservationStatus |
| `checkinAt` | OffsetDateTime |
| `cancelledAt` | OffsetDateTime |
| `cancelReason` | String |
| `createdAt` | OffsetDateTime |
| `completedAt` | OffsetDateTime |
| `parentId` | UUID |
| `canCancel` | boolean |
| `canCheckin` | boolean |
| `canRenew` | boolean |
| `canCheckout` | boolean |

completedAt 为实际完成时间，原 startTime/endTime 保留；parentId 指向续约前一段；can* 为服务端当时可操作快照。

### WaitlistResponse

[字段来源](../../backend/src/main/java/com/libseat/dto/waitlist/WaitlistResponse.java)

| 字段 | 类型 |
| --- | --- |
| `id` | UUID |
| `seatId` | UUID |
| `seatNo` | String |
| `libraryName` | String |
| `floor` | Short |
| `area` | SeatArea |
| `date` | LocalDate |
| `startTime` | LocalTime |
| `endTime` | LocalTime |
| `status` | WaitlistStatus |
| `notifiedAt` | OffsetDateTime |
| `expiresAt` | OffsetDateTime |
| `createdAt` | OffsetDateTime |
| `offeredStartTime` | LocalTime |
| `offeredEndTime` | LocalTime |

startTime/endTime 为原等待范围；offeredStartTime/offeredEndTime 为通知提供范围，通知前通常 null；实际确认截止看 expiresAt。

### NotificationResponse

[字段来源](../../backend/src/main/java/com/libseat/dto/notification/NotificationResponse.java)

| 字段 | 类型 |
| --- | --- |
| `id` | UUID |
| `type` | NotificationType |
| `title` | String |
| `content` | String |
| `relatedId` | UUID |
| `isRead` | boolean |
| `readAt` | OffsetDateTime |
| `createdAt` | OffsetDateTime |

### AdminUserResponse

[字段来源](../../backend/src/main/java/com/libseat/dto/admin/AdminUserResponse.java)

| 字段 | 类型 |
| --- | --- |
| `id` | UUID |
| `userNo` | String |
| `realName` | String |
| `email` | String |
| `phone` | String |
| `department` | String |
| `role` | UserRole |
| `status` | UserStatus |
| `failedLoginCount` | short |
| `noShowCount` | short |
| `lockedUntil` | OffsetDateTime |
| `suspendedUntil` | OffsetDateTime |
| `lastLoginAt` | OffsetDateTime |
| `createdAt` | OffsetDateTime |
| `emailVerifiedAt` | OffsetDateTime |

### AdminReservationResponse

[字段来源](../../backend/src/main/java/com/libseat/dto/admin/AdminReservationResponse.java)

| 字段 | 类型 |
| --- | --- |
| `id` | UUID |
| `userId` | UUID |
| `userNo` | String |
| `realName` | String |
| `seatId` | UUID |
| `seatNo` | String |
| `libraryName` | String |
| `floor` | Short |
| `date` | LocalDate |
| `startTime` | LocalTime |
| `endTime` | LocalTime |
| `area` | SeatArea |
| `status` | ReservationStatus |
| `checkinAt` | OffsetDateTime |
| `cancelledAt` | OffsetDateTime |
| `createdAt` | OffsetDateTime |
| `cancelReason` | String |
| `completedAt` | OffsetDateTime |
| `parentId` | UUID |

与用户预约 DTO 不同：包含用户身份，但没有 canCancel/canCheckin/canRenew/canCheckout。前端继承类型不能改变服务端实际字段。

### AdminChangeRequestResponse

[字段来源](../../backend/src/main/java/com/libseat/dto/admin/AdminChangeRequestResponse.java)

| 字段 | 类型 |
| --- | --- |
| `id` | UUID |
| `userId` | UUID |
| `userNo` | String |
| `realName` | String |
| `fieldName` | String |
| `oldValue` | String / null |
| `newValue` | String |
| `status` | ChangeRequestStatus |
| `handleNote` | String |
| `createdAt` | OffsetDateTime |
| `handledAt` | OffsetDateTime |

### SystemRulesResponse

[字段来源](../../backend/src/main/java/com/libseat/dto/admin/SystemRulesResponse.java)

| 字段 | 类型 |
| --- | --- |
| `id` | Long |
| `libraryId` | UUID |
| `libraryName` | String |
| `openTimeStart` | LocalTime |
| `openTimeEnd` | LocalTime |
| `advanceDaysMax` | short |
| `singleMinMinutes` | short |
| `singleMaxHours` | short |
| `dailyMaxHours` | short |
| `checkinEarlyMinutes` | short |
| `checkinLateMinutes` | short |
| `noShowThreshold` | short |
| `suspendDays` | short |
| `updatedAt` | OffsetDateTime |

libraryId/libraryName 均为 null 时代表全局记录，馆级查询也可能返回这一记录。

### AuditLogResponse

[字段来源](../../backend/src/main/java/com/libseat/dto/admin/AuditLogResponse.java)

| 字段 | 类型 |
| --- | --- |
| `id` | Long |
| `adminId` | UUID |
| `adminName` | String |
| `actionType` | String |
| `targetType` | String |
| `targetId` | String |
| `detail` | Map<String, Object> |
| `ipAddress` | String |
| `createdAt` | OffsetDateTime |

id 为数字，其他资源标识通常为 UUID 字符串；detail 是各 action 自定义 JSON object。

### PageResult

[字段来源](../../backend/src/main/java/com/libseat/dto/PageResult.java)

| 字段 | 类型 |
| --- | --- |
| `items` | `List<T>` |
| `total` | long |
| `page` | int |
| `pageSize` | int |
| `totalPages` | int |

total 为总条数，totalPages=ceil(total/pageSize)，零条时为 0；列表默认分页范围见 P。

### AnalyticsFilters

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `libraries` | array | 每项 `id: UUID, name: string`；按名称、ID 排序，包含已发布但无座位/无事实的馆 |
| `locations` | array | 每项 `libraryId: UUID, floor: integer, area: string`；从 DWS 去重，按馆/楼层/区域排序 |

### OnlineDashboard 与 OnlineComparison

公开在线类型见 [OnlineAnalytics.java](../../backend/src/main/java/com/libseat/analytics/online/OnlineAnalytics.java)，前端见 [online.ts](../../frontend/src/api/admin/online.ts)。

| 类型 | 字段及语义 |
| --- | --- |
| Metadata | contractVersion=`online-v1`、metricVersion=`2.0`（周报投影仍为1.0）、source=`BUSINESS_DB`、timezone=`Asia/Shanghai`、asOf（统计截止）、queriedAt（查询完成） |
| OnlinePeriod | dateFrom/dateTo、periodStatus=`COMPLETE/IN_PROGRESS`、dataStatus=`EMPTY/HAS_RECORDS`、quality=`{status:PASS/WARN,issues:[{code,count}]}`、summary（AnalyticsMetrics）、daily（businessDate、periodStatus、dataStatus、metrics）、granularity、buckets（dateFrom/dateTo、periodStatus、dataStatus、metrics） |
| OnlineDashboard | metadata、filter（libraryId/libraryName/floor/area）、period、hours；includeHours=false 时 hours=[]，true 时每天24项整数秒 |
| OnlineComparison | metadata、filter、current、previous、comparable、comparisonReason、changes、ranking、excludedLibraries、totalLibraries |

COMPLETE 只表示自然日结束，不保证业务状态全部判定。无记录的成功查询为 EMPTY，完整零计数、零分母比例 null；服务错误不返回空结果。包含今天的比较 comparable=false、comparisonReason=PERIOD_IN_PROGRESS，changes 的八个指标值均为 null，ranking=[]；已结束的空周期仍可比较。未来日期非法。Changes 以八个指标枚举为键，值为 `{delta,percentagePoints,relativeChange,reasonCode}`，零分母/零基数分别为 ZERO_DENOMINATOR/ZERO_BASELINE；relativeChange 是小数比例。排名增加 smallSample，默认阈值20；默认只排除零分母；excludeSmallSamples=true 时同时排除小样本，随后排名并取前十。

在线 AI queryMetrics/comparePeriods 另含 kind、metric、groupBy、direction、change 和 queriedAt，复用相同核心结果。统一截止时间由服务端生成，不接受客户端 asOf。完整边界见[在线契约](../drafts/online-analytics-contract.md)。

在线 2.0 新增 `checkedInUserCount`、`usageMinutesPerCheckedInUser`、`rootCancellationNumerator`、`rootCancellationDenominator`、`rootCancellationRate`；相应枚举为 CHECKED_IN_USERS、USAGE_MINUTES_PER_CHECKED_IN_USER、ROOT_CANCELLATION_RATE。签到人数按各日/整期/单馆/全馆独立去重，不能相加；人均分钟=记录秒÷60÷人数，人数零为 null；取消率只计根预约，分母零为 null。人数与分钟差为数值，取消率差为百分点。

WaitlistProcess 返回 kind=WAITLIST_PROCESS、metadata、filter、dateFrom/dateTo、periodStatus、coverage、terminalReasons、notifiedConversion、pendingNotifiedCount、creationToTermination、creationToConversion。coverage 披露 collectionStartedAt、completeCount、incompleteCount、status、reasonCodes；没有创建事件即不完整，历史未知不推断。通知后转化只统计完整、曾通知且已终结记录，重复通知计一次，sources 分别为 waitlistConfirm 和 reservationMatch；待判定独立披露。等待平均分钟和 sampleCount 配对，无样本平均值 null；覆盖不足不补历史零值。完整字段见[候补过程契约](../drafts/online-analytics-contract.md#候补过程接口20)。

### 在线聚合与业务下钻（第五阶段）

`dashboard` 和 `comparison` 可选 granularity=DAY/WEEK/MONTH，默认 DAY。桶按上海自然日、周一至周日、自然月分组，边缘裁剪到请求日期；所有桶与两期/所有馆共享该响应快照。桶内去重签到人数独立计算，比例与人均值从桶内基础量计算。原 daily/summary 保持不变；指标2.0、契约online-v1不变。

`comparison` 可选 compare（默认true），false 时仅返回当前期和可选排名，previous=null、changes 值为空；excludeSmallSamples 默认false。离线仍沿用旧比较；新聚合、新排名选项和下钻仅 online 提供，offline 返回 C0002 / ANALYTICS_ONLINE_ONLY。

`OnlineRecords` 为 `{metadata,filter,dateFrom,dateTo,total,page,pageSize,items}`。page 从1开始、最多1000000，pageSize 默认20、范围1–100。记录按目标日期倒序及记录编号升序，超出末页返回空 items 和真实 total。总数与记录在同一只读快照计算；新查询不复现旧看板快照，实际截止在 metadata。所有新入口读取前后校验管理员身份，沿用限流与超时，不提供身份字段或业务写入。

| 查询 | 参数及群体 |
| --- | --- |
| 根预约 cohort | ALL（默认）、CHECKED（既有签到状态且有签到时间）、NO_SHOW、CANCELLED、ACTIVE、DETERMINED（CHECKED 或 NO_SHOW）；均要求 parent_id=null |
| 候补 cohort | ALL（默认）、CONVERTED/EXPIRED/PENDING（现有状态）、COMPLETE/INCOMPLETE（有/无创建事件）、TERMINATED（完整且终结）、NOTIFIED_TERMINATED（完整、曾通知且终结）、NOTIFIED_CONVERTED（其中成功转换）、PENDING_NOTIFIED（完整、曾通知但未终结） |
| 候补附加条件 | state 为原候补状态；reason 为 CANCELLED/WAIT_EXPIRED/OFFER_EXPIRED/INELIGIBLE/CONVERTED；conversionSource 为 WAITLIST_CONFIRM/RESERVATION_MATCH；均与 cohort 取交集，reason/source 仅匹配完整过程 |

根记录 items 包含 id、seatId/seatNo、libraryId/libraryName、floor/area、date、startTime/endTime、status、checkinAt/completedAt。候补 items 在公共业务字段之外包含 complete、notified、reason/source、createdAt/terminalAt、notifiedAt/expiresAt、offeredStartTime/offeredEndTime；createdAt 来自创建事件，旧记录缺失时为 null，不推断历史。

`OnlineEvents` 为 `{metadata,waitlistId,complete,total,page,pageSize,items}`，pageSize 默认100、最多100。按 occurredAt、事件编号升序分页，complete 检查全部截止前事件中的创建事件，不限于当前页。items 包含 id、occurredAt、fromStatus/toStatus、type、reason/source、offeredStartTime/offeredEndTime、notificationDeadline、reservationId。事件及候补记录时间戳为带偏移 ISO 文本；空值保持 null。不对外提供 userId、姓名、学工号、邮箱或二维码。

CSV 为前端已查询事实导出，没有新增服务器导出接口；支持汇总与当前指标趋势，最多5000条数据行/5 MiB，包含 Metadata、实际筛选和覆盖，空值不补零。

### AnalyticsDashboard（offline）

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `summary` | AnalyticsMetrics 或 null | 对有发布记录的日期汇总；整个范围未发布时为 null |
| `daily` | array | 请求范围逐日升序；每项 `businessDate: date, published: boolean`，已发布时含 AnalyticsMetrics，未发布时省略指标字段 |
| `hours` | array | 每日 24 项、按日和小时升序；每项 `businessDate: date, hour: integer（0–23）, usageSeconds: integer 或 null`；已发布无匹配事实为 0，未发布为 null |
| `partitions` | array | 已发布日期升序；每项 `businessDate, modelRunId: UUID, inputRunId: UUID, asOf: timestamp, quality: PASS/WARN, generatedAt: timestamp` |
| `missingDates` | date[] | 范围内未发布日期，不能当作零值 |
| `coverage` | string | COMPLETE / PARTIAL / NONE，按全局日期发布记录判断，不按筛选后的事实数量判断 |
| `quality` | string 或 null | 任一所选已发布日期 WARN 则为 WARN，否则 PASS；无发布为 null |
| `recentRuns` | array | 全局最近 5 次编排运行，按开始时间倒序，不受日期/馆/区域筛选限制 |

recentRuns 每项包含 `workflowId: string`（Airflow 运行标识）、`mode: all/daily/range`、`status: RUNNING/SUCCEEDED/FAILED/ABORTED`、`dateFrom` / `dateTo`（date 或 null）、`startedAt`、`finishedAt`（timestamp 或 null）、`errorPhase` / `errorType`（string 或 null）。失败信息只返回受控阶段与类型，不返回数据库异常正文或凭据。

分析时间点返回 UTC ISO 字符串，日期按上海业务日解释，页面按上海时区展示。分区各有输入批次和 asOf，不代表可以还原源表过去状态。失败运行不抹掉已发布数据；指标语义及边界以[指标契约](../../data-platform/docs/metrics.md)为准。

### AnalyticsMetrics

以下是实际 JSON 字段契约，后端以 Map 返回，没有同名 Java DTO；前端类型名为 Metrics。

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `rootReservationCount` | integer | 根预约数 |
| `checkedRootCount` / `noShowRootCount` | integer | 已签到根预约 / 爽约根预约数 |
| `activeRootCount` / `cancelledRootCount` | integer | 未判定 / 取消根预约数 |
| `usageSeconds` / `usageMinutes` | integer / number | 整数秒与秒除以 60 的分钟值（八位小数精度）；页面分钟显示两位小数 |
| `convertedWaitlistCount` / `expiredWaitlistCount` / `pendingWaitlistCount` | integer | 已转化 / 已过期 / 未结案候补数 |
| `checkinNumerator` / `checkinDenominator` / `checkinRate` | integer / integer / number 或 null | 签到分子、分母、比例 |
| `noShowNumerator` / `noShowDenominator` / `noShowRate` | integer / integer / number 或 null | 爽约分子、分母、比例 |
| `waitlistNumerator` / `waitlistDenominator` / `waitlistConversionRate` | integer / integer / number 或 null | 候补转化分子、分母、比例 |

跨馆和跨日先加分子、分母及秒数，再算比例与分钟；三个比例是 0–1 数值，四舍五入至八位小数，分母零返回 null。已发布且无匹配事实的日期计数/秒数为 0、比例为 null，仍区别于未发布。

## 枚举

| 类型 | 值 |
| --- | --- |
| UserRole | STUDENT, TEACHER, ADMIN |
| UserStatus | INACTIVE, ACTIVE, LOCKED, SUSPENDED |
| SeatArea | QUIET, DISCUSSION, COMPUTER |
| SeatStatus | AVAILABLE, UNAVAILABLE |
| ReservationStatus | ACTIVE, CHECKED_IN, IN_USE, COMPLETED, CANCELLED, NO_SHOW |
| WaitlistStatus | WAITING, NOTIFIED, EXPIRED, CONVERTED |
| ChangeRequestStatus | PENDING, APPROVED, REJECTED |
| NotificationType | RESERVATION_SUCCESS, RESERVATION_CANCELLED, CHECKIN_REMINDER, NO_SHOW_WARNING, ACCOUNT_LOCKED, ACCOUNT_SUSPENDED, WAITLIST_AVAILABLE, RENEWAL_SUCCESS, SYSTEM |

IN_USE 为兼容状态；CHECKIN_REMINDER/SYSTEM 的枚举存在不代表自动发送功能已实现，见[业务规则](business-rules.md#调度通知与审计)。

## AI5 运营周报

基础路径 `/api/v1/admin/ai/reports`，要求登录、数据库中当前有效管理员角色，以及报告归属。完整示例和限制见[周报指南](../guides/ai-reports.md)。普通接口继续返回 HTTP 200 + Result；PDF 成功返回二进制，失败仍返回 Result JSON，前端沿用 blob 错误及令牌刷新处理。

| 方法 | 路径 | 行为 |
| --- | --- | --- |
| POST | `/admin/ai/reports` | `{requestId,weekStart?,libraryId?,floor?,area?}`；requestId 必填 UUID，weekStart 为已结束周的周一，缺省上一周；立即返回任务视图 |
| GET | `/admin/ai/reports?page=1&pageSize=20` | 仅本人的分页历史；page 1–10000，pageSize 1–50；列表不含完整 document/selection |
| GET | `/admin/ai/reports/{id}` | 完整持久化报告及状态，刷新或重启后可读取 |
| DELETE | `/admin/ai/reports/{id}` | 删除本人终态报告；生成中返回 A0400 |
| GET | `/admin/ai/reports/{id}/pdf` | READY 状态返回 application/pdf 附件、Cache-Control:no-store；未完成返回 A0400 |

视图包含 query、status、locale、document、selection、provider、model、promptVersion、templateVersion、inputTokens/outputTokens、usageKnown、durationMs、failureCode/failureMessage 和创建/完成时间。document 保存 evidence、已格式化 metrics、固定编号 facts、每日 trends 和允许建议集合；summary/highlights/suggestions 是服务端渲染文本。历史读取/导出不要求 AI 或分析连接启用。locale 为首次创建时选定的生成语言，旧记录默认 zh-CN。详情和 PDF 使用快照语言。

在线新报告 templateVersion=`weekly-online-v2`、promptVersion=`weekly-select-v2`、metadata.metricVersion=`2.0`。evidence 除两周 OnlinePeriod/Metadata 外保存 reportId、smallSampleThreshold、currentTrends/previousTrends（各八项 TrendResult）、currentWaitlist/previousWaitlist。全部在同一只读快照及 asOf 读取，模型调用前释放事务。document.metrics 八项、trends 四图（根预约/爽约率/签到人数/根取消率），facts 包含带报告命名空间的汇总、比较、趋势及候补过程。模型只能选择1–3摘要、0–3变化、1–3适用建议，跨报告/未知/重复/类别错误/多字段/带自由文字均拒绝 READY。历史 `weekly-online-v1` 保留五项1.0快照，`weekly-v1` 保留原批次；三版可在 AI/分析关闭时读取和导出，不重新查询业务记录。未知模板拒绝渲染。

状态 `GENERATING / READY / FAILED`。同一所有者和请求 ID 的相同规范化参数复用任务，切换语言不会重生成；另一语言使用新请求 ID；参数不一致返回 A0400。新的重试使用新请求 ID。报告查询不跨所有者，同为管理员也返回 A0410；降权返回 A0301。offline 缺失发布不是失败，而是带明确缺口的报告，禁用差值与排名；online 成功无记录是零计数/null 比率，BUSY 为终态 FAILED、failureCode=BUSY，用户手动新建请求重试。模型、分析故障、超时或非法模型引用生成 FAILED；失败码分别包括 UNAVAILABLE、TIMEOUT、INVALID_OUTPUT、ACCESS_OR_INPUT，重启中断为 INTERRUPTED，不提供自动重试接口。

## 错误码

[源码](../../backend/src/main/java/com/libseat/common/ErrorCode.java)。这是已定义错误码清单，部分常量当前没有独立触发路径；message 允许按场景覆盖。

| code | 常量 | 默认 message |
| --- | --- | --- |
| `00000` | SUCCESS | success |
| `A0100` | NOT_LOGGED_IN | 未登录 |
| `A0201` | TOKEN_EXPIRED | Token 已过期 |
| `A0202` | TOKEN_INVALID | Token 无效 |
| `A0301` | FORBIDDEN | 无权限访问该资源 |
| `A0400` | PARAM_INVALID | 请求参数校验失败 |
| `A0401` | PARAM_MISSING | 必填参数缺失 |
| `A0402` | PARAM_FORMAT_ERROR | 参数格式错误 |
| `A0410` | RESOURCE_NOT_FOUND | 资源不存在 |
| `A0420` | EXPORT_LIMIT_EXCEEDED | 导出数据量超过上限（5000条） |
| `A0500` | USER_NO_DUPLICATE | 学号/工号已存在 |
| `A0501` | EMAIL_DUPLICATE | 邮箱已被注册 |
| `A0502` | LIBRARY_NAME_DUPLICATE | 图书馆名称已存在 |
| `A0600` | WRONG_CREDENTIALS | 账号或密码错误 |
| `A0601` | ACCOUNT_LOCKED | 账号已锁定，请稍后重试 |
| `A0602` | ACCOUNT_SUSPENDED | 账号已暂停预约权限 |
| `A0603` | ACCOUNT_INACTIVE | 账号未激活 |
| `B0100` | SEAT_UNAVAILABLE | 座位不可用 |
| `B0200` | RESERVATION_CONFLICT | 预约时段冲突 |
| `B0201` | RESERVATION_TOO_EARLY | 超出最大提前预约天数 |
| `B0202` | RESERVATION_DURATION_INVALID | 单次预约时长不合规 |
| `B0203` | RESERVATION_OUT_OF_HOURS | 预约时间超出图书馆开放时间 |
| `B0210` | DAILY_LIMIT_EXCEEDED | 超出每日累计预约时长上限 |
| `B0300` | RESERVATION_ALREADY_STARTED | 预约已开始，不可取消 |
| `B0301` | RESERVATION_CANCEL_TOO_LATE | 预约开始前30分钟内不可取消 |
| `B0400` | CHECKIN_WINDOW_CLOSED | 不在签到时间窗口内 |
| `B0500` | RENEW_SEAT_OCCUPIED | 该时段已有人预约，无法续约 |
| `B0501` | RENEW_WINDOW_CLOSED | 不在续约时间窗口内 |
| `B0600` | WAITLIST_DUPLICATE | 已在该时段等待队列中 |
| `B0601` | WAITLIST_NOT_CANCELLABLE | 等待记录状态不可取消 |
| `A0503` | SEAT_NO_DUPLICATE | 座位编号已存在 |
| `B0700` | CHECKOUT_INVALID | 仅已签到的预约可以签退 |
| `C0001` | INTERNAL_ERROR | 服务器内部错误 |
| `C0002` | SERVICE_UNAVAILABLE | 服务暂时不可用 |

## PowerShell 调用示例

```powershell
$apiBase = 'http://localhost:8080/api/v1'
$body = @{ userNo = 'A000001'; password = 'password' } | ConvertTo-Json
$result = Invoke-RestMethod "$apiBase/auth/login" -Method Post -ContentType 'application/json' -Body $body
if ($result.code -ne '00000') { throw $result.message }
$headers = @{ Authorization = "Bearer $($result.data.accessToken)" }
Invoke-RestMethod "$apiBase/users/me" -Headers $headers
Invoke-RestMethod "$apiBase/seats?pageSize=1&availableOnly=false"
```

对签退、续约、候补确认等写操作，先读取本人记录与动作权限，再以当前 ID 调用。真实业务示例数据应使用有效未来日期，不能照搬归档中的固定历史日期。

## 2026-12-02 阅读时本地化增量

部署前备份并执行 `backend/sql/migrations/20261202_i18n_read_time.sql`；该迁移可重复执行，新库初始化已同步。notifications 新增可空 template_id（VARCHAR(80)）和 template_args（JSONB），reservations 新增可空 cancel_reason_type（VARCHAR(32)，USER / ADMIN / CHECKOUT_UNUSED_RENEWAL）。不回填旧文本，数据平台字段白名单保持不变。

通知接口沿用 title/content，按请求语言渲染可识别的新模板。用户和管理员预约响应增加可空 cancelReasonType，系统 cancelReason 按请求语言生成，用户输入保持原文。Excel 使用相同投影。AI 回执 error JSON 增量保存内部模板和参数，公开错误仍为 code/message/reason/details，读取不重写原始错误证据；旧记录、未知模板和缺参回退原文。接口业务分支不得解析 message。
