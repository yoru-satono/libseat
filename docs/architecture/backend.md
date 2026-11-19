# 后端架构

核对日期：2026-11-19；代码基线：`7a0db25`。

## 请求与分层

后端使用 Java 25、Spring Boot 4.0.6、Spring Security、Spring Data JPA、PostgreSQL 17。入口为 `com.libseat.LibseatServerApplication`。应用 context 为 `/api`，控制器映射从 `/v1` 开始。

```mermaid
flowchart LR
    Client[浏览器 / API 客户端] --> Filter[JWT Filter 与 Security]
    Filter --> Controller[8 个 Controller]
    Controller --> Service[事务 Service]
    Service --> Repository[JPA Repository / Specification]
    Repository --> DB[(PostgreSQL)]
    Service --> Mail[同步 SMTP 邮件]
    Scheduler[定时任务] --> Service
```

| 包 | 职责 |
| --- | --- |
| `controller` / `dto` | 路由、参数绑定和校验、响应 DTO；58 个方法/路径组合 |
| `service` | 预约、候补、账号、审核、座位、图书馆、通知、JWT、邮件和 Excel |
| `repository` | JPA 查询、动态筛选、悲观锁查询 |
| `entity` | 10 张表的映射和状态枚举；关联默认大量使用 LAZY |
| `common` | Result、ErrorCode、Pages、AccountPolicy、BusinessTime、BookingLocks |
| `security` / `config` | JWT、权限、CORS、BCrypt、时钟和调度开关 |
| `scheduler` | 分批发现到期对象并调用逐项事务处理 |

源码统一位于 `backend/src/main/java/com/libseat`；数据库结构见[数据库参考](../reference/database.md)。

## 鉴权与响应

JwtAuthenticationFilter 验签，拒绝 refresh token 作为 access token，通过用户 ID 读取数据库，检查账号并从当前数据库角色构造 SecurityContext；角色变更不完全依赖 JWT 中旧 role claim。

SecurityConfig 公开七个认证入口及 GET 座位/图书馆；logout 仍需认证。座位 POST/PUT/DELETE 和全部 `/v1/admin/**` 仅 ADMIN，其他接口需登录。没有 session，禁用 CSRF；CORS 只允许 `http://localhost:[*]`，允许常见方法与凭据。同域 Nginx 代理适合当前部署。

Result 包含 code、message、data、timestamp，成功码 00000。过滤器鉴权错误与 ControllerAdvice 处理的异常通常仍为 HTTP 200；Excel 成功直接返回字节。错误、schema 和调用约定以[接口契约](../reference/api.md)为准。

## 事务和锁

预约写入使用 Spring 事务，BookingLocks 先锁用户再锁座位并刷新实体；同一用户的额度写入与同一座位的冲突检查由此串行化。修改已有预约时再刷新该预约的悲观写锁，签退、续约、取消、调度共享这一入口。

候补加入、取消和转换按用户→座位顺序；通知队列主要以座位锁串行，过期处理采用座位→候补记录。释放前 flush 预约或候补状态，随后在相同事务中计算下一位。ReservationService 与 WaitlistService 相互调用，其中到 ReservationService 的注入使用 `@Lazy` 解除依赖环。

审批先锁申请人，再以 PESSIMISTIC_WRITE 刷新申请，锁后再次检查 PENDING；邮件令牌消费先锁用户、刷新用户和令牌、再次验证有效性。改邮箱也先锁用户。不要将这些保障推广到所有服务：管理员直接编辑用户、创建资料修改申请等入口没有同样的显式锁协议，待验证风险见[已知问题](../reference/known-issues.md)。

大多数 Service 声明只读事务，写方法单独标注 `@Transactional`。AuthService.login 使用 `noRollbackFor=BusinessException.class` 保留失败计数和锁定通知，且 UserRepository.findByUserNo 本身带 PESSIMISTIC_WRITE 锁，不能只看 Service 中有无 lockById 判断登录是否加锁。Notification 与审计通常在业务事务内写库。

邮件通过 JavaMailSender 同步发送，不使用消息队列或 outbox；SMTP 外部副作用与数据库提交不能保证原子一致。邮件故障可导致业务事务回滚，邮件已发出后数据库失败仍可能出现不可用链接。

## 时间和调度

BusinessTime 依赖 Clock Bean，默认 Asia/Shanghai；服务测试可替换 Clock。预约使用 LocalDate/LocalTime，动作时间采用 OffsetDateTime 并截断至微秒；JWT 过期判断使用系统毫秒时间。Result.timestamp 使用独立的系统 OffsetDateTime，不应据此推断业务时钟测试时间。

ReservationScheduler 每 5 分钟处理预约、每分钟处理候补、每天 03:00 清理已过期且未使用的邮件令牌。前两类先读取 ID，再逐项调用事务服务并捕获日志，单条失败不阻断后续。`app.scheduling.enabled=false` 关闭全部调度。状态边界与延迟见[业务规则](../reference/business-rules.md)。

## 持久化与运行

Hibernate `ddl-auto=none`，没有 Flyway/Liquibase；空库初始化与已有库升级分别由 SQL 和人工操作完成。数据库约束没有时间区间排他约束，API 冲突保证依赖所有写入遵守锁协议；直接 SQL 写入需要自行保持一致性。

Spring 默认 Open EntityManager in View 仍启用，部分 DTO 映射会读取 LAZY 关联；不要在不了解调用路径时关闭它。分页上限 100；导出只取前 5001 条检测是否超过 5000，再用 Apache POI 内存生成 XLSX。

开发 profile 可自动启动 Compose，但[首次启动指南](../guides/getting-started.md)采用手动基础设施加显式禁用自动管理。镜像采用 Maven/JDK 25 构建、Temurin 25 JRE 运行，运行用户为 libseat。配置与部署限制见[配置参考](../reference/configuration.md)、[部署指南](../guides/deployment.md)。

## 验证入口

Service / Controller 单元测试、RepositoryTestBase 的仓储测试，以及独立提交事务的 BookingWorkflowIntegrationTest、BusinessErrorRegressionIntegrationTest 分别覆盖规则、契约与并发流程。运行方式及隔离要求见[测试指南](../guides/testing.md)。
