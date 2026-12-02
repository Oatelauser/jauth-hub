# 账号恢复接口

根据首版账号恢复联调契约实现。前端在 `src/api/recovery.ts` 校验响应并映射状态。普通请求为同域会话并用 `no-store`。浏览器表单采用 `application/x-www-form-urlencoded`，管理员写接口使用 JSON。所有写操作都携带 CSRF。

| 方法与路径 | 请求 | 成功响应 |
| --- | --- | --- |
| `GET /api/session/password-recovery` | 无 | `{mode: "email" \| "intranet", available: boolean}` |
| `POST /api/session/password-recovery` | `email` | `202 {status: "accepted"}`，统一确认已接收请求 |
| `POST /api/session/password-recovery/complete` | `token`、`newPassword` | `200 {status: "changed"}` |
| `GET /api/account/security` | 浏览器登录会话 | `{hasPassword: boolean}` |
| `POST /api/account/password` | `currentPassword`、`newPassword` | `200 {status: "changed"}` |
| `POST /api/account/upstream/{id}/unbind` | CSRF 表单 | `303` 跳转到登录页，重新登录后可检查绑定 |
| `GET /api/admin/accounts/recovery-target` | 完整 `username` | `{id, username, hasPassword, mfaEnrolled, intranetRecovery}` 封装在管理 API 响应 `data` 中 |
| `POST /api/admin/accounts/{id}/password-recovery` | `{confirmed: true}` | `data.token` 为只展示一次的重置码 |
| `POST /api/admin/accounts/{id}/mfa-reset` | `{confirmed: true}` | `data.status` 为 `reset` |

`400` 业务错误包括 `invalid_password`、`invalid_current_password`、`invalid_challenge`。`401` 引导登录，`403 reauth_required` 引导退出并重新登录，其余 `403` 按权限或已失效的交互处理。管理员精确查询 `404` 为查无可恢复账号，`409` 为账号状态发生变化。遇到网络错误或 `503` 时，提示稍后确认当前状态，写请求由用户主动重试。

邮件链接通过 `/password/reset#token=…` 传入一次性重置码。页面读取后立即清除片段，提交时只在 POST 正文中发送。内网手动输入重置码。解绑后的成功页为 `/login?identity=unlinked`，失败跳转到 `/account/connections?error=last_method`、`error=reauth` 或 `error=conflict`。绑定和设置二次验证沿用各自的 POST 表单。无本地密码的账号通过近期完成的登录确认，表单不提交 `password`。
