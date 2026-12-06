# 在线分析独立固定样例

日期：2026-12-07。来源基线：`984f67d`。指标公式版本 `1.0`，拟定在线响应版本 `online-v1`。实现约定见[在线分析契约草案](../../../docs/drafts/online-analytics-contract.md)。

## 文件与来源

| 文件 | 内容 |
| --- | --- |
| [cases.json](cases.json) | 逐字节保留的 18 个原始正常快照，覆盖提前或迟到签到、多次续约、提前签退、待判定及候补状态 |
| [invalid.json](invalid.json) | 逐字节保留的 4 个原始异常场景，固定主键重复、缺失父预约、链循环及非法时段错误 |
| [extensions.json](extensions.json) | 9 个新增指标快照及 9 个策略场景，人工预期与计算说明随样例保存 |
| [provenance.json](provenance.json) | 来源提交、原始相对路径、SHA256 和场景数量；路径仅为来源记录，测试不访问这些路径 |

原始两份样例以记录的 SHA256 校验，保留 LF 换行，不重新序列化或生成。旧副本仍留在原位置服务离线测试；新目录及校验器可独立复制使用。更改已保存预期时需复核契约与人工计算说明，不能使用待测 SQL 的输出更新黄金值。

## 样例结构

正常文档包含 contract_version、timezone 和 cases；原样例另有业务日期及固定 UUID 命名空间，扩展文件另有 response_contract_version 和 policy_cases。JSON 小数用 Decimal 读取，避免二进制浮点误差。

指标快照使用 `case_id`、`title`、`explanation`、`business_date`、`as_of`、`reservations`、`waitlists`、`expected_metrics` 和 `expected_probe`。原始快照带 scenario_group；扩展快照可带 expected_hours、expected_by_library、expected_warnings。

- reservations 和 waitlists 为显式字段白名单下的虚构输入投影。library_id 已关联到每行；真实业务库需通过 seats 取得，不新增业务表列。未知字段与敏感字段被拒绝。
- expected_metrics 使用原有 snake_case 及嵌套比率表示。每个比率包含 numerator、denominator、value，映射到在线 Metrics 对应 camelCase 字段；这些是预期值，校验器不从业务输入推导完整指标。
- expected_probe 保存预约段、根预约和候补的输入数量。expected_hours 为目标日期的 24 个非负整数秒，和必须等于 expected_metrics.usage_seconds。
- expected_by_library 按虚构馆 UUID 保存完整预期指标，各馆的计数、秒、分子及分母合计应等于总计，不平均比率。
- expected_warnings 缺省为空。重叠用时场景保留警告，不将可交付结果改为错误。
- 固定 as_of 仅用于测试时钟。不同截点是独立输入快照，不能同时装载并当作总量。第二阶段逐快照运行真实库适配器。

策略场景使用 kind、input、expected。CHANGE 覆盖差值、百分点、相对变化与空值，PERIOD 覆盖完整日和今日，VALIDATION 覆盖未来日期，SAMPLE 覆盖阈值边界。expected.reason 在 CHANGE 中映射到 Change.reasonCode，在 PERIOD 中映射到 comparisonReason；expected.periodStatus 指当前周期。策略输入不作为业务记录装载。

## 执行与验证边界

从仓库根目录执行：

```sh
uv run --frozen --project test pytest test/tests/test_analytics_contract.py
```

现有测试环境需 Python 3.14 及 uv。用例不请求 API 登录 fixtures，不访问网络、数据库、容器或模型，也不导入离线工具。独立性用例把文件复制到仓库外临时目录，以 `python -I` 和标准库校验指标快照及异常场景。

这些测试验证结构、质量错误和人工预期之间的约束，不验证在线 SQL 已实现正确。第二阶段应读取同一批样例，对比根预约数、分子分母、秒数和小时分摊等真实查询结果。
