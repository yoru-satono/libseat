# 数据库参考

2026-12-07 第四阶段新增 waitlist_events 与 waitlist_collection_config，共14张业务表，原9个 PostgreSQL ENUM 不变。升级先执行 [候补过程追加迁移](../../backend/sql/migrations/20261207_waitlist_process.sql)，再执行[只读授权](../../backend/sql/analytics/01_reader.sql)。

2026-11-27 补充核对：AI5 新增 ai_reports 表和独立增量迁移；此前一致性修复的同用户同字段 PENDING 部分唯一索引，以及 AI3 的 ai_actions 表和增量迁移继续保留，见下文。

核对日期：2026-11-27；业务基线：`7a0db25`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。原业务 10 张表加 AI3 的 ai_actions 和 AI5 的 ai_reports，共 12 张表；9 个 ENUM 不变。初始化和业务升级脚本仅指业务库。PostgreSQL 17，结构依据 [01_schema.sql](../../backend/sql/init/01_schema.sql)，开发数据依据 [02_seed.sql](../../backend/sql/init/02_seed.sql)，业务 ORM 映射位于 `backend/src/main/java/com/libseat/entity`，ai_actions 和 ai_reports 使用 JdbcTemplate 管理。

## 业务库与分析库边界

V1 演示业务源、分析库和 Airflow 元数据库是三个独立数据库；分析关系不计入业务表，也不由业务 JPA 自动建表。数据平台仅采集六张业务表的列级白名单，不采集认证令牌、密码散列或完整个人资料；AI3 操作表和 AI5 报告表不进入采集范围。

分析库已实现 ods / meta / dim / dwd / dws / ads；M0 的 m0 schema 仅在临时验证库，rt 未创建。M1/M2/M3 的初始化分别追加迁移版本 1/2/3，在 meta.schema_migrations 检查版本和校验和，不能用业务 20261119_api_fixes.sql 升级分析库，也不能用分析 init 代替业务 SQL。

分析初始化 owner、采集、建模、编排与只读服务角色分离；ods 保存最新态，不是完整源历史，模型通过工作 schema 原子发布。完整关系、粒度、快照能力和角色边界见[数据架构](../../data-platform/docs/architecture.md)、[M2 协议](../../data-platform/docs/m2-modeling.md)和[M3 协议](../../data-platform/docs/m3-orchestration.md)。

## 表与关系

| 表 | 主键 | 核心字段与关系 |
| --- | --- | --- |
| libraries | library_id UUID | name、address、logo_url、created_at；被 seats、system_rules 引用 |
| users | user_id UUID | user_no、real_name、password_hash、email/pending_email、phone、department、preferred_locale、role/status、失败/爽约计数、限制截止、验证/登录/创建/更新时间 |
| email_tokens | token_id UUID | user_id、唯一 token CHAR(64)、type、target_email、expires_at、used_at、created_at；删除用户时级联删除 |
| seats | seat_id UUID | library_id、seat_no、floor、area、设备布尔值、status、pos_x/y、qr_token、时间戳 |
| reservations | reservation_id UUID | user_id、seat_id、date、start_time/end_time、status、parent_id 自关联、checkin_at、cancelled_at、cancel_reason、completed_at、时间戳 |
| waitlists | waitlist_id UUID | user_id、seat_id、date、原时段、status、offered_start_time/end_time、notified_at、expires_at、created_at |
| waitlist_events | event_id UUID | waitlist_id 级联删除、occurred_at、from_status/to_status、event_type、terminal_reason、适用通知时段与截止、reservation_id、conversion_source；JPA 实体；创建/终结部分唯一索引 |
| waitlist_collection_config | singleton boolean | 唯一 true 行、started_at；初始化及升级一次保存，重跑不重置；JDBC 只读覆盖查询 |
| system_rules | rule_id BIGINT identity | 可空 library_id、十项规则参数、updated_by、updated_at；library_id 为 null 表示全局 |
| user_change_requests | request_id UUID | user_id、field_name、old_value/new_value、status、handled_by、handle_note、created_at/handled_at |
| notifications | notification_id UUID | user_id、type、title、content、related_id、is_read、read_at、created_at；删除用户时级联删除 |
| audit_logs | log_id BIGINT identity | admin_id、action_type、target_type/id、detail JSONB、ip_address、created_at |
| ai_actions | action_id UUID | owner_id、conversation/source 关联、action_type/status、administrator、固定 target/hash、result/error、created_at/expires_at/completed_at |
| ai_reports | report_id UUID | owner_id、request_id、query/filter_hash、status、locale、document/selection JSONB、provider/model、提示词/模板版本、用量/耗时、失败原因及创建/完成时间；删除用户时级联删除 |

原业务表的 UUID 主键在 SQL 有 gen_random_uuid() 默认值，应用实体也通过 JPA UUID 策略生成；ai_actions 和 ai_reports 的主键由应用显式生成。时间戳为 TIMESTAMPTZ，预约日期/起止为 DATE/TIME。前端 posX/posY 对应 NUMERIC(7,2)，而非整数网格。

```mermaid
erDiagram
    libraries ||--o{ seats : contains
    libraries o|--o| system_rules : overrides
    users ||--o{ reservations : owns
    seats ||--o{ reservations : booked
    reservations o|--o{ reservations : parent
    users ||--o{ waitlists : joins
    seats ||--o{ waitlists : queued
    waitlists ||--o{ waitlist_events : records
    reservations o|--o{ waitlist_events : converts
    users ||--o{ email_tokens : verifies
    users ||--o{ user_change_requests : applies
    users ||--o{ notifications : receives
    users ||--o{ audit_logs : administers
    users ||--o{ ai_actions : confirms
    users ||--o{ ai_reports : generates
```

## 约束与索引

user_no、email、email token 全局唯一；座位 `(library_id, seat_no)` 联合唯一，qr_token 唯一但数据库允许 null。馆级规则 library_id 唯一；PostgreSQL 普通 UNIQUE 允许多条 null，因此数据库本身没有约束“全局规则恰好一条”。馆名当前没有 SQL UNIQUE，服务先查询再创建/改名。

reservations 的用户/日期/时段、座位/日期/时段和状态/日期分别建索引；waitlists 索引覆盖座位/日期/开始/状态/创建；seats 覆盖馆/楼层/区域/状态；notifications 覆盖用户/已读/创建；申请、令牌和审计也有查询索引。

user_change_requests 的 uq_user_change_requests_pending 是 (user_id, field_name) 在 status='PENDING' 下的部分唯一索引；不同字段或不同用户互不限制，APPROVED/REJECTED 历史记录可重复。数据库直接写入也不能生成同字段重复待审。

数据库仍没有排他区间约束、开始早于结束 CHECK 或候补去重唯一约束。对应职责由 API 校验与事务锁承担，直接 SQL 导入不具备同样保护。不要用数据库架构图推断所有业务不变量都由 SQL 保证。

users、seats、reservations、system_rules 有 set_updated_at 触发器。多数历史业务记录外键不级联删除；服务禁止删除有任何预约/候补历史的座位，禁止删除仍有座位或馆级规则的馆，优先停用。

## 枚举与业务字段

AI3 的 `ai_actions` 以 action_id UUID 为主键，owner_id 外键引用 users；conversation_id、source_request_id、source_result_id 记录来源关联。action_type/status 为带 CHECK 的 VARCHAR，administrator 保存准备时的访问范围；target JSONB 与 target_hash 保存固定目标，result/error JSONB 保存回执或拒绝原因，三个 TIMESTAMPTZ 保存创建、到期和结束时间。成功状态必须有 result，其他状态不得有 result；expires_at 必须晚于 created_at。

`uq_ai_actions_pending` 对 (owner_id, conversation_id) 的 PENDING 部分唯一；`idx_ai_actions_conversation` 支持本人会话历史。状态机、不可变参数及归属限制由服务落实，数据库不自动执行预约业务或清理历史。该表使用现有业务连接，和原预约写入同事务。

AI5 的 `ai_reports` 以 report_id UUID 为主键，owner_id 外键引用 users 并在删除用户时级联删除。query JSONB 保存规范化筛选及请求标识，filter_hash 保存校验摘要；document JSONB 保存生成时的分析事实、趋势、发布批次和格式化指标，selection JSONB 保存经过核验的模型选择。provider/model、prompt_version/template_version 和用量/耗时支持复核；failure_code/failure_message 只保存安全错误原因，不保存密钥或模型原文。

报告 status 使用带 CHECK 的 VARCHAR，接受 GENERATING、READY、FAILED；READY 要求 document、selection 和 completed_at 非空。UNIQUE(owner_id, request_id) 约束请求幂等，`uq_ai_reports_generating` 对每个 owner_id 的 GENERATING 部分唯一，`idx_ai_reports_owner_created` 支持按创建时间倒序读取本人历史。完整状态转换、当前管理员权限及报告归属由服务检查，数据库不自行生成摘要或 PDF。应用启动会将遗留生成任务标记为中断失败，不自动重试；报告无自动到期清理。

共 9 个 PostgreSQL ENUM：user_role、user_status、seat_area、seat_status_t、reservation_status、waitlist_status、token_type、change_req_status、notification_type。公开枚举值见[接口契约](api.md#枚举)；token_type 为 ACTIVATION/PASSWORD_RESET/EMAIL_CHANGE。

- `completed_at` 表达实际完成，不能通过改写原 end_time 代替；每日额度以完成时间截断。
- `parent_id` 串联续约记录，不将续约覆盖到同一行。
- `offered_*` 区别候补原始意向和本次实际提供范围；截止时间取 expires_at。
- `target_email` 固定每个换邮箱令牌的目标，必须匹配 users.pending_email。
- `status` 与 `locked_until` / `suspended_until` 是独立限制，显式状态不会自动随日期解除。
- audit_logs 由应用追加，没有数据库触发器自动捕获全部写入；通知 related_id 只是关联标识，不是到任意表的外键。

规则含义及额度计算见[业务规则](business-rules.md)。

## 初始化与升级

2026-12-07 在线内核追加预约 `(date, seat_id)`、非空 `parent_id` 和候补 `(date, seat_id)` 索引，空库初始化已包含；已有库使用 `backend/sql/migrations/20261207_online_analytics_indexes.sql`。该脚本采用普通建索引，须安排适当维护窗口。`backend/sql/analytics/01_reader.sql` 单独提供所需列的只读权限角色，不创建带密码账号、不自动启用在线模式；详见[在线内核指南](../guides/online-analytics-kernel.md)。

Compose 将 `backend/sql/init` 挂载至 PostgreSQL 的 `/docker-entrypoint-initdb.d`，仅在数据目录为空时按文件名执行。01_schema 创建结构并插入全局规则；02_seed 包含开发账号、一个馆、12 个座位、固定历史日期的预约/通知/令牌等材料，并插入该馆的覆盖规则。

这意味着 Compose 的 prod profile 首次启动也会导入开发种子；仓库没有独立的生产初始化流程。不要把默认部署视为已经移除开发账号的正式上线方案。

此前一致性修复仅通过 01_schema.sql 初始化全新业务库（含待审申请部分唯一索引），不清理历史重复申请；既有业务卷不会因更新源码自动获得该索引。AI3 新增的 [20261126_ai_actions.sql](../../backend/sql/migrations/20261126_ai_actions.sql) 则为已有当前业务库添加操作表和索引，不处理旧申请、不改写原预约或账号，也不升级分析库或 Airflow 元库；执行步骤见 [AI3 使用说明](../guides/ai-actions.md#升级已有业务库)。

AI5 的 [20261127_ai_reports.sql](../../backend/sql/migrations/20261127_ai_reports.sql) 为已有当前业务库新增报告表及索引，可重复执行并保留已有报告；新空库的 01_schema.sql 已包含同一结构。该迁移同样只用于业务库，不修改分析发布或知识索引；先备份，再按 [AI5 升级说明](../guides/ai-reports.md#升级与启动)执行并重启应用，不会随启动自动迁移。

中英文适配的 [20261201_i18n.sql](../../backend/sql/migrations/20261201_i18n.sql) 在已有业务库中增加 `users.preferred_locale` 和 `ai_reports.locale`。旧账号为 null，旧报告默认 `zh-CN`。脚本在事务内执行，可重复运行。分析库和知识库表结构沿用原有约定。

以下保留历史 [20261119_api_fixes.sql](../../backend/sql/migrations/20261119_api_fixes.sql) 的用途说明，该脚本在 BEGIN/COMMIT 中执行：

1. 按需添加 target_email、offered_start_time、offered_end_time。
2. 作废无法确定目标邮箱的旧 EMAIL_CHANGE 未用令牌。
3. 为缺失 qr_token 的座位补令牌，为缺失 completed_at 的历史 COMPLETED 补原结束时间。
4. 为旧 NOTIFIED 补提供范围并将通知有效期收窄至最多 5 分钟；按有效馆级/全局最短时长重算 WAITING 截止。

脚本可重复执行，但不是任意旧数据库到当前结构的通用迁移器：它假设核心表和 completed_at 等既有列已存在，不重建约束或枚举，也不记录迁移版本。新库直接使用当前初始化脚本；不要对已有库重复运行 01_schema 或 02_seed。

历史备份、执行和失败恢复命令见[部署指南](../guides/deployment.md#数据库升级与备份)。AI3 迁移只新增结构、保留既有数据；重建仅适用于已确认可丢弃的专用业务库，不将删卷作为保留历史数据的升级方式。

## 开发数据与测试

开发种子基准日期为 2026-05-08，注释中的“今天/明天”不是动态日期。调度开启后旧 ACTIVE 记录可能变为 NO_SHOW，固定激活令牌也可能过期或被清理。不要将开发通知中的旧时限当作当前规则。

Testcontainers 只导入 schema，各测试自行建数据；真实 API 和浏览器测试依赖开发种子账号且可能持续改变目标库。隔离与清理见[测试指南](../guides/testing.md)。

## 2026-12-02 阅读时本地化增量

部署前备份并执行 `backend/sql/migrations/20261202_i18n_read_time.sql`；该迁移可重复执行，新库初始化已同步。notifications 新增可空 template_id（VARCHAR(80)）和 template_args（JSONB），reservations 新增可空 cancel_reason_type（VARCHAR(32)，USER / ADMIN / CHECKOUT_UNUSED_RENEWAL）。不回填旧文本，数据平台字段白名单保持不变。

通知接口沿用 title/content，按请求语言渲染可识别的新模板。用户和管理员预约响应增加可空 cancelReasonType，系统 cancelReason 按请求语言生成，用户输入保持原文。Excel 使用相同投影。AI 回执 error JSON 增量保存内部模板和参数，公开错误仍为 code/message/reason/details，读取不重写原始错误证据；旧记录、未知模板和缺参回退原文。接口业务分支不得解析 message。

## 候补过程持久化（第四阶段）

waitlist_events 的 event_type 使用受 CHECK 约束的文本 CREATED/NOTIFIED/TERMINATED，from_status/to_status 沿用候补状态名字但不增加状态枚举。终结原因区分 CANCELLED、WAIT_EXPIRED、OFFER_EXPIRED、INELIGIBLE、CONVERTED；转换来源 WAITLIST_CONFIRM/RESERVATION_MATCH。NOTIFIED 必须有实际通知时段和截止；同一候补允许多次通知，创建和终结各最多一条，由部分唯一索引保证。删除候补时事件级联删除，删除关联预约时事件预约引用置空。

记录服务只参加现有业务事务，不新增锁或外部调用，写失败整体回滚。旧候补无创建事件则过程不完整，即便后续真实通知或终结也不能进入完整过程指标；不存在原因回填。采集起点是持久配置，不是最早事件时间；迁移以事务创建结构并仅在首次插入起点。分析身份只读允许字段，不能修改事件或覆盖配置。

## 第五阶段分析下钻权限

无新增业务表、状态或结构迁移。现有第四阶段库仅重跑最新版分析只读授权脚本，再更新应用。新增列级读取覆盖座位编号、候补通知与提供时段、事件前后状态、通知截止和关联预约；不授予姓名、学工号、邮箱、QR 或写权限。业务账号和用户信息表结构不变。新业务列表使用独立分析只读连接，仅返回业务记录；原管理员预约段列表及其导出接口保持原语义。
