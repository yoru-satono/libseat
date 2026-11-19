# 当前已知错误与验证结果

检查日期：2026-11-19。业务代码基线：`ff18ef7`。

本轮审查提出的 8 项程序风险均已复现，状态均为**已确认、未修复**。另有依赖兼容性告警 W01，已于 2026-11-19 修复并验证。

## 错误清单

| 编号 | 优先级 | 错误 | 触发条件与实际影响 | 验证方式 |
| --- | --- | --- | --- | --- |
| E01 | P1 | 激活令牌可以解除管理员封禁 | 账户已被设为 `LOCKED`，仍有未使用、未过期的激活令牌。激活接口无条件将状态改成 `ACTIVE`，封禁被覆盖。 | 真实 PostgreSQL：封禁状态被持久化覆盖为 `ACTIVE`。 |
| E02 | P2 | 取消候补通知后队列不继续轮转 | 第一名已收到空位通知后取消，记录被直接设为 `EXPIRED`，未通知下一名；定时任务也不扫描该记录。 | 真实 PostgreSQL：取消后推进时间 6 分钟并执行调度，下一名仍为 `WAITING`，通知数为 0，座位仍空闲。 |
| E03 | P2 | 预约结束后仍可签到，逃避爽约 | 签到宽限期长于预约时长时，只判断签到窗口，没有判断预约是否结束。 | 真实 PostgreSQL：10:00–10:15 的预约在 10:20 签到成功；宽限期为 30 分钟。随后到期处理得到 `COMPLETED`，爽约计数为 0。 |
| E04 | P2 | 图书馆规则请求乱序会保存错馆数据 | 从 A 馆切换到 B 馆，A 馆请求较晚返回，覆盖 B 馆表单；保存使用当前 B 馆 ID 和 A 馆规则。 | Vue 组件：先返回 B 馆、再返回 A 馆；捕获保存请求，目标为 B 馆，最短时长为 A 馆的 30 分钟，B 馆原值为 45 分钟。 |
| E05 | P2 | 移动端日期筛选必然发送不完整时段 | 移动端筛选弹窗有日期，没有开始、结束时间。选择日期后查询被后端拒绝，前端空 `catch` 隐藏错误。 | Vue 组件确认无时间输入且请求只带日期；真实后端服务确认该参数组合返回 `PARAM_INVALID`。 |
| E06 | P2 | 修改预约时段后仍被强制候补 | 打开被占用时段的座位后修改日期或时间，按钮仍依据旧的 `availableForPeriod=false` 或旧冲突标记显示候补，无法直接提交新时段预约。 | Vue 组件：将日期和时间改为另一时段，仍无“确认预约”按钮；点击候补调用新时段的候补接口，未调用预约或可用性查询。 |
| E07 | P2 | 同一资料修改申请可被并发重复审核 | 两个事务同时读到 `PENDING`，一个批准、一个拒绝；缺少锁、版本字段或条件更新。 | 真实 PostgreSQL，重复 3 次：两次审核都成功提交，最终申请为 `REJECTED`，用户姓名却已改成批准后的值，并生成两条审核日志。 |
| E08 | P2 | 同一重置密码令牌可被并发重复使用 | 两个事务同时读到 `used_at IS NULL`；校验和消费没有并发保护。 | 真实 PostgreSQL，重复 3 次：同一令牌的两个请求均成功提交，第二个密码生效。 |

## 代码位置

- E01：[AuthService.activate](../backend/src/main/java/com/libseat/service/AuthService.java#L75)，主要问题为第 82 行无条件设置 `ACTIVE`。
- E02：[WaitlistService.cancelWaitlist](../backend/src/main/java/com/libseat/service/WaitlistService.java#L85) 与 [ReservationScheduler.processWaitlists](../backend/src/main/java/com/libseat/scheduler/ReservationScheduler.java#L27)。
- E03：[ReservationService.checkIn](../backend/src/main/java/com/libseat/service/ReservationService.java#L183) 与第 271 行开始的 `canCheckin`。
- E04：[SystemRulesPage.load](../frontend/src/pages/admin/SystemRulesPage.vue#L27) 与第 51 行开始的 `save`。
- E05：[移动端筛选弹窗](../frontend/src/pages/user/SeatsPage.vue#L191)、第 66 行的空 `catch`、[SeatService.listSeats](../backend/src/main/java/com/libseat/service/SeatService.java#L42)。
- E06：[ReserveModal 按钮条件](../frontend/src/components/reservations/ReserveModal.vue#L99)。日期、时间变化没有重置旧冲突状态或重新判断可用性。
- E07：[AdminService.handleChangeRequest](../backend/src/main/java/com/libseat/service/AdminService.java#L166)、[UserChangeRequestRepository](../backend/src/main/java/com/libseat/repository/UserChangeRequestRepository.java)、[UserChangeRequest](../backend/src/main/java/com/libseat/entity/UserChangeRequest.java)。
- E08：[AuthService.resetPassword](../backend/src/main/java/com/libseat/service/AuthService.java#L160)、[EmailTokenRepository.findByToken](../backend/src/main/java/com/libseat/repository/EmailTokenRepository.java#L18)、[EmailToken](../backend/src/main/java/com/libseat/entity/EmailToken.java)。

## 验证细节

### 数据库与并发

使用 Testcontainers 创建独立的 PostgreSQL 17 容器，加载仓库的 `01_schema.sql`，启动实际 Spring 应用并调用其事务代理服务。所有验证用户、令牌、申请、座位均在临时数据库内创建；验证完成后关闭应用并移除数据库容器。未访问现有业务数据库。

E07、E08 使用两个工作线程、两个独立 PostgreSQL 连接和真实提交事务。验证器在实际仓库查询返回后设置屏障，使两个请求都读取到同一未处理状态，再控制第一个事务先提交、第二个事务随后继续。没有模拟查询结果或修改业务判断。验证同时确认连接 ID 不同，事务隔离级别为 `READ COMMITTED`。

- E07、E08 各重复 3 次，均复现。
- 对照检查：E07 在处理完成后顺序重复审核，返回 `PARAM_INVALID`；E08 顺序重复使用令牌，返回 `TOKEN_INVALID`。因此缺陷发生在并发窗口，而非顺序重复调用。
- 数据库验证共完成 10 个场景：E01、E02、E03、E05 后端各 1 次，E07、E08 各 3 次。

### 前端

使用仓库实际 Vue 组件、Vue Test Utils 和 Vitest。接口响应由验证器控制，模态框与按钮使用轻量替身；组件业务逻辑、输入事件、请求参数均来自实际代码。

本轮新增 3 个临时诊断场景，分别验证 E04、E05、E06。连同已有测试共执行 85 项，全部通过。**诊断场景的断言用于确认错误确实存在，通过不代表这 3 个错误已修复。**

### 本地验证材料

临时材料存放在已忽略的构建、覆盖率目录，未加入常规测试套件；清理构建目录会删除这些材料。

- 数据库验证器：`backend/target/risk-verification/RiskVerification.java`
- 数据库运行结果：`backend/target/risk-verification/database-verification.log`
- 前端诊断场景：`frontend/coverage/risk-verification/verification.spec.ts`
- 前端运行结果：`frontend/coverage/risk-verification/frontend-verification.log`

## 依赖兼容性告警 W01（已修复）

修复前，`pnpm peers check` 返回退出码 1。项目安装 Vite `8.0.12`，而开发工具的传递依赖声明不覆盖 Vite 8：

- `vite-plugin-inspect@11.3.3` 声明 `vite: ^6.0.0 || ^7.0.0-0`。
- `vite-dev-rpc@1.1.0` 声明的最高主版本为 `^7.0.0-0`。

修复保留 Vite `8.0.12`，将 `vite-plugin-vue-devtools` 从 `8.1.2` 升至 `8.2.1`，更新其传递依赖 `vite-plugin-inspect` 至 `11.4.1`、`vite-dev-rpc` 至 `2.0.0`。当前依赖均声明兼容 Vite 8，已更新 `package.json` 和 pnpm 锁文件，无需覆盖或忽略 peer 检查。

验证结果：

- `pnpm peers check`：退出码 0，`No peer dependency issues found`。
- `pnpm install --frozen-lockfile --strict-peer-dependencies`：通过。
- `pnpm run build`：类型检查和生产构建通过。
- `pnpm run test --run`：已有 82 项测试全部通过。
- `docker compose --env-file backend/.env.example --profile prod build frontend`：Node 22 Alpine 环境的依赖安装与镜像构建通过。
- Chromium 实际开发服务器：登录页正常渲染；Vue DevTools 展示实际应用组件树；资源面板通过服务端 RPC 返回项目图标；独立 DevTools 页面连接正常；Vue 单文件组件修改后热更新成功，页面未重载；无控制台错误和未捕获异常。

浏览器验证材料位于已忽略目录：`frontend/coverage/vite8-verification/runtime-check.mjs`、`frontend/coverage/vite8-runtime-check.log`。

以上 8 项业务错误仍未修复；W01 已关闭。
