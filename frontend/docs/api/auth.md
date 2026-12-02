# 登录与授权接口

接口与页面由同一来源提供。前端在 `src/api/authorization.ts` 校验响应，浏览器使用原生表单作同源 POST。

| 接口 | 请求 | 响应 |
| --- | --- | --- |
| `GET /api/session/csrf` | 现有浏览器会话 | `token`、`parameterName` 与 `authenticated` |
| `POST /api/session/login` | 表单提交 `username`、`password` 与当前 CSRF 字段 | 登录后继续原请求，凭据错误返回登录页。过期提示用户从应用重新发起 |
| `GET /api/authorization/consent` | 单个授权交互 `state` | `clientId`、`clientName`、`state`，以及带标识、说明、必需标记和已授权标记的权限列表 |
| `POST /oauth2/authorize` | 表单提交 `client_id`、`state` 与 CSRF 字段。允许时附上本次选中的 `scope` 字段 | 后端校验会话与授权上下文后，按 OAuth 协议返回已登记的应用回调 |

授权请求失效时展示 404 提示。登录失效时展示 401 提示。网络故障保留重新检查入口。用户拒绝时发送单独的表单，表单未选中任何权限。页面根据后端已认证字段显示登录状态。
