# 当前在线运营周报

当前行为核对：2026-12-10，依据本次工作区源码；下列旧基线标识和日期仅用于追溯。

只支持weekly-online-v2模板、weekly-select-v2事实选择协议及指标2.0，不支持旧模板。报告保存八项指标、两周趋势与候补过程、四幅图及事实ID；一次只读快照取得全部证据，结束事务后调用模型。模型只选择允许的本报告事实和建议，不产生可替代事实的自由数字。

管理员可创建、查询、删除报告及导出中英文PDF。请求ID保持幂等；生成中有并发限制，BUSY、超时、无权限及非法模型输出明确失败，用户手动重新生成。已生成的当前格式报告从保存证据渲染，PDF不调用模型或重新查询业务库。

个人AI与知识服务保留。启用模型见[模型指南](ai-models.md)，分析连接及开发试用见[接入指南](online-analytics.md)。本次收尾不迁移旧报告数据，也不清空数据库。

## 升级与启动

新库的初始化 SQL 已包含报告表。已有业务库先按[部署指南](deployment.md#数据库升级与备份)备份、停止应用并核对目标连接；缺少报告表时执行 [20261127_ai_reports.sql](../../backend/sql/migrations/20261127_ai_reports.sql)，缺少语言字段时再执行 [20261201_i18n.sql](../../backend/sql/migrations/20261201_i18n.sql)。报告结构迁移可重复执行，不转换旧模板记录，也不删除报告历史。

当前周报还依赖候补过程结构和在线只读授权。已有业务库按缺失结构补齐 [候补过程迁移](../../backend/sql/migrations/20261207_waitlist_process.sql)、[分析索引迁移](../../backend/sql/migrations/20261207_online_analytics_indexes.sql)及[只读授权](../../backend/sql/analytics/01_reader.sql)，具体启用顺序见[在线接入指南](online-analytics.md#开发环境准备)。所有结构迁移只对目标业务库执行。

配置 ANALYTICS_ENABLED=true、ANALYTICS_URL、ANALYTICS_USER、ANALYTICS_PASSWORD，并按[模型指南](ai-models.md)配置所选服务商；重启前后端后以管理员访问 `/admin/ai/reports`，检查创建、终态查询及 PDF 下载。AI 或分析关闭时，已有当前格式报告仍从保存的快照读取和导出；旧模板及未知模板不支持渲染或导出。

## 状态与失败

状态为 GENERATING、READY、FAILED。相同所有者和请求 ID 的相同参数复用任务；FAILED 后手动重新生成使用新请求 ID，不自动重试。后端重启将遗留生成任务标记为 INTERRUPTED；BUSY 为失败终态。只有 READY 的当前模板报告可下载 PDF，生成中不能删除。具体字段与错误见[接口契约](../reference/api.md#ai5-运营周报)。
