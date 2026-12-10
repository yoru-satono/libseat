# 在线运营分析

当前开发版本只支持 online，分析开关默认关闭。启用时设置 ANALYTICS_ENABLED=true，提供 ANALYTICS_URL、ANALYTICS_USER、ANALYTICS_PASSWORD，使用独立业务库只读身份。ANALYTICS_MODE 默认 online，显式 offline 或其他值拒绝启动。

SQL和服务保留已验证的1＋2＋3优化；池、准入和超时不变。指标为八项，支持日/周/月重新去重、前期比较、趋势、排名、候补过程、下钻和CSV。AI工具与看板使用同一内核；周报只支持 weekly-online-v2 和当前事实选择协议，不提供旧模板兼容。

## 本次工作区的本机试用

浏览器打开`http://localhost:15173`，使用合成管理员`A000001`、开发样例密码`password`登录。看板可直接访问`http://localhost:15173/admin/analytics?dateFrom=2026-11-30&dateTo=2026-12-06`；年度验证范围为2025-12-07至2026-12-06，可选择DAY/WEEK/MONTH。

本次试用使用独立容器`libseat-online-trial-db`和卷`libseat-online-trial-postgres`，数据库/API/前端仅监听本机15432/18080/15173端口。后端已显式启用online和分析，使用专用只读身份；数据为100000段、80000根、1000个合成预约用户及10000条候补。定时任务、AI模型和知识库调用关闭，不连接日常业务库或数仓，不产生付费模型请求。它提供在线分析看板试用，不包含已配置模型的AI会话体验。

本工作区的运行包、私有配置、进程身份及日志保存在忽略目录`logs/online-trial/`，启停脚本是本次生成的本地运行产物，不是通用部署入口。从仓库根目录操作：

```sh
python3 logs/online-trial/control.py status
python3 logs/online-trial/control.py stop
python3 logs/online-trial/control.py start
```

stop仅停止启动时登记且boot ID/进程启动时钟一致的应用进程，以及核对工作区标签后的试用数据库容器，保留试用卷。不要在试用仍运行时删除该运行目录。已有其他目标环境仍按下列启用顺序配置，不能将本机试用视作日常环境已经切换。

## 开发环境准备

1. 初始化当前业务schema，已有开发库按所缺业务迁移升级。
2. 执行 backend/sql/analytics/01_reader.sql，单独创建分析登录身份并授予 libseat_analytics_reader。
3. 显式配置只读连接，构建并启动当前后端和前端。
4. 需要AI时配置模型；知识资料改变后仅向明确选定的知识环境执行同步。
5. 验证管理员看板、AI工具、当前周报/PDF及普通用户拒绝访问。

指标定义见[指标契约](../reference/analytics-metrics.md)，内核和诊断入口见[内核指南](online-analytics-kernel.md)。开发验收见[验收说明](online-analytics-acceptance.md)。
