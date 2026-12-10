# LibSeat

图书馆预约业务与在线运营分析平台，包含用户端、管理员后台、Spring Boot API，以及从业务库只读快照到分析页面的在线链路。


用户端支持座位筛选、预约、签到、签退、续约、候补、邮件验证、个人资料与通知。管理端支持用户、预约、图书馆、座位、信息修改审核、规则与审计查询。用户端和管理端均支持简体中文与美式英文。访客跟随浏览器语言，登录后可在顶栏保存账号偏好。

运营分析直接读取业务库的只读快照，提供八项指标、趋势、候补过程、下钻、CSV 和当前版本周报。分析仅支持 `online`；周报仅支持 `weekly-online-v2`（事实选择协议 `weekly-select-v2`、指标版本 `2.0`），旧模板不再支持渲染或导出。指标定义见[指标契约](docs/reference/analytics-metrics.md)。

## 从这里开始

- [在线分析与本机试用](docs/guides/online-analytics.md)：现有功能、专用环境启动、演示、验证入口与运行限制。
- [AI 业务查询助手](docs/guides/ai-assistant.md)：Spring AI / DeepSeek / Gemini 扩展，支持空位、规则、本人预约与候补查询；配置所选服务商 Key，登录后使用 `/ai`。
- [AI 模型选择](docs/guides/ai-models.md)：保留 DeepSeek 单密钥启动，增加 Gemini 3.5 Flash-Lite 和启动时切换。
- [AI2 规则知识库](docs/guides/ai-knowledge.md)：启动时选择 Ollama/Gemini 嵌入与 pgvector、带来源的操作说明、管理员知识隔离及中英文资料同步。
- [AI3 确认预约与取消](docs/guides/ai-actions.md)：自然语言或查询卡片生成方案，用户点击后执行；包含已有业务库的一次迁移步骤。
- [AI4 管理员运营助手](docs/guides/ai-analytics.md)：独立管理员问答、八项指标、趋势、候补过程、周期比较及各馆排名。
- [AI5 运营周报](docs/guides/ai-reports.md)：手动生成、持久化历史、受控事实摘要和中英文 PDF 下载，含已有业务库升级步骤。
- [中英文适配](docs/guides/i18n.md)：语言偏好、文案资源和已有业务库升级。
- [首次启动](docs/guides/getting-started.md)：准备环境、加载配置、启动 PostgreSQL/Mailpit 和应用。
- [文档索引](docs/README.md)：全部现行文档、阅读顺序、维护约定与历史材料。
- [开发指南](docs/guides/development.md) · [测试指南](docs/guides/testing.md) · [部署指南](docs/guides/deployment.md)
- [接口契约](docs/reference/api.md) · [业务规则](docs/reference/business-rules.md) · [已知问题](docs/reference/known-issues.md)

## 仓库结构

| 目录 | 内容 |
| --- | --- |
| `backend/` | Spring Boot 4.0.6、Java 25、PostgreSQL 17；SQL 初始化与迁移 |
| `frontend/` | Vue 3、TypeScript 6、Vite 8、Tailwind CSS 4、Pinia、Vue I18n 11；pnpm 管理依赖 |
| `test/` | Python 3.14、pytest、httpx 真实 API 测试 |
| `docs/` | 操作指南、参考资料、架构与历史归档 |

根目录的 [Docker Compose 配置](docker-compose.yml)提供开发基础设施以及 `prod` profile 的应用容器。开发前端默认使用 `http://localhost:5173`，API 使用 `http://localhost:8080/api/v1`；完整步骤以首次启动指南为准。



仓库代理的本地提交与远端操作约定见 [AGENTS.md](AGENTS.md)。
