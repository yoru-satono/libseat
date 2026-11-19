> 历史归档：原文件 `docs/api-repairs-2026-11-19.md`；归档日期 2026-11-19，代码基线 `7a0db25`。正文保留当时的设计、结论与验证记录；历史路径和示例按当时仓库根目录理解。当前实现请查阅[文档索引](../../README.md)与[接口契约](../../reference/api.md)。

# LibSeat 接口修复与签退交付说明

## 修复范围

已处理接口核查报告 A01–A22，包括签退、剩余额度、续约链、候补确认、权限与账号、邮箱令牌、筛选及后台管理、响应契约、下载错误和数据库升级。原审计报告保留为修复前的记录，当前契约以 docs/archive/backend/api-spec.md 为准。

## 用户行为

- 已签到用户在预约列表或详情确认签退。原始起止时间不改，完成时间记录实际签退时刻；未来续约取消，剩余时段立即可供预约。
- 已完成预约只消耗实际使用段的当日额度。时间按上海时区计算，数据库时间精度统一到微秒，重复签退返回同一完成时间。
- 续约仅已签到可操作，窗口为结束前 15 分钟至结束前；子预约继承签到，不需再次扫码。创建、续约及候补确认共用账号、开放时间、时长、每日额度和冲突校验。
- 候补不锁座，通知最多有效 5 分钟，超时递补；可确认满足最短时长的实际剩余区间。通知中心提供候补入口。
- 管理员可管理启用及停用座位，新增座位自动生成签到令牌，公开响应不泄露令牌。图书馆可维护 Logo 与独立规则，独立规则可删除以恢复全局。

## 安全及一致性

- 座位增删改限定 ADMIN。锁定、未激活账号不得刷新或调用受保护接口；预约暂停仍允许登录、查询、取消和签退。
- 登录使用用户行锁，并将预期业务错误排除回滚，使失败计数及锁定通知在错误返回时仍提交；系统异常仍回滚。真实事务测试覆盖五次失败锁定。
- 邮件链接转到前端页面。邮箱变更令牌保存不可变目标邮箱，新申请使旧令牌失效，确认时在用户锁下重读并校验目标和唯一性。
- 创建、续约、签到、取消、签退和候补确认使用统一的用户→座位→预约锁顺序，等待锁后刷新实体。定时任务按单条记录独立事务执行，按图书馆级规则判断爽约。
- 审计兼容日期和带时区日期时间，分页限制 1–100，非法审批状态及超长字段在写入前拒绝。Excel JSON 错误进入业务异常和刷新流程，查询上限 5001 条。

## 已有数据库升级

1. 备份数据库，安排停止写入的升级窗口。
2. 对已有库执行 `backend/sql/migrations/20261119_api_fixes.sql`；脚本可重复执行，不删表、不删预约历史、不重置数据卷。
3. 部署匹配的后端及前端，设置 `FRONTEND_BASE_URL` 为用户可访问的前端地址。
4. 验证管理员查询、邮件跳转、新座位签到、签退、候补及 Excel 下载。

升级新增 email_tokens.target_email、waitlists.offered_start_time/offered_end_time，补旧座位令牌和历史完成时间，旧候补通知补实际区间并应用五分钟截止规则，WAITING 截止时间按有效最短时长重新计算。缺少目标邮箱的旧邮箱变更令牌作废，用户需要重新发起邮箱变更。历史冲突预约不自动取消或删除。新数据库直接使用同步更新的初始化脚本。

应用回滚时可保留新增的可空列，但恢复旧代码会恢复旧业务问题；不要通过删除字段回滚，以免丢失新确认记录。数据库恢复应使用升级前备份。

## 测试与运行

最终结果：

| 检查 | 结果 |
|---|---|
| `mvn test`（含真实 PostgreSQL / 事务 / 并发 / 两次增量迁移） | 215 通过，0 失败，0 跳过 |
| 前端类型检查及生产构建 | 通过 |
| Vitest | 82 通过，0 失败 |
| pytest HTTP API 回归（含邮件链路） | 79 通过，0 失败 |
| Chromium Playwright，生产构建预览、关闭重试 | 35 通过，0 失败，0 跳过 |

数据库回归覆盖并发抢座、同用户跨座位额度竞争、重复续约、连续续约签退与整段候补通知、剩余额度、真实失败登录提交、旧邮箱令牌失效、馆级宽限期及迁移幂等。浏览器回归使用独立测试用户和座位，包含签到→详情签退→候补确认、后台新座位及令牌、规则覆盖恢复、筛选、审核、通知和下载。额外修复状态徽章不响应属性更新的问题，并验证公共登录/邮件错误不会错误触发跳转或 Token 刷新。

现有 Excel 生成器在 openpyxl 读取时有默认命名样式警告；文件内容及下载断言通过，不影响上述结果。

隔离联调使用 PostgreSQL 15432、后端 18080、前端 15173、Mailpit SMTP 11025 / Web 18025，未连接现有业务数据库。测试容器带 libseat.test=true 标签，关闭业务定时任务；时间边界和递补由可注入 Clock 的数据库集成测试直接驱动，不依赖等待真实时间。

本地实现提交：1956c0e（后端接口及事务）、cf1eb9d（连续续约释放及 Mailpit）、9d642b7（前端和隔离回归）；所有提交均仅在本地。

运行后端：`cd backend; mvn test`。运行前端：`cd frontend; pnpm install --frozen-lockfile; pnpm run build; pnpm exec vitest run`。API E2E 读取 BASE_URL，邮件回归读取 MAILPIT_BASE_URL；浏览器 E2E 读取 PLAYWRIGHT_BASE_URL 和 E2E_API_BASE_URL。浏览器首次运行需 `pnpm exec playwright install chromium`。

## 修复追踪

| 审计编号 | 当前处理 |
|---|---|
| A01–A05 | 座位权限、邮件页面链接、登录失败事务、锁定账号、签到令牌已修复 |
| A06–A09 | 筛选、续约规则、并发锁及按钮签退已完成 |
| A10–A14 | 字段/返回类型、审计日期、下载、分页、审批约束已对齐 |
| A15–A18 | 管理员取消通知、候补转换递补、额度、图书馆级规则已统一 |
| A19–A22 | 文档、旧测试、引用约束业务错误、邮箱目标绑定已处理；签到提醒仍明确为计划项 |

## 当前完整路由清单（58 项）

成功 JSON 响应为 Result envelope，下表返回类型保留后端声明；Excel 成功为二进制，失败为业务 JSON。各参数、字段和权限见 API 规范。

| 方法 | 完整路径 | 后端返回 |
|---|---|---|
| GET | `/api/v1/admin/seats` | Result&lt;com.libseat.dto.PageResult&lt;com.libseat.dto.seat.SeatResponse&gt;&gt; |
| GET | `/api/v1/admin/seats/{id}/qr-token` | Result&lt;java.util.Map&lt;String,String&gt;&gt; |
| GET | `/api/v1/admin/libraries/{id}/system-rules` | Result&lt;SystemRulesResponse&gt; |
| PUT | `/api/v1/admin/libraries/{id}/system-rules` | Result&lt;SystemRulesResponse&gt; |
| DELETE | `/api/v1/admin/libraries/{id}/system-rules` | Result&lt;Void&gt; |
| GET | `/api/v1/admin/users` | Result&lt;PageResult&lt;AdminUserResponse&gt;&gt; |
| GET | `/api/v1/admin/users/{userId}` | Result&lt;AdminUserResponse&gt; |
| PATCH | `/api/v1/admin/users/{userId}` | Result&lt;AdminUserResponse&gt; |
| GET | `/api/v1/admin/reservations` | Result&lt;PageResult&lt;AdminReservationResponse&gt;&gt; |
| GET | `/api/v1/admin/reservations/export` | ResponseEntity&lt;byte[]&gt; |
| GET | `/api/v1/admin/reservations/{reservationId}` | Result&lt;AdminReservationResponse&gt; |
| DELETE | `/api/v1/admin/reservations/{reservationId}` | Result&lt;Void&gt; |
| GET | `/api/v1/admin/change-requests` | Result&lt;PageResult&lt;AdminChangeRequestResponse&gt;&gt; |
| PATCH | `/api/v1/admin/change-requests/{requestId}` | Result&lt;AdminChangeRequestResponse&gt; |
| GET | `/api/v1/admin/system-rules` | Result&lt;SystemRulesResponse&gt; |
| PUT | `/api/v1/admin/system-rules` | Result&lt;SystemRulesResponse&gt; |
| GET | `/api/v1/admin/libraries` | Result&lt;java.util.List&lt;LibraryResponse&gt;&gt; |
| GET | `/api/v1/admin/libraries/{id}` | Result&lt;LibraryResponse&gt; |
| POST | `/api/v1/admin/libraries` | Result&lt;LibraryResponse&gt; |
| PUT | `/api/v1/admin/libraries/{id}` | Result&lt;LibraryResponse&gt; |
| DELETE | `/api/v1/admin/libraries/{id}` | Result&lt;Void&gt; |
| GET | `/api/v1/admin/audit-logs` | Result&lt;PageResult&lt;AuditLogResponse&gt;&gt; |
| POST | `/api/v1/auth/register` | Result&lt;Void&gt; |
| POST | `/api/v1/auth/activate` | Result&lt;Void&gt; |
| POST | `/api/v1/auth/login` | Result&lt;TokenPairResponse&gt; |
| POST | `/api/v1/auth/logout` | Result&lt;Void&gt; |
| POST | `/api/v1/auth/refresh` | Result&lt;TokenPairResponse&gt; |
| POST | `/api/v1/auth/password/reset-request` | Result&lt;Void&gt; |
| POST | `/api/v1/auth/password/reset` | Result&lt;Void&gt; |
| POST | `/api/v1/auth/email/confirm` | Result&lt;Void&gt; |
| GET | `/api/v1/libraries` | Result&lt;List&lt;LibraryResponse&gt;&gt; |
| GET | `/api/v1/libraries/{id}` | Result&lt;LibraryResponse&gt; |
| GET | `/api/v1/notifications` | Result&lt;PageResult&lt;NotificationResponse&gt;&gt; |
| GET | `/api/v1/notifications/unread-count` | Result&lt;Map&lt;String, Long&gt;&gt; |
| PATCH | `/api/v1/notifications/{id}/read` | Result&lt;Void&gt; |
| PATCH | `/api/v1/notifications/read-all` | Result&lt;Void&gt; |
| DELETE | `/api/v1/notifications/{id}` | Result&lt;Void&gt; |
| GET | `/api/v1/reservations` | Result&lt;PageResult&lt;ReservationResponse&gt;&gt; |
| GET | `/api/v1/reservations/export` | ResponseEntity&lt;byte[]&gt; |
| GET | `/api/v1/reservations/{reservationId}` | Result&lt;ReservationResponse&gt; |
| POST | `/api/v1/reservations` | Result&lt;ReservationResponse&gt; |
| DELETE | `/api/v1/reservations/{reservationId}` | Result&lt;Void&gt; |
| POST | `/api/v1/reservations/{reservationId}/checkin` | Result&lt;Void&gt; |
| POST | `/api/v1/reservations/{reservationId}/checkout` | Result&lt;ReservationResponse&gt; |
| POST | `/api/v1/reservations/{reservationId}/renew` | Result&lt;ReservationResponse&gt; |
| GET | `/api/v1/seats` | Result&lt;PageResult&lt;SeatResponse&gt;&gt; |
| GET | `/api/v1/seats/{seatId}` | Result&lt;SeatResponse&gt; |
| POST | `/api/v1/seats` | Result&lt;SeatResponse&gt; |
| PUT | `/api/v1/seats/{seatId}` | Result&lt;SeatResponse&gt; |
| DELETE | `/api/v1/seats/{seatId}` | Result&lt;Void&gt; |
| GET | `/api/v1/users/me` | Result&lt;UserProfileResponse&gt; |
| PATCH | `/api/v1/users/me` | Result&lt;UserProfileResponse&gt; |
| POST | `/api/v1/users/me/change-requests` | Result&lt;ChangeRequestResponse&gt; |
| GET | `/api/v1/users/me/change-requests` | Result&lt;PageResult&lt;ChangeRequestResponse&gt;&gt; |
| POST | `/api/v1/waitlists` | Result&lt;WaitlistResponse&gt; |
| GET | `/api/v1/waitlists` | Result&lt;PageResult&lt;WaitlistResponse&gt;&gt; |
| POST | `/api/v1/waitlists/{waitlistId}/convert` | Result&lt;com.libseat.dto.reservation.ReservationResponse&gt; |
| DELETE | `/api/v1/waitlists/{id}` | Result&lt;Void&gt; |
