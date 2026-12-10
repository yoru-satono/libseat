# 前端架构

当前行为核对：2026-12-10，依据本次工作区源码；下列旧基线标识和日期仅用于追溯。

2026-11-26 补充核对：楼层范围、预约审计筛选以及申请/候补响应类型已与后端对齐。

核对日期：2026-11-25；业务基线：`7a0db25`；M3 功能基线：`ed36554`；交付命名基线：`f1c9a62`。

前端包名 `frontend`，Vue 3 Composition API、TypeScript 6、Vite 8、Pinia、Vue Router、Axios、Tailwind CSS 4、Vue I18n 11。依赖由 pnpm 11.16.0 管理；精确解析版本见 pnpm-lock.yaml，不能把 package.json 的版本范围当成全部安装版本。

## 代码与路由

| 入口 | 职责 |
| --- | --- |
| `frontend/src/main.ts` / `App.vue` | 注册 Pinia、Vue I18n、Router 和 Toast，承载页面切换 |
| `router/index.ts` | 懒加载页面、认证和管理员守卫、兜底跳转首页 |
| `pages/auth` | 登录、注册、激活、忘记/重置密码、邮箱确认 |
| `pages/user` | 首页、座位、预约列表和详情、候补、通知、个人资料 |
| `pages/admin` | 仪表盘、运营分析、用户列表详情、预约、审核、图书馆、座位、规则、审计 |
| `layouts` / `components` | 用户/管理/认证布局，可复用控件及预约、座位组件 |
| `stores` / `api` / `types/api.ts` | 身份与未读数、请求封装、响应类型 |
| `i18n` | 语言选择、双语资源、页面元数据和列表格式 |

公开路由有 `/`、`/seats` 和认证邮件页面；`/reservations`、`/reservations/:id`、`/waitlists`、`/notifications`、`/profile` 需登录。`/admin` 的嵌套路由统一要求管理员，布局常驻。

守卫发现有 access token 但无 currentUser 时先请求 `/users/me`；恢复失败清理本地认证状态。未认证访问受保护页面会跳转登录并携带 redirect；已登录访问 login/register 根据角色跳转。前端守卫用于交互，真正权限由后端维护。

## 认证与请求

Axios baseURL 默认为 `/api/v1`，超时 15 秒；请求时从 localStorage 读取 accessToken 并附带 Bearer。统一响应拦截器读取业务 code：00000 返回原 AxiosResponse，其他抛出带 code 的 ApiError。

受保护请求遇 A0201 时共用一个 refreshPromise，刷新成功更新两个令牌、发布 `auth:changed` 并重试原请求一次；重试再次失败或刷新失败会清理认证并跳转登录。A0100/A0202/A0601/A0603 也会清理并跳转。公开认证/邮件接口的错误交给当前页面展示，避免将邮件令牌过期当作 access token 过期。

令牌保存在 localStorage，auth store 同步 accessToken、refreshToken、currentUser；收到本页面 `auth:changed` 事件后更新状态。没有跨浏览器标签页 storage 同步或服务端 session 撤销。退出的后端接口不撤销已有 JWT，详见[业务规则](../reference/business-rules.md#账号邮件和审核)。

导出使用 blob；拦截器先检查 Content-Type，JSON 错误仍解码并走统一业务错误逻辑，成功 XLSX 或 PDF 返回原响应供页面下载。请求地址、字段和服务端响应以[接口契约](../reference/api.md)为准。

## 语言选择与请求

初始化时按浏览器语言顺序匹配中文或英文，默认回退 `zh-CN`。认证状态恢复时读取 `/users/me` 的 `preferredLocale`，有已保存值时优先使用。顶栏的语言选择通过资料接口保存，成功后切换全局 locale 并重新挂载当前路由视图。退出或清除认证时恢复浏览器语言。

Axios 普通请求、令牌刷新及 AI SSE 发起时读取当前 locale 作为 `Accept-Language`。界面使用资源键渲染，业务逻辑仍按错误码、枚举及结构化字段处理。界面日期和数值可本地化，预约业务日期仍使用上海时区。知识来源原文与周报存量快照沿用其各自语言。资源维护见[语言资源指南](../guides/i18n.md)。

## 预约与规则表单的一致性

SeatsPage 将筛选草稿与 appliedQuery 分开，校验日期和时间三项同时提供、开始早于结束；请求序号确保旧响应不会覆盖新查询。只有成功查询才更新 appliedQuery，预约弹窗从它取得实际查询时段。桌面与移动筛选共用 SeatFilterFields。

楼层为空时不传参数；0 和负数保留，范围为 -32768–32767 的整数，非法输入在发请求前提示。审计页支持 reservation（预约）类型，查询从第一页开始。ChangeRequest.oldValue 接受 null；Waitlist 明确声明 floor 和 area，与已有后端响应一致。

ReserveModal 的满座判断绑定日期/起止时间键。改时间清除旧冲突，重新按新时段尝试预约；仅当前时段已知占用或返回 B0200 时进入候补流程。contextVersion 防止旧请求覆盖新弹窗状态；提交中禁用编辑和关闭。

SystemRulesPage 将读取作用域、请求序号和 loadedScope 绑定。过时响应丢弃，加载失败隐藏可写表单并提供重试；保存复制目标馆 ID 与载荷，提交期间禁用切换，完成后重新读取。继承全局通过有效响应中的 libraryId 为空判断。

预约列表/详情主要依靠后端 can* 字段展示动作；续约成功跳转新子段，签退显示返回的完成记录。当前详情页不会自动随时间重新获取权限，所以跨越时间边界后可能需要刷新，服务端请求仍会再次校验。

## 通知、候补与统计

通知 store 登录后拉取未读数并每 60 秒轮询，退出停止并清零；候补页每 30 秒拉取，卸载后清理定时器，确认/取消后刷新列表。采用 HTTP 轮询，没有 WebSocket、SSE 或浏览器推送。

原 `/admin` 概览仍通过用户、ACTIVE 预约、待审核申请列表的 total 汇总三项数值，该概览没有独立统计接口；“活跃预约”当前只统计 ACTIVE，不包含 CHECKED_IN/IN_USE。它与下节在线运营分析页面并存。自动签到提醒尚未实现，枚举与种子通知不代表存在调度能力。

## 运营分析页面

`/admin/analytics` 使用管理员守卫和布局，AnalyticsPage 直接挂载 OnlineAnalyticsPage。请求通过 api/admin/analytics.ts，在线响应类型在 api/admin/online.ts，不提供客户端来源切换。

页面显示八项指标、统计截止与查询完成时间、周期状态及质量警告，支持日/周/月聚合、比较、排名、趋势、候补过程、下钻及 CSV。小时数据按需查询；指标和事实来自服务端，浏览器只负责格式化及图表坐标。

默认范围为上海最近七个完整自然日，支持馆、楼层、区域筛选。成功无记录为零计数/null 比率；BUSY 由用户手动重试，权限变化清除正文，离页取消请求。筛选提交时复制条件，请求序号阻止过时响应覆盖。

启用及试用见[在线接入指南](../guides/online-analytics.md)，类型与空值语义见[接口契约](../reference/api.md#管理员运营分析)。

## AI 聊天与确认操作页面

`/ai` 使用用户布局和登录守卫。`api/ai.ts` 使用带 Bearer 的 fetch POST 解析 SSE，按 UTF-8 和完整行组装事件；预检 JSON 错误和流内 error 分开处理。`api/http.ts` 导出的共享刷新方法使 Axios 与聊天共用一次令牌刷新，已开始的流不自动重发。

页面使用纯文本插值显示回答，支持新对话、停止和失败输入恢复。sessionStorage 按当前用户记录会话 ID 和最近操作 ID，后端归属检查是权限依据。关闭时禁用输入，失败/取消回答标记未完成，卸载取消生成。聊天历史在内存中，重启和闲置到期后清除。使用与容量见 [AI 说明](../guides/ai-assistant.md)。

AiQueryCard 展示真实工具快照，成功查询可发出准备预约/取消事件；AiActionCard 独立展示数据库确认项、5分钟倒计时与终态回执。action_proposed 到达后即保存，不依赖聊天 done；模型停止不会关闭完整卡片。确认与生成使用独立请求，确认响应丢失后 GET 同一操作编号，终态不会被延迟 PENDING 事件覆盖。刷新先恢复会话动作历史，再回读最近操作；会话丢失时仍可恢复该条回执。只有 status=SUCCEEDED 显示业务成功，Result.code=00000 本身不足以判断。详细流程见 [AI3 说明](../guides/ai-actions.md)。

## AI4 管理员运营页面

`/admin/ai` 位于 AdminLayout 下，侧栏“AI 运营助手”与现有运营分析并列。它使用独立 adminAiApi、会话存储键和只读结果类型，复用原 SSE 解析、令牌刷新与知识来源组件；个人 `/ai` 的存储和预约动作不共享。AiAnalyticsCard 展示在线结果卡片，状态查询使用 getAnalyticsStatus；卡片直接展示后端摘要、分子分母、比较、排名和证据，浏览器仅进行数值格式化与趋势坐标换算。进行中周期、空记录和空分母分别显示；分析未启用时禁用发送并保留原分析页入口。详见 [AI4 指南](../guides/ai-analytics.md)。

## AI5 周报页面与恢复

`/admin/ai/reports` 和 `/admin/ai/reports/:id` 使用同一 AiReportsPage，位于管理员布局和守卫下，提供本人分页历史、自然周及馆/楼层/区域筛选、生成状态和终态删除。默认上一已结束自然周，日期按上海时间解释；楼层0和负数保留。管理员导航及运营助手均提供入口，服务端仍检查数据库中的当前角色与报告归属。

reportsApi 使用现有 Axios、Result 和令牌刷新处理。创建立即取得持久化报告ID，详情及含生成中任务的列表每2秒轮询；页面隐藏或卸载停止读取，重新可见恢复读取，后台生成继续执行。请求序号防止过时响应覆盖当前页面，离页后到达的创建响应不会抢回导航。sessionStorage 按用户暂存未确认收到响应的创建参数及请求ID；同条件手动重试复用ID，失败报告的“重新生成”使用新ID并保留旧记录。

AiReportDocument 仅支持 weekly-online-v2，旧模板和未知模板不渲染。页面展示在线来源、统一截止、八项指标、四幅趋势图、候补过程及服务端事实文字。浏览器仅计算图表坐标，不重算业务指标或让模型文字替代事实；空记录、进行中日期和空分母分别显示，趋势缺失处断线。权限拒绝清除已展示内容；生成所需服务关闭时禁用新生成，仍可读取和下载已有当前格式报告。

“下载 PDF”通过受认证的 blob 请求取得后端附件并创建临时对象URL，下载后释放URL；JSON错误继续走统一处理。导出使用已保存快照，不从浏览器重新查询业务记录或调用模型。使用、迁移和限制见 [AI5 指南](../guides/ai-reports.md)，实际回归见[测试记录](../archive/reports/testing-history.md#2026年11月27日-ai5-周报与交付验收)。

## 构建与测试

Vite 的 `@` 指向 src，开发代理 `/api` 到 VITE_API_PROXY_TARGET，默认 localhost:8080；可用 VITE_DISABLE_DEVTOOLS=true 关闭调试浮层。生产镜像构建后由 Nginx 提供 dist，history 路由回退 index.html，API 由同域 `/api/` 代理到 backend 服务。这两个 Vite 配置不改变生产 Nginx；VITE_API_BASE_URL 是构建期变量。

`pnpm run build` 执行 vue-tsc 与 Vite；Dockerfile 调用 build-only，因此镜像构建成功不代替类型检查。Vitest 使用 jsdom 与 API mock；Playwright 使用 Chromium，AI0–AI5 场景以 API 替身验证交互和布局，真实数据库及模型在独立集成验收中验证。实际命令、数据影响及报告位置见[测试指南](../guides/testing.md)。

语言切换使用响应式文案，不再把语言加入根路由组件 key；不通过页面重建刷新标签。通知和 AI 回执按当前语言刷新，并拒绝过期请求覆盖当前交互状态。
