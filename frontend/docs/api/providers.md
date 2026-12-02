# 第三方登录提供方管理接口

`src/api/providerAdmin.ts` 以 Spring Plus 包装和同源会话调用管理员接口。写请求从 `/api/session/csrf` 获取令牌，并携带 `X-CSRF-TOKEN`。

| 方法与路径 | 请求 | 成功响应的 `data` |
| --- | --- | --- |
| `GET /api/admin/providers` | 无 | `{providers,allowedIssuers}` |
| `POST /api/admin/providers` | `{id,kind,displayName,issuer?,clientId,clientSecret,enabled,trustVerifiedEmail}` | 提供方配置 |
| `PUT /api/admin/providers/{id}` | `{expectedVersion,displayName,clientId,clientSecret?,enabled,trustVerifiedEmail}` | 更新后的提供方配置 |
| `PUT /api/admin/providers/{id}/enabled` | `{expectedVersion,enabled}` | 更新后的提供方配置 |

配置包含 `id`、`kind`、`displayName`、`issuer`、`clientId`、`enabled`、`trustVerifiedEmail`、`version`、`source`、`callbackUri` 和 `hasSecret`。可选的 `available` 表示当前能否投放这个入口。密钥由请求提交，浏览器从配置响应中读取密钥是否存在。

提供方类型为 `github`、`google` 或 `oidc`。通用 OIDC 使用 `oidc-` 前缀和允许的签发者。更换客户端 ID 时提交匹配的新密钥。`409` 提示重新读取版本。`403` 携带 `reauth_required` 时引导管理员重新登录。

登录页读取 `GET /api/session/providers` 的 `{id,name}` 列表。账号绑定沿用 `/api/account/upstream/{id}/bind`，通用提供方绑定成功后返回 `/account/connections?bound=oidc`。
