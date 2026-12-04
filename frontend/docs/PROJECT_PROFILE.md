# JAuth Hub 前端

独立 Vue 3、TypeScript、Vite 和 Element Plus 应用。开发与本地预览使用同域代理。生产静态构建目录为 `dist/`。前端约定参考 AI Front Spec 的 `docs/rules/FRONTEND_CONVENTIONS.md`。

在 `frontend/` 用 Node 22.12 或更新版本运行 `npm ci`、`npm run typecheck` 和 `npm run build`。开发服务器监听 IPv4 回环端口 5173，浏览器使用与发行者一致的 `http://localhost:5173`。协议请求默认转发到 `http://127.0.0.1:8080`，可在 Vite 进程设置 `JAUTH_DEV_BACKEND` 指定其他开发后端。

| 工程入口 | 位置 |
| --- | --- |
| 页面和组件 | `src/App.vue`、`src/pages/`，Element Plus 按需引入 |
| 文案 | `src/locales/messages.ts`，简体中文为当前界面语言，预留英文 |
| 主题 | `src/styles/tokens.css` |
| 数据边界 | `src/api/authorization.ts` 校验登录与授权数据，`src/api/registration.ts` 校验注册接口，`src/api/recovery.ts` 校验恢复接口，`src/api/developer.ts`、`src/api/admin.ts` 与 `src/api/providerAdmin.ts` 校验管理接口，`src/api/readiness.ts` 检查服务状态 |
| 图标 | `src/components/PortalIcon.vue` 使用第三版原型的图标子集，许可证随构建分发。登录页与账号概览复用第三版庭院插图 |
| 设计与验收 | [登录与授权](design/sign-in.md) · [浏览器接口](api/auth.md) · [开发者应用](design/developer-apps.md) · [应用与权限管理](design/admin-catalog.md) · [第三方登录提供方](design/admin-providers.md) · [账号恢复](design/account-recovery.md) · [恢复接口](api/recovery.md) · [账号管理](design/account-lifecycle.md) · [账号管理接口](api/account-lifecycle.md) |

账号、开发者和管理页面使用已审核第三版的顶部工作区切换、当前位置和页面搜索。导航按后端返回的会话权限展示。登录、OAuth 同意、注册与二次验证使用单独的流程布局。账号概览展示真实授权及登录方式。原型中的近期个人活动和设备统计没有面向个人的读取接口，概览提供现有会话管理入口。
