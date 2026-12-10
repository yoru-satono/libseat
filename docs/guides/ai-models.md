# AI 模型选择：DeepSeek 与 Gemini

核对日期：2026-11-27。分支 `feature/spring-ai-assistant`。项目支持在启动时选择 DeepSeek 或 Gemini Developer API，复用现有个人助手 `/ai` 与管理员运营助手 `/admin/ai`。使用 Java25、Boot4.0.6、Spring AI2.0.3，不要求 Vertex AI 或 Google Cloud 登录。

## 最小配置

已有 `DEEPSEEK_API_KEY` 的使用方式保持不变。只配置一个非空白 Key 时自动选择对应服务商；两家的 Key 都存在时默认 DeepSeek，设置 `AI_PROVIDER=gemini` 切换 Gemini，重启后生效。

仅使用 Gemini 时，在启动后端的 PowerShell 中设置：

```powershell
$env:GEMINI_API_KEY = Read-Host 'Gemini API Key' -MaskInput
$env:SPRING_DOCKER_COMPOSE_ENABLED = 'false'
Set-Location backend
mvn spring-boot:run
```

如果当前终端也有 DeepSeek Key，再设置：

```powershell
$env:AI_PROVIDER = 'gemini'
```

如果 Key 已保存在 Windows 用户环境变量中，新开终端即可继承，不必重复输入。不要在聊天、源码、命令行参数或 `VITE_*` 中放入密钥。后端不会自动读取根 `.env`；根 Compose 的 prod 后端会透传本页变量。本地启动的应用继承当前进程的模型变量；在线分析另需显式配置独立只读连接。

## 选择规则与可选项

| 配置 | 默认及行为 |
| --- | --- |
| `AI_PROVIDER` | 未设置/空白时自动；接受 deepseek/gemini，忽略首尾空白及大小写；其他名称启动失败 |
| `DEEPSEEK_API_KEY` | DeepSeek 专用 Key；只有该 Key 时自动启用 |
| `DEEPSEEK_MODEL` | 默认 `deepseek-flash` |
| `DEEPSEEK_BASE_URL` | 默认 `https://api.deepseek.com` |
| `GEMINI_API_KEY` | Gemini 专用 Key；只有该 Key 时自动启用 |
| `GEMINI_MODEL` | 默认 `gemini-3.5-flash-lite`，可覆盖为账号实际可用的模型 |
| `GEMINI_BASE_URL` | 默认 Google Developer API 地址；可覆盖为兼容 Google 原生协议的代理，不是 OpenAI 格式地址 |
| `GEMINI_THINKING_LEVEL` | 默认 MINIMAL；可设 DEFAULT、MINIMAL、LOW、MEDIUM、HIGH；DEFAULT 不发送思考等级，留给模型自身默认值 |
| `AI_ENABLED` | 未设置/空值按所选服务商 Key 启用；false 强制关闭，true 要求有效配置 |

没有 Key 且未显式启用时，AI 保持关闭。显式指定服务商但缺少其 Key 时启动失败，不会借用另一家的 Key；`AI_ENABLED=false` 时不要求 Key、不创建模型客户端。未知服务商仍属于配置错误。当前只创建一个客户端，不支持页面内或按会话选择，不自动降级到另一家。

Gemini 配置独立存放在 `ai.gemini.*`；原平铺 `ai.api-key/model/base-url` 继续表示 DeepSeek，不能用于覆盖 Gemini。修改服务商、Key、地址或模型后重启应用。内存聊天随重启清除；AI3 数据库操作回执保持原恢复语义。

## 行为与用量

个人查询、RAG、确认预约和运营工具都复用原有权限与调用预算。Ollama 嵌入和 pgvector 索引继续使用原配置，无需重建索引。没有新增容器、表结构或公共 API。

默认 Gemini 模型使用 MINIMAL 思考，不保证思考 Token 为零；输出上限沿用 `ai.max-output-tokens=1024`，包含 Gemini 生成的思考预算消耗。若改用不支持 thinking level 的模型，应设 DEFAULT 并另行验证兼容性。本轮固定默认模型，不保证所有 Google 模型都支持相同参数和工具行为。

适配层保留当前工具循环需要的 thought signatures，过滤思考文本，再将候选输出与思考 Token 合并为输出用量。签名不进入页面、成功历史或普通日志。工具循环多轮用量累计，缺失用量仍标记 usageKnown=false；统计不是准确账单，缓存、不同模型的分词和计费规则需以服务商账单为准。

Spring AI2.0.3 的 Gemini options 会补回默认采样参数，项目在 Gemini 边界统一移除 temperature/topP/topK/candidateCount，防止发送默认模型已废弃的参数。该客户端只接受一条系统消息，适配层按原顺序合并业务指令、知识证据和操作回执，保留完整上下文。Spring AI 和 Google SDK 两层自动重试均关闭；模型调用失败后不会隐式切换服务商或自动重发业务操作。

## 真实 Gemini 验收

普通回归使用真实客户端连接本地模拟 HTTP 服务，不产生外部模型费用。真实验收需 Docker、可用 Gemini Key、已启动并同步的本地知识服务，然后在 backend 目录显式执行：

```powershell
$env:LIBSEAT_LIVE_GEMINI_TEST = 'true'
try {
    mvn -o -q test '-Dtest=AiLiveGeminiIntegrationTest' '-Dspring.profiles.active=prod'
} finally {
    Remove-Item Env:LIBSEAT_LIVE_GEMINI_TEST -ErrorAction SilentlyContinue
}
```

该测试固定选择 Gemini，使用独立业务库、SELECT-only 合成分析库和合成管理员，验证登录、中文聊天、取消规则知识引用、空位查询、准备与点击预约、准备与点击取消、运营比较，结束清理合成数据。证据写入忽略的 `backend/target/gemini-live-evidence.json`，记录实际模型及用量。原 DeepSeek 联网验收固定选择 DeepSeek，额外配置 Gemini Key 不会改变它的服务商。

本次适配及配置 Key 后的[真实调用结果](../archive/reports/testing-history.md#2026年11月27日-gemini-真实调用验收)见测试指南。没有 Key 时不将协议测试计作真实 Google 验收。
