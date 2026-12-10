# 已知问题与验证边界

当前行为核对：2026-12-10，依据本次工作区源码；下列旧基线标识和日期仅用于追溯。

文档核对日期：2026-11-26；业务基线：`7a0db25`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。D01、D02 本轮已修复并复测，实际命令和范围见[测试记录](../archive/reports/testing-history.md#2026-11-26-一致性修复验证)。下文仍保留修复前 2026-11-19 的探针和部署观测，不改写其历史日期。以下编号与历史 A01–A22 / E01–E08 分开。

## 已修复的程序问题

### D01：更新接口接受空名称和空座位号

状态：2026-11-26 已修复。更新服务对非 null 名称/座位号按 String.isBlank() 拒绝空串、纯空白；null/省略字段仍支持局部更新。真实 API 已验证拒绝后原值不变。位置：[UpdateSeatRequest](../../backend/src/main/java/com/libseat/dto/seat/UpdateSeatRequest.java)、[UpdateLibraryRequest](../../backend/src/main/java/com/libseat/dto/library/UpdateLibraryRequest.java)及 SeatService / LibraryService。

修复前，两份更新 DTO 对 seatNo/name 只有最大长度校验，没有非空白校验，服务对非 null 字段直接赋值。2026-11-19 在独立 PostgreSQL 17 环境中先创建合法馆和座位，分别请求：

```http
PUT /api/v1/seats/{seatId}
{"seatNo":""}

PUT /api/v1/admin/libraries/{id}
{"name":""}
```

修复前两者均返回 00000，回读字段为空字符串，管理员可以形成无可见名称/编号的记录，与创建接口的 NotBlank 要求不一致。本轮已覆盖空串、纯空白拒绝和正常局部更新，未把可选更新字段改成必填。

### D02：并发提交可绕过同字段待审申请去重

状态：2026-11-26 已修复。提交先锁定并刷新申请人，再检查同字段待审；空库初始化增加 uq_user_change_requests_pending 部分唯一索引。三轮各五个真实并发请求均恰好一次成功、四次 A0400；处理后重提和数据库绕过服务写入的约束也已验证。本轮不迁移旧数据，使用新初始化的专用测试库验收。位置：[UserService.createChangeRequest](../../backend/src/main/java/com/libseat/service/UserService.java)、[申请仓储](../../backend/src/main/java/com/libseat/repository/UserChangeRequestRepository.java)、[申请表结构](../../backend/sql/init/01_schema.sql)。

修复前，服务按“查询是否存在 PENDING → 保存新申请”处理，没有锁定申请人，数据库也没有 `(user_id, field_name)` 在 PENDING 下的唯一约束。对同一新建 ACTIVE 用户，用屏障同时发起 5 次 POST /users/me/change-requests，fieldName 均为 department，得到 4 次 00000、1 次 A0400；随后本人列表确认 4 条同字段 PENDING。

修复前影响：重复审核、冲突值依次覆盖和多余审计。原有审核锁仅能串行决定同一申请，不能防止创建多条不同申请；本轮新增创建锁与数据库兜底，并覆盖并发创建、正常重复拒绝及处理后允许再次申请。

## 当前能力与部署限制

| 项目 | 核对结果与影响 |
| --- | --- |
| 退出与密码变更后的令牌撤销 | logout 不撤销已有 JWT，改密码/重置密码也无 tokenVersion 或黑名单；旧令牌依有效期和账号状态校验继续工作。当前文档不承诺“立即全部设备退出” |
| 自动签到提醒 | CHECKIN_REMINDER 只有枚举和开发种子通知，ReservationScheduler 没有提前提醒任务 |
| 全量管理员审计 | 当前只在用户编辑、预约取消、审核、规则变更写审计；图书馆/座位 CRUD 未统一审计 |
| 同用户跨座位重叠预约 | 冲突查询按座位，用户锁保护额度但未额外拒绝用户跨座位重叠；是否限制属于待确认产品规则，不作为已确认缺陷 |
| 生产初始化 | prod Compose 仍挂载包含公开开发账号和历史数据的 init 目录，没有独立生产种子流程 |
| 生产邮件与运行保障 | 默认 Mailpit 不投递真实邮箱；没有现成 TLS、自动重启、应用 healthcheck、自动备份或迁移编排，见部署指南 |
| 全局规则唯一性 | 普通 UNIQUE(library_id) 允许多个 null；缺少数据库级全局单例约束。静态确认约束缺口，未复现并发生成重复全局规则 |

上述行为中有已实现的设计取舍、未实现能力和待确认规则，不能统一表述为本轮新发现的业务错误。

## 当前在线分析能力边界

分析默认关闭，仅支持 online，启用后以独立只读连接读取业务库快照。连接故障、过载、超时及严重质量错误返回 C0002，不能当作空记录，也不切换至业务写连接。统计基于已保存的业务状态，记录使用分钟不代表物理在馆人数。

周报仅支持 weekly-online-v2；旧模板不再支持渲染或 PDF 导出，不转换或删除旧数据。当前功能和容量限制见[在线分析说明](../guides/online-analytics.md)及[整体验收指南](../guides/online-analytics-acceptance.md)。历史 V1 离线能力见[归档交付说明](../archive/v1-delivery.md)，不作为当前部署指引。

## 环境与验证限制

原后端 Dockerfile 在全新 Maven 构建环境执行 dependency:go-offline 时，Maven Central 对 Spring Boot parent 4.0.6 返回 HTTP 403。本机已有 Maven 缓存，独立副本执行 `mvn -o package -DskipTests` 和 `mvn -o spring-boot:run` 成功；前端原 Dockerfile 构建成功。

为继续验证部署，本轮把该独立副本构建出的 jar 放入与原 Dockerfile 运行阶段一致的临时 Temurin 25 JRE 镜像（相同非 root 用户和入口），通过独立 Compose 项目验证运行。这个结果覆盖容器运行、数据库、Nginx 和 API 代理，不能表述为原后端 Dockerfile 的全新联网源码构建已通过。未将缓存、网络设置、临时 Dockerfile 或镜像产物提交到仓库。

并发失败登录探针同时发起 5 次错误密码，5 次均 A0600，最终 failedLoginCount=0 且 lockedUntil 已设置；串行对照也正确锁定。核查发现 UserRepository.findByUserNo 带 PESSIMISTIC_WRITE，未将“并发登录计数丢失”列为已知错误。

2026-11-19 的实际执行范围见[测试指南](../archive/reports/testing-history.md#本轮文档验收)；历史修复和当时测试结果见[归档索引](../README.md#历史材料)。
