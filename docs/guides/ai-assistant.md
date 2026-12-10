# AI 业务查询助手

更新日期：2026-11-26。AI0 提供基础聊天，AI1 增加只读业务查询，AI2 增加带来源及角色权限的规则知识库，AI3 增加用户点击确认后的本人预约和取消。知识库启动和资料同步见 [AI2 使用说明](ai-knowledge.md)，确认流程及已有业务库迁移见 [AI3 使用说明](ai-actions.md)。签到、签退、续约和候补操作继续使用现有页面。

## 启用

AI4 的管理员运营助手使用独立入口 `/admin/ai`，读取在线业务库只读快照中的分析指标，见 [AI4 使用说明](ai-analytics.md)。个人会话不会注册运营工具。

后端使用 Java 25、Spring Boot 4.0.6、Spring AI 2.0.3。采用 DeepSeek/Google GenAI 原生模块和 `spring-ai-client-chat` 显式创建所选客户端，避免功能关闭时触发模型自动配置。Gemini 默认 `gemini-3.5-flash-lite`，选择规则和最小配置见[模型接入说明](ai-models.md)。2.1.0 依赖 Spring Framework 7.1，本阶段保留现有 Boot 的 7.0 依赖线。

先按[首次启动](getting-started.md)准备业务数据库和应用。在启动后端的 PowerShell 终端设置：

```powershell
$env:DEEPSEEK_API_KEY = Read-Host 'DeepSeek API Key' -MaskInput
$env:SPRING_DOCKER_COMPOSE_ENABLED = 'false'
Set-Location backend
mvn spring-boot:run
```

访问前端 `/ai`，或从用户导航进入“AI 助手”。学生、教师和管理员都只能访问自己的会话。普通开发地址为 `http://localhost:5173/ai`。

原使用方式只需 `DEEPSEEK_API_KEY`，默认使用 `deepseek-flash` 和官方地址；只提供 `GEMINI_API_KEY` 则自动使用 Gemini。双 Key 默认 DeepSeek，可用 `AI_PROVIDER=gemini` 切换。无 Key 保持关闭，可选 `AI_ENABLED=false` 强制关闭；显式启用或选择服务商却缺少对应 Key 会拒绝启动。修改环境变量后需重启；Spring 不自动读取根 `.env`，Compose prod 会透传模型变量。密钥不要放入 `VITE_*`、源码或命令行参数，也不要公开包含密钥的 Compose 展开结果。

## 配置与容量

| 配置 | 默认值 | 含义 |
| --- | --- | --- |
| `AI_ENABLED` | 未设置时自动 | 可选；false 强制关闭，true 显式启用并要求密钥；未设置/空值按密钥是否非空白判断 |
| `DEEPSEEK_API_KEY` | 空 | 后端专用 API 密钥 |
| `DEEPSEEK_BASE_URL` | https://api.deepseek.com | DeepSeek 地址，可用于隔离测试 |
| `DEEPSEEK_MODEL` | deepseek-flash | 模型名，以账号当前可用模型为准 |
| `AI_PROVIDER` | 自动选择 | 单 Key 对应服务商，双 Key 默认 DeepSeek；可显式 deepseek/gemini |
| `GEMINI_API_KEY` | 空 | Gemini 专用密钥 |
| `GEMINI_MODEL` | gemini-3.5-flash-lite | 默认 Gemini 模型，可覆盖 |
| `GEMINI_BASE_URL` / `GEMINI_THINKING_LEVEL` | 官方地址 / MINIMAL | 原生协议代理及思考选项，详见模型接入说明 |
| `ai.max-output-tokens` | 1024 | 模型单次输出上限 |
| `ai.timeout` | 60s | 包括持续流式输出在内的总期限 |
| `ai.session-ttl` | 30m | 创建或最近生成活动后的过期时间 |
| `ai.max-sessions` / `ai.max-sessions-per-user` | 1000 / 5 | 内存会话容量 |
| `ai.max-concurrent` | 4 | 全局同时生成数；同用户最多一个 |

单条输入为 1–2000 个 Java UTF-16 字符且不能全为空白，历史只保留最近十轮成功对话及对应查询快照。会话绑定当前认证用户，前端 sessionStorage 保存会话 ID 和最近操作 ID；后端重启后内存聊天清空，数据库操作回执仍可按保存的编号恢复。过期清理由后续会话操作触发，内存容量有上限。首版聊天适用于单应用实例，暂不支持跨实例共享。

## 业务查询

可以直接提问：“帮我查明天14点到16点，有电源的安静区空位”“中心馆最多能提前几天预约”“我的预约现在能取消吗”“我的候补通知了吗”。缺少日期或完整时段时助手会追问；相对日期使用后端 Asia/Shanghai 时钟，卡片显示绝对日期和时段。馆名有多个匹配时须确认具体馆。

| 工具 | 内容与限制 |
| --- | --- |
| `listLibraries` | 真实馆 ID、名称和地址，名称片段匹配，每页 20 条 |
| `searchAvailableSeats` | 未来同日完整时段，可筛馆、楼层（含 0 和负数）、区域、电源、电脑和靠窗，每页 5 条 |
| `getEffectiveRules` | 指定馆有效规则及来源，馆级缺失回退全局；不指定馆仅查全局 |
| `listMyReservations` / `getMyReservation` | 本人预约、状态和业务服务计算的可用动作；列表每页 10 条 |
| `listMyWaitlists` | 本人候补、通知时段和到期时间，每页 10 条 |

列表可继续要求“下一页”。空位仅表示查询时没有冲突占用，不保证个人资格、开放时间、提前天数或累计时长符合预约条件。卡片显示查询时间；历史卡片是快照，确认当前空位与动作状态需要重新查询。点击卡片链接可进入现有业务页面。

用户身份通过服务端可信 ToolContext 传递，工具参数不接受 userId 等额外字段，预约详情继续执行归属校验。工具只返回 DTO，不返回实体、二维码或账号资料。模型最多调用 6 轮、工具最多执行 8 次；每次业务查询使用最长 5 秒的只读事务，总回答期限仍为 60 秒。停止或过期后不再启动后续调用；已经发出的数据库查询可能要等语句结束或数据库超时才释放。

取消、失败或超时的半轮不进入后续模型上下文，页面保留未完成标记。停止请求携带生成请求 ID，延迟到达的旧停止请求不会终止新的回答。模型生成期间不持有业务数据库事务。模型客户端不自动重试，也没有自动切换备用模型。

## 传输与错误

通用 `SpringAiGateway` 负责消息与响应转换，`AiConfig` 提供系统提示词，两家模型配置分别封装 SDK 和专属选项。启动时只装配所选模型，不自动切换；Gemini 适配层过滤思考文本、保留工具签名并归一用量，业务工具无需改写。

普通 AI 请求继续使用现有 Axios 和 Result 约定。聊天通过带 Bearer 的 fetch POST 读取 SSE；Axios 和 fetch 共用令牌刷新 Promise。仅流开始前的 A0201 可刷新并重发一次，已开始的流不会自动重发。

SSE 事件为 `start`、`delta`、`tool_result`、`knowledge_sources`、`action_proposed`、`done`、`error`。只有 `done` 表示聊天生成成功，连接关闭不能替代该事件；业务执行成功另以确认接口返回的 `status=SUCCEEDED` 为准。完整操作卡独立于本轮聊天成败。预检失败仍为 HTTP 200 Result JSON，流开始后的失败为 `error` 事件。完整字段见[接口契约](../reference/api.md#ai-基础聊天)。

Nginx 的 `/api/v1/ai/` 使用 HTTP/1.1、关闭缓冲和缓存，读取超时 75 秒；后端同时返回 `X-Accel-Buffering: no` 和 `Cache-Control: no-store`。Vite 开发代理沿用既有 `/api` 配置。

## 观测与验证

Micrometer 记录 `libseat.ai.requests`、`libseat.ai.duration`、`libseat.ai.tokens` 和 `libseat.ai.usage.missing`，另有 `libseat.ai.model.calls`、按工具和结果分类的 `libseat.ai.tools`、`libseat.ai.tools.duration`。成功工具循环的 Token 用量累计各轮模型响应。默认使用进程内 SimpleMeterRegistry，没有新增公开指标端点；每次生成完成记录一行请求 ID、耗时、结果和 Token 日志，不记录对话正文或密钥。上游未提供用量时标记 usageKnown=false，不能把零值解释成免费调用。

```powershell
# backend
mvn test '-Dtest=AiConversationsTest,AiConfigTest,SpringAiGatewayTest,DeepSeekGatewayTest,AiToolCallingTest,AiQuerySamplesTest,AiQueryIntegrationTest,AiHttpIntegrationTest,AiDisabledIsolationTest'

# frontend
pnpm exec vitest run
pnpm run build
```

客户端协议测试使用本地 HTTP 模拟 DeepSeek SSE；流程测试使用真实嵌入式 Tomcat、JWT 和 Testcontainers PostgreSQL，以及受控模型替身。它们不产生外部模型费用。

## 真实 DeepSeek 验收

2026-11-26 已通过官方 `https://api.deepseek.com` 的 `deepseek-flash` 验收：真实登录获取 JWT、两轮流式回答、上下文回忆、历史回读及 Token 用量均正常。匿名和跨用户访问被拒绝，专用测试账号与会话清理完成。实际数值与执行范围见[测试记录](../archive/reports/testing-history.md#2026年11月26日-真实-deepseek-验收)。

`AiLiveDeepSeekIntegrationTest` 使用真实客户端和独立 Testcontainers PostgreSQL，只发送合成测试内容。它默认跳过，避免普通回归触发收费调用；需要 Docker、可用密钥，并显式开启测试开关。在 `backend` 目录执行：

```powershell
$env:LIBSEAT_LIVE_AI_TEST = 'true'
try {
    mvn test '-Dtest=AiLiveDeepSeekIntegrationTest' '-Dspring.profiles.active=prod'
} finally {
    Remove-Item Env:LIBSEAT_LIVE_AI_TEST -ErrorAction SilentlyContinue
}
```

正常使用聊天仍然只需 `DEEPSEEK_API_KEY`；这个额外开关只控制付费验收测试。若刚在 Windows 用户环境变量中设置密钥，请新开终端以获得更新。证据位于忽略的 `backend/target/ai0-live-evidence.json` 和日志；模型回答本身具有非确定性，默认不自动重试失败的真实调用。

AI1 业务验收使用独立开关 `LIBSEAT_LIVE_AI1_TEST=true`，执行 `mvn test '-Dtest=AiLiveBusinessIntegrationTest' '-Dspring.profiles.active=prod'`，结束后移除该开关。测试创建专用合成馆、座位、预约和候补，经真实登录和 HTTP SSE 完成四轮查询，再清理数据。正常回归默认跳过；证据位于忽略的 `backend/target/ai1-live-evidence.json`。36 条固定样例用于确定性验证工具参数与权限边界，不代表模型自然语言理解准确率；真实模型只验收上述业务链路。
