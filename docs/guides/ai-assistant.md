# AI0 DeepSeek 基础聊天

更新日期：2026-11-26。AI0 在已交付的 V1 之外增加基础聊天，包含登录保护、内存会话、流式回答、停止生成和调用统计。尚未连接业务工具或知识库；实际空位和预约操作继续使用现有页面。

## 启用

后端使用 Java 25、Spring Boot 4.0.6、Spring AI 2.0.3。采用 `spring-ai-deepseek` 和 `spring-ai-client-chat` 显式创建客户端，避免功能关闭时触发模型自动配置。2.1.0 依赖 Spring Framework 7.1，本阶段保留现有 Boot 的 7.0 依赖线。

先按[首次启动](getting-started.md)准备业务数据库和应用。在启动后端的 PowerShell 终端设置：

```powershell
$env:AI_ENABLED = 'true'
$env:DEEPSEEK_MODEL = 'deepseek-flash'
$secureApiKey = Read-Host 'DeepSeek API Key' -AsSecureString
$env:DEEPSEEK_API_KEY = [System.Net.NetworkCredential]::new('', $secureApiKey).Password
$env:SPRING_DOCKER_COMPOSE_ENABLED = 'false'
Set-Location backend
mvn spring-boot:run
```

访问前端 `/ai`，或从用户导航进入“AI 助手”。学生、教师和管理员都只能访问自己的会话。普通开发地址为 `http://localhost:5173/ai`。

默认 `AI_ENABLED=false`，关闭时不需要密钥或外部模型连接。启用但缺少密钥会明确拒绝启动。修改环境变量后需重启后端；Spring 不会自动读取根 `.env`。Compose 的 prod 后端已显式传递 AI 环境变量；不要将密钥放入 `VITE_*`、源码或命令行参数，也不要公开包含密钥的 Compose 展开结果。

## 配置与容量

| 配置 | 默认值 | 含义 |
| --- | --- | --- |
| `AI_ENABLED` | false | 是否创建模型客户端并开放聊天 |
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

普通 AI 请求继续使用现有 Axios 和 Result 约定。聊天通过带 Bearer 的 fetch POST 读取 SSE；Axios 和 fetch 共用令牌刷新 Promise。仅流开始前的 A0201 可刷新并重发一次，已开始的流不会自动重发。

SSE 事件为 `start`、`delta`、`done`、`error`。只有 `done` 表示成功，连接关闭不能替代成功事件。预检失败仍为 HTTP 200 Result JSON，流开始后的失败为 `error` 事件。完整字段见[接口契约](../reference/api.md#ai-基础聊天)。

Nginx 的 `/api/v1/ai/` 使用 HTTP/1.1、关闭缓冲和缓存，读取超时 75 秒；后端同时返回 `X-Accel-Buffering: no` 和 `Cache-Control: no-store`。Vite 开发代理沿用既有 `/api` 配置。

## 观测与验证

Micrometer 记录 `libseat.ai.requests`、`libseat.ai.duration`、`libseat.ai.tokens` 和 `libseat.ai.usage.missing`。默认使用进程内 SimpleMeterRegistry，没有新增公开指标端点；每次生成完成记录一行请求 ID、耗时、结果和 Token 日志，不记录对话正文或密钥。上游未提供用量时标记 usageKnown=false，不能把零值解释成免费调用。

```powershell
# backend
mvn test '-Dtest=AiConversationsTest,AiConfigTest,DeepSeekGatewayTest,AiHttpIntegrationTest,AiDisabledIsolationTest'

# frontend
pnpm exec vitest run
pnpm run build
```

客户端协议测试使用本地 HTTP 模拟 DeepSeek SSE；流程测试使用真实嵌入式 Tomcat、JWT 和 Testcontainers PostgreSQL，以及受控模型替身。它们不产生外部模型费用。使用真实 DeepSeek 的冒烟验证需要在本机提供有效密钥，分别记录实际成功或失败，不能以模拟服务结果替代。
