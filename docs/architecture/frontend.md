# 前端架构

核对日期：2026-11-19；代码基线：`7a0db25`。

前端包名 `frontend`，Vue 3 Composition API、TypeScript 6、Vite 8、Pinia、Vue Router、Axios、Tailwind CSS 4。依赖由 pnpm 11.16.0 管理；精确解析版本见 pnpm-lock.yaml，不能把 package.json 的版本范围当成全部安装版本。

## 代码与路由

| 入口 | 职责 |
| --- | --- |
| `frontend/src/main.ts` / `App.vue` | 注册 Pinia、Router、Toast，承载页面切换 |
| `router/index.ts` | 懒加载页面、认证和管理员守卫、兜底跳转首页 |
| `pages/auth` | 登录、注册、激活、忘记/重置密码、邮箱确认 |
| `pages/user` | 首页、座位、预约列表和详情、候补、通知、个人资料 |
| `pages/admin` | 仪表盘、用户列表详情、预约、审核、图书馆、座位、规则、审计 |
| `layouts` / `components` | 用户/管理/认证布局，可复用控件及预约、座位组件 |
| `stores` / `api` / `types/api.ts` | 身份与未读数、请求封装、响应类型 |

公开路由有 `/`、`/seats` 和认证邮件页面；`/reservations`、`/reservations/:id`、`/waitlists`、`/notifications`、`/profile` 需登录。`/admin` 的嵌套路由统一要求管理员，布局常驻。

守卫发现有 access token 但无 currentUser 时先请求 `/users/me`；恢复失败清理本地认证状态。未认证访问受保护页面会跳转登录并携带 redirect；已登录访问 login/register 根据角色跳转。前端守卫用于交互，真正权限由后端维护。

## 认证与请求

Axios baseURL 默认为 `/api/v1`，超时 15 秒；请求时从 localStorage 读取 accessToken 并附带 Bearer。统一响应拦截器读取业务 code：00000 返回原 AxiosResponse，其他抛出带 code 的 ApiError。

受保护请求遇 A0201 时共用一个 refreshPromise，刷新成功更新两个令牌、发布 `auth:changed` 并重试原请求一次；重试再次失败或刷新失败会清理认证并跳转登录。A0100/A0202/A0601/A0603 也会清理并跳转。公开认证/邮件接口的错误交给当前页面展示，避免将邮件令牌过期当作 access token 过期。

令牌保存在 localStorage，auth store 同步 accessToken、refreshToken、currentUser；收到本页面 `auth:changed` 事件后更新状态。没有跨浏览器标签页 storage 同步或服务端 session 撤销。退出的后端接口不撤销已有 JWT，详见[业务规则](../reference/business-rules.md#账号邮件和审核)。

导出使用 blob；拦截器先检查 Content-Type，JSON 错误仍解码并走统一业务错误逻辑，成功 XLSX 返回原响应供页面下载。请求地址、字段和服务端响应以[接口契约](../reference/api.md)为准。

## 预约与规则表单的一致性

SeatsPage 将筛选草稿与 appliedQuery 分开，校验日期和时间三项同时提供、开始早于结束；请求序号确保旧响应不会覆盖新查询。只有成功查询才更新 appliedQuery，预约弹窗从它取得实际查询时段。桌面与移动筛选共用 SeatFilterFields。

ReserveModal 的满座判断绑定日期/起止时间键。改时间清除旧冲突，重新按新时段尝试预约；仅当前时段已知占用或返回 B0200 时进入候补流程。contextVersion 防止旧请求覆盖新弹窗状态；提交中禁用编辑和关闭。

SystemRulesPage 将读取作用域、请求序号和 loadedScope 绑定。过时响应丢弃，加载失败隐藏可写表单并提供重试；保存复制目标馆 ID 与载荷，提交期间禁用切换，完成后重新读取。继承全局通过有效响应中的 libraryId 为空判断。

预约列表/详情主要依靠后端 can* 字段展示动作；续约成功跳转新子段，签退显示返回的完成记录。当前详情页不会自动随时间重新获取权限，所以跨越时间边界后可能需要刷新，服务端请求仍会再次校验。

## 通知、候补与统计

通知 store 登录后拉取未读数并每 60 秒轮询，退出停止并清零；候补页每 30 秒拉取，卸载后清理定时器，确认/取消后刷新列表。采用 HTTP 轮询，没有 WebSocket、SSE 或浏览器推送。

仪表盘通过用户、ACTIVE 预约、待审核申请列表的 total 汇总三项数值，没有独立统计接口；“活跃预约”当前只统计 ACTIVE，不包含 CHECKED_IN/IN_USE。自动签到提醒尚未实现，枚举与种子通知不代表存在调度能力。

## 构建与测试

Vite 的 `@` 指向 src，开发代理 `/api` 到 localhost:8080。生产镜像构建后由 Nginx 提供 dist，history 路由回退 index.html，API 由同域 `/api/` 代理到 backend 服务。VITE_API_BASE_URL 是构建期变量。

`pnpm run build` 执行 vue-tsc 与 Vite；Dockerfile 调用 build-only，因此镜像构建成功不代替类型检查。Vitest 使用 jsdom 与 API mock；Playwright 使用真实后端和 Chromium。实际命令、数据影响及报告位置见[测试指南](../guides/testing.md)。
