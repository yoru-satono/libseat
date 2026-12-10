# 管理员在线运营助手

当前行为核对：2026-12-10，依据本次工作区源码；下列旧基线标识和日期仅用于追溯。

/admin/ai只向管理员开放，工具只读业务库，与看板共用在线内核。支持八项指标、等长周期比较、各馆排名、日趋势及候补过程；工具集合为getAnalyticsFilters、queryMetrics、comparePeriods、getAnalyticsStatus、getWaitlistProcess、queryTrends。不提供发布批次工具或数仓SQL。

启用分析需独立只读连接；模型配置见[模型指南](ai-models.md)。统计数字来自工具，服务端渲染已验证事实；多结果各自保留范围及截止时间，不相加重叠范围，不推断原因。BUSY中止本轮，由用户手动重试；权限变化终止读取。知识仅解释规则，不能替代本次查询。

配置及本机试用见[接入指南](online-analytics.md)，指标定义见[指标契约](../reference/analytics-metrics.md)。
