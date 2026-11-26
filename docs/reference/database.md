# 数据库参考

2026-11-26 补充核对：新增同用户同字段 PENDING 部分唯一索引。本轮按空库重建交付，不提供历史数据迁移。

核对日期：2026-11-25；业务基线：`7a0db25`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。本文的 10 张表、9 个 ENUM、初始化和业务升级脚本均仅指业务库。PostgreSQL 17，结构依据 [01_schema.sql](../../backend/sql/init/01_schema.sql)，开发数据依据 [02_seed.sql](../../backend/sql/init/02_seed.sql)，ORM 映射位于 `backend/src/main/java/com/libseat/entity`。

## 业务库与分析库边界

V1 演示业务源、分析库和 Airflow 元数据库是三个独立数据库；分析关系不计入下文 10 张业务表，也不由业务 JPA 自动建表。数据平台仅采集六张业务表的列级白名单，不采集认证令牌、密码散列或完整个人资料。

分析库已实现 ods / meta / dim / dwd / dws / ads；M0 的 m0 schema 仅在临时验证库，rt 未创建。M1/M2/M3 的初始化分别追加迁移版本 1/2/3，在 meta.schema_migrations 检查版本和校验和，不能用业务 20261119_api_fixes.sql 升级分析库，也不能用分析 init 代替业务 SQL。

分析初始化 owner、采集、建模、编排与只读服务角色分离；ods 保存最新态，不是完整源历史，模型通过工作 schema 原子发布。完整关系、粒度、快照能力和角色边界见[数据架构](../../data-platform/docs/architecture.md)、[M2 协议](../../data-platform/docs/m2-modeling.md)和[M3 协议](../../data-platform/docs/m3-orchestration.md)。

## 表与关系

| 表 | 主键 | 核心字段与关系 |
| --- | --- | --- |
| libraries | library_id UUID | name、address、logo_url、created_at；被 seats、system_rules 引用 |
| users | user_id UUID | user_no、real_name、password_hash、email/pending_email、phone、department、role/status、失败/爽约计数、限制截止、验证/登录/创建/更新时间 |
| email_tokens | token_id UUID | user_id、唯一 token CHAR(64)、type、target_email、expires_at、used_at、created_at；删除用户时级联删除 |
| seats | seat_id UUID | library_id、seat_no、floor、area、设备布尔值、status、pos_x/y、qr_token、时间戳 |
| reservations | reservation_id UUID | user_id、seat_id、date、start_time/end_time、status、parent_id 自关联、checkin_at、cancelled_at、cancel_reason、completed_at、时间戳 |
| waitlists | waitlist_id UUID | user_id、seat_id、date、原时段、status、offered_start_time/end_time、notified_at、expires_at、created_at |
| system_rules | rule_id BIGINT identity | 可空 library_id、十项规则参数、updated_by、updated_at；library_id 为 null 表示全局 |
| user_change_requests | request_id UUID | user_id、field_name、old_value/new_value、status、handled_by、handle_note、created_at/handled_at |
| notifications | notification_id UUID | user_id、type、title、content、related_id、is_read、read_at、created_at；删除用户时级联删除 |
| audit_logs | log_id BIGINT identity | admin_id、action_type、target_type/id、detail JSONB、ip_address、created_at |

UUID 主键在 SQL 有 gen_random_uuid() 默认值，应用实体也通过 JPA UUID 策略生成。时间戳为 TIMESTAMPTZ，预约日期/起止为 DATE/TIME。前端 posX/posY 对应 NUMERIC(7,2)，而非整数网格。

```mermaid
erDiagram
    libraries ||--o{ seats : contains
    libraries o|--o| system_rules : overrides
    users ||--o{ reservations : owns
    seats ||--o{ reservations : booked
    reservations o|--o{ reservations : parent
    users ||--o{ waitlists : joins
    seats ||--o{ waitlists : queued
    users ||--o{ email_tokens : verifies
    users ||--o{ user_change_requests : applies
    users ||--o{ notifications : receives
    users ||--o{ audit_logs : administers
```

## 约束与索引

user_no、email、email token 全局唯一；座位 `(library_id, seat_no)` 联合唯一，qr_token 唯一但数据库允许 null。馆级规则 library_id 唯一；PostgreSQL 普通 UNIQUE 允许多条 null，因此数据库本身没有约束“全局规则恰好一条”。馆名当前没有 SQL UNIQUE，服务先查询再创建/改名。

reservations 的用户/日期/时段、座位/日期/时段和状态/日期分别建索引；waitlists 索引覆盖座位/日期/开始/状态/创建；seats 覆盖馆/楼层/区域/状态；notifications 覆盖用户/已读/创建；申请、令牌和审计也有查询索引。

user_change_requests 的 uq_user_change_requests_pending 是 (user_id, field_name) 在 status='PENDING' 下的部分唯一索引；不同字段或不同用户互不限制，APPROVED/REJECTED 历史记录可重复。数据库直接写入也不能生成同字段重复待审。

数据库仍没有排他区间约束、开始早于结束 CHECK 或候补去重唯一约束。对应职责由 API 校验与事务锁承担，直接 SQL 导入不具备同样保护。不要用数据库架构图推断所有业务不变量都由 SQL 保证。

users、seats、reservations、system_rules 有 set_updated_at 触发器。多数历史业务记录外键不级联删除；服务禁止删除有任何预约/候补历史的座位，禁止删除仍有座位或馆级规则的馆，优先停用。

## 枚举与业务字段

共 9 个 PostgreSQL ENUM：user_role、user_status、seat_area、seat_status_t、reservation_status、waitlist_status、token_type、change_req_status、notification_type。公开枚举值见[接口契约](api.md#枚举)；token_type 为 ACTIVATION/PASSWORD_RESET/EMAIL_CHANGE。

- `completed_at` 表达实际完成，不能通过改写原 end_time 代替；每日额度以完成时间截断。
- `parent_id` 串联续约记录，不将续约覆盖到同一行。
- `offered_*` 区别候补原始意向和本次实际提供范围；截止时间取 expires_at。
- `target_email` 固定每个换邮箱令牌的目标，必须匹配 users.pending_email。
- `status` 与 `locked_until` / `suspended_until` 是独立限制，显式状态不会自动随日期解除。
- audit_logs 由应用追加，没有数据库触发器自动捕获全部写入；通知 related_id 只是关联标识，不是到任意表的外键。

规则含义及额度计算见[业务规则](business-rules.md)。

## 初始化与升级

Compose 将 `backend/sql/init` 挂载至 PostgreSQL 的 `/docker-entrypoint-initdb.d`，仅在数据目录为空时按文件名执行。01_schema 创建结构并插入全局规则；02_seed 包含开发账号、一个馆、12 个座位、固定历史日期的预约/通知/令牌等材料，并插入该馆的覆盖规则。

这意味着 Compose 的 prod profile 首次启动也会导入开发种子；仓库没有独立的生产初始化流程。不要把默认部署视为已经移除开发账号的正式上线方案。

本轮修复仅通过当前 01_schema.sql 初始化全新业务库（含上述部分唯一索引），测试重建专用可丢弃数据库；不清理历史重复申请、不新增升级脚本，也不重建分析库或 Airflow 元库。既有业务卷不会因更新源码自动获得该索引，不能把旧升级脚本当作本轮升级路径。

以下保留历史 [20261119_api_fixes.sql](../../backend/sql/migrations/20261119_api_fixes.sql) 的用途说明，该脚本在 BEGIN/COMMIT 中执行：

1. 按需添加 target_email、offered_start_time、offered_end_time。
2. 作废无法确定目标邮箱的旧 EMAIL_CHANGE 未用令牌。
3. 为缺失 qr_token 的座位补令牌，为缺失 completed_at 的历史 COMPLETED 补原结束时间。
4. 为旧 NOTIFIED 补提供范围并将通知有效期收窄至最多 5 分钟；按有效馆级/全局最短时长重算 WAITING 截止。

脚本可重复执行，但不是任意旧数据库到当前结构的通用迁移器：它假设核心表和 completed_at 等既有列已存在，不重建约束或枚举，也不记录迁移版本。新库直接使用当前初始化脚本；不要对已有库重复运行 01_schema 或 02_seed。

历史备份、执行和失败恢复命令见[部署指南](../guides/deployment.md#数据库升级与备份)。本轮明确不迁移旧数据；重建仅适用于已确认可丢弃的专用业务库，不将删卷作为保留历史数据的升级方式。

## 开发数据与测试

开发种子基准日期为 2026-05-08，注释中的“今天/明天”不是动态日期。调度开启后旧 ACTIVE 记录可能变为 NO_SHOW，固定激活令牌也可能过期或被清理。不要将开发通知中的旧时限当作当前规则。

Testcontainers 只导入 schema，各测试自行建数据；真实 API 和浏览器测试依赖开发种子账号且可能持续改变目标库。隔离与清理见[测试指南](../guides/testing.md)。
