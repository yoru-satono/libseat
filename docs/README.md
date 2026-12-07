# 文档索引

核对日期：2026-11-25；业务基线：`7a0db25`；M3 交付基线：`ed36554`；交付命名基线：`f1c9a62`。V1 为已完成的图书馆预约业务与离线运营分析平台，功能范围冻结于 M0–M3。历史材料的日期与当时结论保持原样。

## 阅读顺序

| 任务 | 文档 |
| --- | --- |
| 查看 V1 交付、准备完整演示 | [V1 交付说明](guides/v1-delivery.md) |
| 理解指标、采集、模型、编排与分析接口 | [数据平台入口](../data-platform/README.md)、[指标契约](../data-platform/docs/metrics.md)、[数据架构](../data-platform/docs/architecture.md) |
| 第一次运行项目 | [首次启动](guides/getting-started.md) |
| 启用 AI 业务查询助手 | [AI 使用说明](guides/ai-assistant.md) |
| 配置和切换 DeepSeek / Gemini | [模型接入说明](guides/ai-models.md) |
| 生成、保存和下载运营周报 | [AI5 周报说明](guides/ai-reports.md) |
| 启用和维护规则知识库 | [AI2 使用说明](guides/ai-knowledge.md) |
| 在 AI 助手中确认预约和取消、升级已有业务库 | [AI3 使用说明](guides/ai-actions.md) |
| 启用在线看板、AI 和周报 | [在线接入与升级](guides/online-analytics.md) |
| 验证在线性能、确定离线退役门槛 | [整体验收指南](guides/online-analytics-acceptance.md) |
| 管理员指标问答、周期比较、各馆排名 | [AI4 使用说明](guides/ai-analytics.md) |
| 切换语言、维护文案与升级双语部署 | [语言资源指南](guides/i18n.md) |
| 修改代码、联调接口 | [开发指南](guides/development.md)、[接口契约](reference/api.md) |
| 理解预约、签退、续约与候补 | [业务规则](reference/business-rules.md) |
| 理解后端事务和前端状态 | [后端架构](architecture/backend.md)、[前端架构](architecture/frontend.md) |
| 调整环境和数据库 | [配置参考](reference/configuration.md)、[数据库参考](reference/database.md) |
| 运行回归和准备测试数据 | [测试指南](guides/testing.md) |
| 容器部署、备份、升级和排错 | [部署指南](guides/deployment.md) |
| 查看限制和本轮发现 | [已知问题](reference/known-issues.md) |

操作指南提供可执行步骤；参考文档维护完整契约；架构文档解释实现机制。重复规则使用链接，不维护多份互相竞争的说明。

统一的[接口契约](reference/api.md)、[配置参考](reference/configuration.md)和前后端架构均覆盖 V1；详细编排、独立身份及恢复协议以 [编排说明](../data-platform/docs/m3-orchestration.md)为准。数据平台文档维护现有功能、指标和操作方式，验证命令见[测试指南](guides/testing.md#分析与数据平台验证)。

## 文档维护

| 代码变更 | 同步维护 |
| --- | --- |
| 控制器、DTO、权限或错误码 | 接口契约；必要时更新前端架构 |
| 预约、签到、签退、续约、候补、账号或审核逻辑 | 业务规则；涉及事务和锁时更新后端架构 |
| 环境变量、端口、依赖版本、启动脚本或容器 | 配置参考及受影响指南 |
| 表结构、约束、初始化或升级 SQL | 数据库参考与部署指南 |
| 测试框架、命令、数据隔离或清理方式 | 测试指南 |
| 语言选择、双语资源或知识发布 | 语言资源指南及受影响的前后端架构、接口契约和部署指南 |

现行文档使用中文和 UTF-8，文件名保持稳定，相对链接以所在文件为起点；代码路径在正文中按仓库根目录解释。每份文档注明实际核对日期和代码基线。`7a0db25` 是业务基线，`ed36554` 是 M3 功能交付基线，`f1c9a62` 是交付命名与卷复用基线，后续纯文档提交不改变这些代码标记。

接口变化先核对 `backend/src/main/java/com/libseat/controller`、DTO、SecurityConfig 与服务实现，再核对 `frontend/src/api`；不能只从旧文档或测试名推断行为。配置默认值区分 application.yml、dev profile、Compose 和调用方，不能将一种环境的默认值推广到所有环境。

测试结果必须带日期、环境、实际命令和范围。历史测试数量属于历史证据，本轮文档验收只记录实际执行的检查，不沿用旧数量。不能确认的程序风险注明“待验证”，并给出定位和验证方式；已复现问题记录实际结果。

文档变更检查相对链接、章节锚点及命令示例语法；功能验证按[测试指南](guides/testing.md)选择与变更相关的检查。

## 改造草稿

[在线分析七阶段实施草稿](drafts/online-analytics-plan.md)与[在线分析指标和接口契约草案](drafts/online-analytics-contract.md)记录分阶段改造。第一至三阶段已交付契约、独立样例、在线内核及看板/AI/周报接入；第四至七阶段待实施。默认仍为 offline，当前在线接口与升级见[在线接入指南](guides/online-analytics.md)及上述参考资料。

第二阶段内核的只读角色、配置、隔离测试与显式负载入口见[在线分析内核验证](guides/online-analytics-kernel.md)。第三阶段的公开接口、版本化报告和双语验证见[接入指南](guides/online-analytics.md)。

## 历史材料

归档正文保留原日期、措辞、设计和当时结论；归档标识和引用路径已调整。它们不代表当前实现，也不作为现行契约的替代入口。

| 类别 | 材料 |
| --- | --- |
| 原始需求 | [产品需求规格说明书 PDF](archive/requirements/产品需求规格说明书.pdf)、[用户需求说明书 PDF](archive/requirements/用户需求说明书.pdf) |
| 后端旧文档 | [API 规范](archive/backend/api-spec.md)、[概要设计](archive/backend/概要设计文档.md)、[详细设计](archive/backend/detailed-design.md) |
| 前端旧文档 | [模板 README](archive/frontend/README.md)、[概要设计](archive/frontend/概要设计文档.md)、[详细设计](archive/frontend/详细设计文档.md)、[测试文档](archive/frontend/测试文档.md) |
| 原测试方案 | [后端/API 测试方案](archive/test/test-plan.md) |
| 历史核查 | [接口审计](archive/reports/api-audit-2026-11-19.md)、[接口修复](archive/reports/api-repairs-2026-11-19.md)、[八项业务错误关闭记录](archive/reports/known-errors-2026-11-19.md) |

原始 PDF 按原字节保存。本轮未转换、OCR 或校对 PDF 正文；此前 OCR 生成的 Markdown 和页图不属于本体系。
