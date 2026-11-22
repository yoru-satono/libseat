# LibSeat

图书馆座位预约系统，包含用户端、管理员后台、Spring Boot API 和真实 API/浏览器测试。

核对日期：2026-11-19；代码基线：`7a0db25`。

用户端支持座位筛选、预约、签到、签退、续约、候补、邮件验证、个人资料与通知。管理端支持用户、预约、图书馆、座位、信息修改审核、规则与审计查询。

## 从这里开始

- [首次启动](docs/guides/getting-started.md)：准备环境、加载配置、启动 PostgreSQL/Mailpit 和应用。
- [文档索引](docs/README.md)：全部现行文档、阅读顺序、维护约定与历史材料。
- [开发指南](docs/guides/development.md) · [测试指南](docs/guides/testing.md) · [部署指南](docs/guides/deployment.md)
- [接口契约](docs/reference/api.md) · [业务规则](docs/reference/business-rules.md) · [已知问题](docs/reference/known-issues.md)

## 仓库结构

| 目录 | 内容 |
| --- | --- |
| `backend/` | Spring Boot 4.0.6、Java 25、PostgreSQL 17；SQL 初始化与迁移 |
| `frontend/` | Vue 3、TypeScript 6、Vite 8、Tailwind CSS 4、Pinia；pnpm 管理依赖 |
| `test/` | Python 3.14、pytest、httpx 真实 API 测试 |
| `data-platform/` | 数据开发扩展 M0：指标契约、固定样例与隔离的 PostgreSQL/Python/dbt 验证，见[使用说明](data-platform/README.md) |
| `docs/` | 操作指南、参考资料、架构与历史归档 |

根目录的 [Docker Compose 配置](docker-compose.yml)提供开发基础设施以及 `prod` profile 的应用容器。开发前端默认使用 `http://localhost:5173`，API 使用 `http://localhost:8080/api/v1`；完整步骤以首次启动指南为准。

仓库代理的本地提交与远端操作约定见 [AGENTS.md](AGENTS.md)。
