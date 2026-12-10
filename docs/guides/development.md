# 开发指南

当前行为核对：2026-12-10，依据本次工作区源码；下列旧基线标识和日期仅用于追溯。

核对日期：2026-11-25；业务基线：`7a0db25`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。V1 功能冻结，本指南覆盖现有代码维护。

环境搭建与配置加载见[首次启动](getting-started.md)，本文说明日常修改和联调流程。

## 后端

工作目录为 `backend`，Java 包名为 `com.libseat`，Maven artifactId 为 `backend`。

```powershell
mvn compile
mvn spring-boot:run
mvn package -DskipTests
```

最后一条只打包，不执行测试，产物为 `backend/target/backend-0.0.1-SNAPSHOT.jar`。`mvn package` 默认还会执行测试，集成测试需要 Docker。完整验证命令见[测试指南](testing.md)。

请求处理按 Controller → Service → Repository 分层；新增接口同时维护 DTO、权限、业务异常和前端调用。不要把操作是否允许完全交给前端判断，预约响应中的 `can*` 是当前服务端状态快照，提交时仍需再次校验。

涉及预约与候补写入时遵守用户→座位的加锁顺序，并核对锁后刷新、事务边界与通知写入。涉及审核与邮件令牌消费时参考[后端架构](../architecture/backend.md)，不要仅根据注解推断并发安全。

数据库结构由手动 SQL 管理，`ddl-auto=none`。新库结构与已有库升级脚本分别维护在 `backend/sql/init` 与 `backend/sql/migrations`；只改实体不会自动更新数据库。

## 前端

工作目录为 `frontend`，包名为 `frontend`。使用项目固定 pnpm 和提交的锁文件：

```powershell
pnpm install --frozen-lockfile
pnpm run dev
pnpm run type-check
pnpm run build
pnpm peers check
```

`build` 同时执行类型检查和 Vite 生产构建；`build-only` 仅构建。当前没有 ESLint/Prettier 检查脚本，不应在交付记录中写“lint 已通过”。依赖确实需要调整时用 `pnpm add` / `pnpm remove` 更新 package.json 与 pnpm-lock.yaml，再检查 peer 依赖。

API 调用统一放在 `frontend/src/api`，共享响应类型在 `frontend/src/types/api.ts`；分析专用类型位于 `frontend/src/api/admin/analytics.ts`。页面通常读取 `res.data.data`。Axios 拦截器按业务 `code` 抛出 `ApiError`，文件导出还需要处理 JSON 错误，不能只看 HTTP 200。

`VITE_API_BASE_URL` 默认 `/api/v1`，在 Vite 启动/构建时读取。开发代理目标由 `VITE_API_PROXY_TARGET` 覆盖，默认 `http://localhost:8080`；自定义端口联调时修改进程环境并重启 Vite，无需另写代理配置。`VITE_DISABLE_DEVTOOLS=true` 可关闭调试浮层；这两项不修改生产 Nginx 代理。完整来源见[配置参考](../reference/configuration.md)。

## 在线分析联调

分析仅支持 online，默认关闭。启用时提供独立业务库只读身份及 ANALYTICS_URL/USER/PASSWORD，具体授权与启动顺序见[在线接入指南](online-analytics.md)。看板、AI 工具和当前周报共用 AnalyticsFacade 与 OnlineAnalyticsService；查询在同一只读快照中完成，模型调用前释放事务。

指标定义以[指标契约](../reference/analytics-metrics.md)为准。修改聚合、趋势或候补过程时同步 SQL、在线类型、接口和独立样例；验证入口见[测试指南](testing.md#在线分析验证)。

## 常见修改入口

| 变更 | 入口与配套文档 |
| --- | --- |
| 预约动作、时间窗口、额度 | ReservationService、ReservationScheduler；[业务规则](../reference/business-rules.md) |
| 候补与递补 | WaitlistService；真实事务回归测试 |
| 登录、邮件与个人信息 | AuthService、UserService、JwtService；认证相关页面与 auth store |
| 管理规则与审批 | AdminService、SystemRulesPage；馆级作用域和并发回归 |
| 座位筛选与预约弹窗 | SeatsPage、SeatFilterFields、ReserveModal；请求快照与冲突上下文 |
| 运营分析接口与页面 | AnalyticsFacade、OnlineAnalyticsService、OnlineAnalyticsPage；[接口契约](../reference/api.md#管理员运营分析) |
| 运营周报 | AiReportService、ReportContent、AiReportDocument；[当前周报指南](ai-reports.md) |
| 部署和配置 | docker-compose.yml、两个 Dockerfile、application*.yml、nginx.conf |

完整目录和设计依据见[后端架构](../architecture/backend.md)、[前端架构](../architecture/frontend.md)。

## 联调与提交

使用[接口契约](../reference/api.md)核对参数大小写、枚举、日期时间和错误码。调试邮件在 Mailpit 查看，邮件链接的域名来自 `FRONTEND_BASE_URL`。种子数据日期固定，业务验证应创建当前有效的测试数据。

按修改范围运行有意义的检查，更新对应文档，并检查 `git diff --check` 和暂存差异。不要提交 `.env`、凭据、target、dist、node_modules、测试截图或日志。根目录 [AGENTS.md](../../AGENTS.md)允许完成适用检查后本地提交；远端操作仍需用户明确要求。
