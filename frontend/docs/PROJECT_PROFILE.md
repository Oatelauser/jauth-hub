# JAuth Hub 前端

独立 Vue 3、TypeScript、Vite 和 Element Plus 应用。开发与本地预览使用同域代理。生产静态构建目录为 `dist/`。前端约定参考 AI Front Spec 的 `docs/rules/FRONTEND_CONVENTIONS.md`。

在 `frontend/` 用 Node 22.12 或更新版本运行 `npm ci`、`npm run typecheck` 和 `npm run build`。`npm run dev` 监听 `localhost:5173`，默认转发后端到 `http://127.0.0.1:8080`。可在 Vite 进程设置 `JAUTH_DEV_BACKEND` 指定其他开发后端。

| 工程入口 | 位置 |
| --- | --- |
| 页面和组件 | `src/App.vue`，Element Plus 按需引入 |
| 文案 | `src/locales/messages.ts`，简体中文为当前界面语言，预留英文 |
| 主题 | `src/styles/tokens.css` |
| 数据边界 | `src/api/readiness.ts` 校验 Actuator 响应并转换为页面状态 |
| 图标 | 首个页面使用文字和装饰图片 |
| 设计与验收 | [登录入口](design/sign-in.md) |