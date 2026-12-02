# 应用与权限管理接口

`src/api/admin.ts` 校验管理目录和账号数据。`src/api/portal.ts` 读取 Spring Plus 的 `{code,message,data,success}` 包装。写入请求携带同源会话 Cookie 和从 `/api/session/csrf` 获取的 `X-CSRF-TOKEN`。

| 方法与路径 | 请求 | 成功响应的 `data` |
| --- | --- | --- |
| `GET /api/developer/context` | 无 | `{canManage,admin}` |
| `GET /api/admin/catalog` | 无 | `{resources,scopes}` |
| `POST /api/admin/catalog/resources` | `{id,name}` | `{resource,clientSecret}` |
| `POST /api/admin/catalog/scopes` | `{id,resourceId,name,description}` | 新建的权限 |
| `PUT /api/admin/catalog/scopes/enabled` | `{id,enabled}` | `{enabled}` |
| `GET /api/admin/developers?query=` | 账号名前缀，最多 96 字符 | `{accounts}`，最多 50 项 |
| `PUT /api/admin/developers/{id}` | `{enabled}` | `{enabled}` |

系统资源没有 `introspectionClientId`。通用权限的 `resourceId` 为 `null`。登记资源 API 时，仅在成功响应中获取一次客户端密钥。

普通 `403` 表示当前账号缺少管理权限。`403` 同时返回 `reauth_required` 时，页面提供退出并重新登录的入口。重新登录后由管理员明确发起操作。
