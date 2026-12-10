# i18n 第一阶段 API 契约审计

本报告覆盖业务 REST、AI SSE 和历史读取。本报告保留初期审计和拟议字段。现行接口字段和语言行为见 [API 契约](api.md)，中英文验收见[测试指南](../archive/reports/testing-history.md#2026年12月2日-中英文适配验收)。

## 跨接口发现与变更草案

| 响应位置 | 生成、消费与证据 | 结论 |
| --- | --- | --- |
| Result 顶层 `code/message` | ErrorCode 提供默认文字，BusinessException 可覆盖。异常处理器拼接字段错误，SecurityConfig 另行写鉴权结果。Axios 按业务码处理鉴权，透传 message；一致性 E2E 断言重复待审的具体中文。响应本身不持久化。 | 消息进入后端资源。保留原字段和传输状态。需要分支的错误增加 reason，校验增加 fieldErrors。 [异常处理](../../backend/src/main/java/com/libseat/exception/GlobalExceptionHandler.java) · [鉴权](../../backend/src/main/java/com/libseat/config/SecurityConfig.java) · [Axios](../../frontend/src/api/http.ts) · [E2E](../../frontend/e2e/consistency.spec.ts) |
| 预约、续约、候补创建失败 | ReservationService 用 B0202 区分最短、单段最长及续约链最长。前两项将阈值拼入文本，链最长使用默认消息。候补共用时段或创建校验。预约按钮已有 canCancel 等布尔值，候补已返回提供时段及 expiresAt。 | 增加结构化时长原因，供表单和续约提示使用。按钮、候补期限继续使用已有字段。 [预约服务](../../backend/src/main/java/com/libseat/service/ReservationService.java) · [候补服务](../../backend/src/main/java/com/libseat/service/WaitlistService.java) · [预约卡片](../../frontend/src/components/reservations/ReservationCard.vue) |
| 预约 `cancelReason` | 用户取消接受可选原文，管理员和签退释放续约写系统中文。数据库保存同一字段，详情页直接展示，导出也读取原因。 | 新记录如需按语言重渲染，持久化可空 cancelReasonType，用户原文继续保留。用户和管理员预约 DTO 同步扩展。 [写入路径](../../backend/src/main/java/com/libseat/service/ReservationService.java) · [数据库](../../backend/sql/init/01_schema.sql) · [详情](../../frontend/src/pages/user/ReservationDetailPage.vue) · [导出](../../backend/src/main/java/com/libseat/service/ExcelExportService.java) |
| 通知 `items[].title/content` | 业务服务、调度路径生成文字，持久化后返回。前端通知组件展示，资源关联已有 type 和 relatedId。 | 提取新通知生成模板。若要求阅读时本地化，再增加持久化模板标识和类型化参数。保留历史原文，避免从句子提取馆名和时段。 [通知模型](../../backend/src/main/java/com/libseat/entity/Notification.java) · [到期处理](../../backend/src/main/java/com/libseat/service/ReservationService.java) · [通知组件](../../frontend/src/components/notifications/NotificationItem.vue) |
| `data.items[].detail` 审计详情 | 审计按 action 写业务 JSON，过滤器使用 action、资源等字段。详情是历史证据。 | 已有标识用于交互，保留原值和自由输入。后续翻译展示标签时按 action 和已知字段渲染。 [审计写入](../../backend/src/main/java/com/libseat/service/AdminService.java) · [契约](api.md#auditlogresponse) · [审计页](../../frontend/src/pages/admin/AuditLogsPage.vue) |
| AI 比较 `data.change.reason` 与 `data.ranking[].change.reason` | 工具计算差值后用中文区分比例不可判定与前期为零。卡片显示原因，数值使用独立字段。成功对话会保存工具快照。 | 增加 reasonCode。未完整发布仍用已有 coverage、comparable 和空 change。保留旧 reason 文案。 [比较实现](../../backend/src/main/java/com/libseat/ai/analytics/AiAnalyticsTools.java) · [卡片](../../frontend/src/components/ai/AiAnalyticsCard.vue) |
| SSE `error`、AI 操作 `error` | SSE 客户端从事件取 code/message；准备操作失败也可能走普通 HTTP。确认执行的业务拒绝会将 code/message 写入回执，回执可单独重读。 | 沿用 REST 的 reason/details 可选形状。SSE 保持事件名。未来落库保留结构化原因时，将字段增量写入失败 JSON，旧记录仍读 message。 [SSE 客户端](../../frontend/src/api/ai.ts) · [回执落库](../../backend/src/main/java/com/libseat/ai/action/AiActionService.java) |
| 周报 `failureCode/failureMessage`、`document`、摘要文本 | 已有稳定状态与失败码。文档中含指标标识、格式化值、数值趋势、证据和事实，页面与 PDF 使用持久快照。重启可用 INTERRUPTED 失败码。 | 提取模板；新快照建议保存生成语言 locale，历史缺省按既有中文解释。分析计算走已有分析接口，周报格式化字符串继续用于展示。 [文档模型](../../backend/src/main/java/com/libseat/ai/report/ReportContent.java) · [任务服务](../../backend/src/main/java/com/libseat/ai/report/AiReportService.java) · [周报页](../../frontend/src/pages/admin/AiReportsPage.vue) |
| 知识来源与对话 `title/heading/body/excerpt/content` | 版本化资料及会话内容，前端使用来源 ID 和版本定位。 | 保留内容语义。以后新增语言时按内容版本发布，固定交互文案独立进资源。 [来源读取](../../backend/src/main/java/com/libseat/ai/knowledge/KnowledgeController.java) · [对话页](../../frontend/src/pages/user/AiChatPage.vue) |

## 拟议字段和兼容约定

- REST 错误顶层可选 `reason: string` 和 `details: object`。稳定业务原因与服务端消息键独立。无结构化原因时省略字段，客户端继续显示 message。B0202 建议使用 `RESERVATION_TOO_SHORT`（`minMinutes: integer`）、`RESERVATION_TOO_LONG` 和 `RENEWAL_CHAIN_TOO_LONG`（`maxMinutes: integer`）。最大时长由现有小时规则乘 60。
- A0400 待审重复建议使用 `CHANGE_REQUEST_ALREADY_PENDING`，业务检查与唯一索引兜底保持相同原因。数据库异常路径未必能安全取得字段值，可省略 details。校验建议增加可选 `fieldErrors: [{field, reason, message, details?}]`，field 为请求字段路径，reason 示例为 REQUIRED、INVALID_FORMAT、SIZE_OUT_OF_RANGE，长度限制使用整数 minLength/maxLength。未知校验可映射 INVALID_VALUE。
- 比较建议增加可选 `reasonCode: ZERO_DENOMINATOR | ZERO_BASELINE`。前者对应变化值不可用，后者对应相对变化不可用。完整且可计算时省略；未完整发布沿用 change=null。旧快照缺少 reasonCode 时继续显示 reason。
- 预约取消建议增加可选 `cancelReasonType: USER | ADMIN | CHECKOUT_UNUSED_RENEWAL`。用户无附言仍可写 USER。非取消、旧记录未知时省略或由可空列读为 null；不根据原文回填。通知若启用阅读时本地化，`templateId` 与 `templateArgs` 配对持久化，参数使用领域值，例如 ISO 日期、时段、馆名及座位号。缺模板、缺参数及旧记录均回退原文。

旧预约时长响应示例（省略生成时间）

```json
{"code":"B0202","message":"预约时长不得少于 30 分钟","data":null}
```

兼容扩展示例

```json
{"code":"B0202","message":"预约时长不得少于 30 分钟","data":null,"reason":"RESERVATION_TOO_SHORT","details":{"minMinutes":30}}
```

比较结果从 `{"delta":2,"percentagePoints":null,"relativeChange":null,"reason":"前期为零，无法计算相对变化"}` 扩展为同一对象增加 `"reasonCode":"ZERO_BASELINE"`。预约详情从 `{"cancelReason":"管理员取消"}` 扩展为同一对象增加 `"cancelReasonType":"ADMIN"`。旧客户端继续读取原有展示字段。

持久化扩展单列为预约取消类型、启用阅读时本地化时的通知模板、AI 失败回执中的可选字段和周报生成语言。普通 REST 错误、表单校验和 SSE 错误无需迁移表结构。AI 比较的新快照可沿用既有事件或历史对象承载新增字段。

## 路由和事件覆盖

以下路径省略 `/api/v1`。共用 Result 行适用于各 JSON 路由及二进制下载的 JSON 错误。馆名、姓名、用户输入和模型输出按内容原文处理。XLSX/PDF 的固定文字进入各自模板。接口码、状态、时间、单位和标识保持领域语义。

- [`AiController`](../../backend/src/main/java/com/libseat/ai/AiController.java) — `GET /ai/status`, `POST /ai/conversations`, `GET /ai/conversations/{id}`, `DELETE /ai/conversations/{id}`, `POST /ai/conversations/{id}/messages`, `POST /ai/conversations/{id}/cancel`.
- [`AiActionController`](../../backend/src/main/java/com/libseat/ai/action/AiActionController.java) — `POST /ai/conversations/{conversation}/actions`, `GET /ai/actions/{id}`, `POST /ai/actions/{id}/confirm`, `DELETE /ai/actions/{id}`.
- [`AiAnalyticsController`](../../backend/src/main/java/com/libseat/ai/analytics/AiAnalyticsController.java) — `GET /admin/ai/status`, `POST /admin/ai/conversations`, `GET /admin/ai/conversations/{id}`, `DELETE /admin/ai/conversations/{id}`, `POST /admin/ai/conversations/{id}/cancel`, `POST /admin/ai/conversations/{id}/messages`.
- [`KnowledgeController`](../../backend/src/main/java/com/libseat/ai/knowledge/KnowledgeController.java) — `GET /ai/knowledge/sources/{source}/sections/{section}`.
- [`AiReportController`](../../backend/src/main/java/com/libseat/ai/report/AiReportController.java) — `POST /admin/ai/reports`, `GET /admin/ai/reports`, `GET /admin/ai/reports/{id}`, `DELETE /admin/ai/reports/{id}`, `GET /admin/ai/reports/{id}/pdf`.
- [`AdminController`](../../backend/src/main/java/com/libseat/controller/AdminController.java) — `GET /admin/seats`, `GET /admin/seats/{id}/qr-token`, `GET /admin/libraries/{id}/system-rules`, `PUT /admin/libraries/{id}/system-rules`, `DELETE /admin/libraries/{id}/system-rules`, `GET /admin/users`, `GET /admin/users/{userId}`, `PATCH /admin/users/{userId}`, `GET /admin/reservations`, `GET /admin/reservations/export`, `GET /admin/reservations/{reservationId}`, `DELETE /admin/reservations/{reservationId}`, `GET /admin/change-requests`, `PATCH /admin/change-requests/{requestId}`, `GET /admin/system-rules`, `PUT /admin/system-rules`, `GET /admin/libraries`, `GET /admin/libraries/{id}`, `POST /admin/libraries`, `PUT /admin/libraries/{id}`, `DELETE /admin/libraries/{id}`, `GET /admin/audit-logs`.
- [`AnalyticsController`](../../backend/src/main/java/com/libseat/controller/AnalyticsController.java) — `GET /admin/analytics/filters`, `GET /admin/analytics/dashboard`.
- [`AuthController`](../../backend/src/main/java/com/libseat/controller/AuthController.java) — `POST /auth/register`, `POST /auth/activate`, `POST /auth/login`, `POST /auth/logout`, `POST /auth/refresh`, `POST /auth/password/reset-request`, `POST /auth/password/reset`, `POST /auth/email/confirm`.
- [`LibraryController`](../../backend/src/main/java/com/libseat/controller/LibraryController.java) — `GET /libraries`, `GET /libraries/{id}`.
- [`NotificationController`](../../backend/src/main/java/com/libseat/controller/NotificationController.java) — `GET /notifications`, `GET /notifications/unread-count`, `PATCH /notifications/{id}/read`, `PATCH /notifications/read-all`, `DELETE /notifications/{id}`.
- [`ReservationController`](../../backend/src/main/java/com/libseat/controller/ReservationController.java) — `GET /reservations`, `GET /reservations/export`, `GET /reservations/{reservationId}`, `POST /reservations`, `DELETE /reservations/{reservationId}`, `POST /reservations/{reservationId}/checkin`, `POST /reservations/{reservationId}/checkout`, `POST /reservations/{reservationId}/renew`.
- [`SeatController`](../../backend/src/main/java/com/libseat/controller/SeatController.java) — `GET /seats`, `GET /seats/{seatId}`, `POST /seats`, `PUT /seats/{seatId}`, `DELETE /seats/{seatId}`.
- [`UserController`](../../backend/src/main/java/com/libseat/controller/UserController.java) — `GET /users/me`, `PATCH /users/me`, `POST /users/me/change-requests`, `GET /users/me/change-requests`.
- [`WaitlistController`](../../backend/src/main/java/com/libseat/controller/WaitlistController.java) — `POST /waitlists`, `GET /waitlists`, `POST /waitlists/{waitlistId}/convert`, `DELETE /waitlists/{id}`.

SSE 两条消息入口共用以下审计结论。

| 事件 | 文本与领域信息 |
| --- | --- |
| start、done | 请求及会话标识、用量，本地化由界面完成。 |
| delta | 对话正文按生成内容展示。 |
| tool_result | 用户工具复用预约、候补、规则和座位 DTO。运营工具复用数值与发布证据，比较原因按上表扩展。 |
| knowledge_sources | 状态、版本、定位字段为结构化数据，标题和节选属于版本化内容。 |
| action_proposed | 使用持久化回执结构。当前动作状态和目标已有独立字段。 |
| error | 保留事件和旧字段，按错误契约增补结构化原因。 |

传输边界：SSE 建流前和附件下载前的应用鉴权失败由 SecurityConfig 返回 HTTP 200 Result，客户端按 Content-Type 和业务码处理。代理或网络层失败可以有独立的 HTTP 状态。报告契约中的 INTERRUPTED 是失败码，任务状态仍为 FAILED。 [安全配置](../../backend/src/main/java/com/libseat/config/SecurityConfig.java) · [周报实现](../../backend/src/main/java/com/libseat/ai/report/AiReportService.java)

## 第二阶段落地

REST 已扩展 B0202 时长原因、重复待审原因及 Bean Validation 的 fieldErrors。AI 运营比较已扩展 reasonCode，旧快照可继续显示 reason。响应示例及可空约定见 [API 契约](api.md)。取消类型、通知模板、SSE 错误及持久化回执留待第三阶段处理。


## 第三阶段落地

前端固定交互文案使用 Vue I18n，HTTP、认证刷新和 SSE 请求发送当前语言。
服务端输出使用中文资源。SSE 错误和 AI 操作失败回执已增加兼容字段。通知、邮件和导出改为从资源生成，历史记录继续显示原文。取消类型与通知阅读时重渲染仍为可独立演进的扩展。
维护入口见 [语言资源指南](../guides/i18n.md)。
