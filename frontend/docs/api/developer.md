# 开发者应用接口

开发者接口使用同源会话 Cookie。所有成功 JSON 响应采用 Spring Plus 的 `{code,message,data,success}`，前端在 `src/api/developer.ts` 验证其业务数据。写入前读取 `GET /api/session/csrf`，把令牌放入 `X-CSRF-TOKEN` 请求头。

| 方法与路径 | 请求 | `data` |
| --- | --- | --- |
| `GET /api/developer/context` | 无 | `{canManage,admin}` |
| `GET /api/developer/apps` | 无 | `{applications,resources}` |
| `POST /api/developer/apps` | `{name,profile,resourceId,redirectUris,scopes}` | `{application,clientSecret?}` |
| `PUT /api/developer/apps/{id}` | `{name,redirectUris,scopes}` | 更新后的 `application` |
| `POST /api/developer/apps/{id}/rotate` | 无 | `{application,clientSecret,previousValidUntil?}` |
| `POST /api/developer/apps/{id}/disable` | 无 | 停用后的 `application` |
| `POST /api/developer/apps/{id}/replace-secret` | 无 | `{application,clientSecret}`，应用保持停用 |
| `POST /api/developer/apps/{id}/enable` | 无 | 启用后的 `application` |

应用数据包含 `id`、`clientId`、`name`、`profile`、`resourceId`、`redirectUris`、`scopes`、`enabled`。资源包含 `id`、`name` 和可选权限列表，每个权限提供 `id`、`label`、`description`。客户端类型为 `confidential` 或 `public`。客户端类型与目标 API 在创建时确定。

HTTP `401` 提示重新登录，`403` 提示需要开发者权限，`400` 提示核对登记条件，`404` 或 `409` 提示刷新列表。写入结果不明确时，页面提示查看最新状态，重复请求由用户重新发起。密钥只从对应成功响应进入一次性对话框，离开时清理页面中的值。
