# AI0 DeepSeek 基础聊天

更新日期：2026-11-26。AI0 在已交付的 V1 之外增加基础聊天，包含登录保护、内存会话、流式回答、停止生成和调用统计。尚未连接业务工具或知识库；实际空位和预约操作继续使用现有页面。

## 启用

后端使用 Java 25、Spring Boot 4.0.6、Spring AI 2.0.3。采用 `spring-ai-deepseek` 和 `spring-ai-client-chat` 显式创建客户端，避免功能关闭时触发模型自动配置。2.1.0 依赖 Spring Framework 7.1，本阶段保留现有 Boot 的 7.0 依赖线。

先按[首次启动](getting-started.md)准备业务数据库和应用。在启动后端的 PowerShell 终端设置：

```powershell
$env:DEEPSEEK_API_KEY = Read-Host 'DeepSeek API Key' -MaskInput
$env:SPRING_DOCKER_COMPOSE_ENABLED = 'false'
Set-Location backend
mvn spring-boot:run
```

访问前端 `/ai`，或从用户导航进入“AI 助手”。学生、教师和管理员都只能访问自己的会话。普通开发地址为 `http://localhost:5173/ai`。

只需提供 `DEEPSEEK_API_KEY`：非空白密钥自动启用 AI，未提供密钥时保持关闭。默认使用 `deepseek-flash` 和官方地址，无需设置模型或开关。可选的 `AI_ENABLED=false` 显式关闭；显式 true 但缺少密钥时会拒绝启动。修改环境变量后需重启后端；Spring 不会自动读取根 `.env`。Compose 的 prod 后端也支持只提供密钥，或在根 `.env` 中保存这个变量。密钥不要放入 `VITE_*`、源码或命令行参数，也不要公开包含密钥的 Compose 展开结果。

## 配置与容量

| 配置 | 默认值 | 含义 |
| --- | --- | --- |
| `AI_ENABLED` | 未设置时自动 | 可选；false 强制关闭，true 显式启用并要求密钥；未设置/空值按密钥是否非空白判断 |
| `DEEPSEEK_API_KEY` | 空 | 后端专用 API 密钥 |
| `DEEPSEEK_BASE_URL` | https://api.deepseek.com | DeepSeek 地址，可用于隔离测试 |
| `DEEPSEEK_MODEL` | deepseek-flash | 模型名，以账号当前可用模型为准 |
| `ai.max-output-tokens` | 1024 | 模型单次输出上限 |
| `ai.timeout` | 60s | 包括持续流式输出在内的总期限 |
| `ai.session-ttl` | 30m | 创建或最近生成活动后的过期时间 |
| `ai.max-sessions` / `ai.max-sessions-per-user` | 1000 / 5 | 内存会话容量 |
| `ai.max-concurrent` | 4 | 全局同时生成数；同用户最多一个 |

单条输入为 1–2000 个 Java UTF-16 字符且不能全为空白，历史只保留最近十轮成功对话。会话绑定当前认证用户，前端 sessionStorage 只保存会话 ID；后端重启后清空。过期清理由后续会话操作触发，内存容量有上限。首版适用于单应用实例，暂不支持跨实例共享。

取消、失败或超时的半轮不进入后续模型上下文，页面保留未完成标记。停止请求携带生成请求 ID，延迟到达的旧停止请求不会终止新的回答。模型生成期间不持有业务数据库事务。模型客户端不自动重试，也没有自动切换备用模型。

## 传输与错误

通用 `SpringAiGateway` 负责消息与响应转换，`AiConfig` 提供系统提示词，`DeepSeekModelConfiguration` 负责 DeepSeek 的模型创建和专属选项。当前仍只提供 DeepSeek；未来添加服务商时复用通用网关，另行增加模型配置及选择机制，本轮没有新增服务商开关。

普通 AI 请求继续使用现有 Axios 和 Result 约定。聊天通过带 Bearer 的 fetch POST 读取 SSE；Axios 和 fetch 共用令牌刷新 Promise。仅流开始前的 A0201 可刷新并重发一次，已开始的流不会自动重发。

SSE 事件为 `start`、`delta`、`done`、`error`。只有 `done` 表示成功，连接关闭不能替代成功事件。预检失败仍为 HTTP 200 Result JSON，流开始后的失败为 `error` 事件。完整字段见[接口契约](../reference/api.md#ai-基础聊天)。

Nginx 的 `/api/v1/ai/` 使用 HTTP/1.1、关闭缓冲和缓存，读取超时 75 秒；后端同时返回 `X-Accel-Buffering: no` 和 `Cache-Control: no-store`。Vite 开发代理沿用既有 `/api` 配置。

## 观测与验证

Micrometer 记录 `libseat.ai.requests`、`libseat.ai.duration`、`libseat.ai.tokens` 和 `libseat.ai.usage.missing`。默认使用进程内 SimpleMeterRegistry，没有新增公开指标端点；每次生成完成记录一行请求 ID、耗时、结果和 Token 日志，不记录对话正文或密钥。上游未提供用量时标记 usageKnown=false，不能把零值解释成免费调用。

```powershell
# backend
mvn test '-Dtest=AiConversationsTest,AiConfigTest,SpringAiGatewayTest,DeepSeekGatewayTest,AiHttpIntegrationTest,AiDisabledIsolationTest'

# frontend
pnpm exec vitest run
pnpm run build
```

客户端协议测试使用本地 HTTP 模拟 DeepSeek SSE；流程测试使用真实嵌入式 Tomcat、JWT 和 Testcontainers PostgreSQL，以及受控模型替身。它们不产生外部模型费用。

## 真实 DeepSeek 验收

2026-11-26 已通过官方 `https://api.deepseek.com` 的 `deepseek-flash` 验收：真实登录获取 JWT、两轮流式回答、上下文回忆、历史回读及 Token 用量均正常。匿名和跨用户访问被拒绝，专用测试账号与会话清理完成。实际数值与执行范围见[测试记录](testing.md#2026年11月26日-真实-deepseek-验收)。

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
