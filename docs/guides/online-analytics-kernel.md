# 在线分析内核与诊断

当前开发版本唯一来源为业务数据库，不创建数仓连接。analytics.mode默认online，显式offline或其他值拒绝启动；analytics.enabled默认false。启用必须显式配置ANALYTICS_URL、ANALYTICS_USER、ANALYTICS_PASSWORD，不继承业务写账号。只读授权见 backend/sql/analytics/01_reader.sql，指标定义见[指标契约](../reference/analytics-metrics.md)。

## 内核与连接

分析池2连接，最多5个在途请求，获取连接1秒，事务与语句5秒；只读REPEATABLE READ快照。连接及事务使用jit=off、force_custom_plan、work_mem=32MB；每个分析事务SET LOCAL recursive_worktable_factor=1，提交/回滚恢复连接默认值。work_mem为每节点预算，不是查询总内存上限。

online.sql先定位范围，再递归补齐根链和边界祖先，检查身份、区间、环和缺失记录。segments保留四列，sessions保留八列，完整src用于质量检查。时长取区间并集、按根取整；日/周/月与跨馆人数重新去重，不累加每日人数。小时数据按需计算。比较、排名和周报共用快照，不增加结果缓存。

严重质量错误拒绝整次响应，警告和未判定/空分母保持明确。包含今天不作周期差值或排名。权限在读取前后复查，BUSY由用户手动重试，不自动重发。下钻只读、分页、有上限，不返回用户身份资料。

## 数据库准备

新业务schema已有所需表及索引。已有开发库执行缺失业务迁移，再执行 backend/sql/analytics/01_reader.sql 并将libseat_analytics_reader授予独立分析登录身份。不能使用业务写账号作为分析账号。启用步骤见[接入指南](online-analytics.md)。

## 诊断与性能证据

OnlineResourceDiagnosticTest需LIBSEAT_ONLINE_RESOURCE_DIAGNOSTIC=true显式启用。五组写入/仅分析4/混合4/仅分析8/混合8默认各60秒预热、120秒采样；HTTP_ONLY=true跳过独立SQL与计划。记录宿主进程stat/身份、CPU/内存/IO/压力、GC、隔离数据库全部客户端等待和逐笔写入时间；缺失权限、PID复用与计数器重置不能解释为零。1Hz可能遗漏短命进程及短等待。

独立SQL采样须显式LIBSEAT_ONLINE_RESOURCE_RECURSIVE_FACTOR=1，冻结基线对照传10；该变量不改变真实HTTP服务事务设置。输出目录必须新建，已有result.json拒绝覆盖。

```sh
LIBSEAT_ONLINE_RESOURCE_DIAGNOSTIC=true \
LIBSEAT_ONLINE_RESOURCE_HTTP_ONLY=true \
LIBSEAT_ONLINE_RESOURCE_RECURSIVE_FACTOR=1 \
LIBSEAT_ONLINE_RESOURCE_OUTPUT="$PWD/backend/target/resource-RUN_ID" \
mvn -s /tmp/libseat-online-maven-settings.xml -o -q -f backend/pom.xml test -Dspring.profiles.active=prod -Dtest=OnlineResourceDiagnosticTest
python3 backend/scripts/analyze_online_write_impact.py backend/target/resource-RUN_ID
```

保持写入P95增幅20%保护线。容量测量和历史失败记录见[测试记录](testing.md)，不追溯改判；开发收尾以[当前验收要求](online-analytics-acceptance.md)为准。
