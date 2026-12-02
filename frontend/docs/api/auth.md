# 登录与授权接口

接口与页面由同一来源提供。前端在 `src/api/authorization.ts` 和 `src/api/registration.ts` 校验响应。需要后端导航的操作通过原生表单提交，展示同页结果的操作使用同源请求。

| 接口 | 请求 | 响应 |
| --- | --- | --- |
| `GET /api/session/csrf` | 现有浏览器会话 | `token`、`parameterName` 与 `authenticated` |
| `POST /api/session/login` | 表单提交 `username`、`password`、用户选中时的 `remember=true` 以及当前 CSRF 字段 | 根据验证阶段进入双重验证、初次设置或继续原请求。凭据错误返回登录页，过期提示用户从应用重新发起 |
| `POST /api/session/logout` | 已登录会话通过表单提交当前 CSRF 字段 | 结束当前会话并返回登录页 |
| `GET /api/session/providers` | 无 | 已启用的第三方登录方式数组，每项包含 `id`、`name` |
| `GET /oauth2/authorization/{provider}` | 用户选择 GitHub 或 Google。仅选中保持登录时附上 `remember=true` | 后端开始上游 OAuth 流程 |
| `GET /api/session/external-signup` | 浏览器会话中的待确认开户请求 | `confirmationId`、`providerName`、`eligibility`、可为空的 `maskedEmail`。请求失效返回 404 |
| `POST /api/session/external-signup` | 表单提交 `username`、`confirmationId` 与当前 CSRF 字段 | 完成开户后建立本地会话，有原授权请求时恢复该请求 |
| `POST /api/session/external-signup/cancel` | 表单提交 `confirmationId` 与当前 CSRF 字段 | 结束开户交互并返回登录页 |
| `GET /api/account/upstream` | 已登录会话 | `canConfirmWithPassword` 和 `providers`，每一项返回 `id`、`name`、`bound`、`enabled` |
| `POST /api/account/upstream/{provider}/bind` | 表单提交当前账号的 `password` 与 CSRF 字段 | 校验本地密码后进入上游绑定流程，最终回到 `/account/connections` |
| `GET /api/authorization/consent` | 单个授权交互 `state` | `clientId`、`clientName`、`state`，以及带标识、说明、必需标记和已授权标记的权限列表 |
| `POST /oauth2/authorize` | 表单提交 `client_id`、`state` 与 CSRF 字段。允许时附上本次选中的 `scope` 字段 | 后端校验会话与授权上下文后，按 OAuth 协议返回已登记的应用回调 |

授权请求失效时展示 404 提示。登录失效时展示 401 提示。网络故障保留重新检查入口。用户拒绝时发送单独的表单，表单未选中任何权限。页面根据后端已认证字段显示登录状态。

- 登录页的 `upstream` 参数取值为 `error`、`expired` 或 `disabled`，与本地密码错误分别显示。登录方式列表暂时不可用时，本地登录仍可使用。
- 待开户的 `eligibility` 取值为 `ready`、`closed` 或 `verified_email_required`。仅 `ready` 提供确认表单，用户只需填写本地用户名。无邮件部署的开户可以没有 `maskedEmail`。确认和取消都携带页面读取时的 `confirmationId`，到期或被新请求替换后返回 `error=expired`。开户页还会根据 `error=username|conflict|unavailable` 显示后端失败原因。
- 绑定只向可使用本地密码重新认证的会话提供，并列出已绑定但停用的第三方身份。回传 `bound` 与已绑定的实际状态匹配后显示成功提示。`error=password|unavailable|conflict|expired` 对应绑定失败提示。

## 应用授权与会话

| 接口 | 请求 | 响应 |
| --- | --- | --- |
| `GET /api/account/authorizations` | 已登录会话 | `applications` 数组。每项含 `id`、`clientId`、`name`、`scopes` 和可为空的 `lastUsedAt`。未登录返回 401 |
| `POST /api/account/authorizations/revoke` | 用户确认后通过表单提交所选授权的 `id` 与当前 CSRF 字段 | 返回 `/account/apps?revoked`，或 `/account/apps?error=expired\|unavailable` |
| `POST /api/account/sessions/revoke-all` | 用户确认后通过表单提交当前 CSRF 字段 | 返回 `/login?all-devices`，或 `/account/connections?session=expired\|unavailable` |

撤销应用授权后重新读取列表。全设备退出后使用登录页显示结果。应用授权记录可供重新登录后使用。

## 双重验证

| 接口 | 请求 | 响应 |
| --- | --- | --- |
| `GET /api/session/mfa` | 当前浏览器会话 | `interactionId` 和 `stage=challenge\|required-setup\|setup\|recovery-codes`。当前无交互时返回 404 |
| `POST /api/session/mfa/verify` | `interactionId`、`method=totp\|recovery`、`code` 和 CSRF 字段 | 继续原请求，或返回 `/auth/mfa?error=bad_code\|expired\|unavailable\|rate_limited` |
| `POST /api/session/mfa/setup` | `interactionId` 和 CSRF 字段 | `setupId`、手动密钥 `secret`、验证器 URI `uri` |
| `POST /api/session/mfa/enroll` | `interactionId`、`setupId`、`code` 和 CSRF 字段 | 一次性交付 `recoveryCodes`。错误包括无效验证码的 400、过期的 409、限流的 429 和暂不可用的 503 |
| `POST /api/session/mfa/complete` | `interactionId` 和 CSRF 字段 | 继续原请求或返回登录方式页 |
| `POST /api/session/mfa/cancel` | `interactionId` 和 CSRF 字段 | 退出当前交互 |
| `GET /api/account/mfa` | 已登录会话 | `enrolled`、`canConfirmWithPassword`。未登录返回 401 |
| `POST /api/account/mfa/start` | `password` 和 CSRF 字段 | 进入 `/auth/mfa/setup`，或返回 `/account/connections?mfa=password\|unavailable\|enrolled` |

## 本地注册

| 接口 | 请求 | 响应 |
| --- | --- | --- |
| `GET /api/session/registration` | 无 | `enabled`、`emailRequired`、`available`。登录页按 `enabled` 显示注册入口 |
| `POST /api/session/registration` | `username`、`password`、按策略填写的 `email`、CSRF 字段 | 201 `created` 或 202 `verification_sent` |
| `POST /api/session/registration/verify` | 邮件中的 `token` 和 CSRF 字段 | 201 `created`，或 400 `invalid_verification`、409 `account_conflict` |

注册错误使用 `code` 字段。注册页按无效输入、注册关闭、账号冲突和邮件不可用给出对应提示。验证链接为 `/register/verify#token=…`，需在发起注册的浏览器中打开。页面读取后从当前地址栏去掉片段，用户明确确认后才提交。
