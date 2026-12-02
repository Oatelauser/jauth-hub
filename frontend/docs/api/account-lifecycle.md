# 账号管理接口

`src/api/accountLifecycle.ts` 依据首版账号生命周期接口校验 `SimpleResponse.data`。所有写请求携带同域会话与 CSRF，正文格式为 JSON。

| 方法与路径 | 请求 | 成功响应数据 |
| --- | --- | --- |
| `GET /api/account/deletion` | 登录会话 | `{state, requestedAt}` |
| `POST /api/account/deletion` | `{confirmed: true}` | `{state, requestedAt}` |
| `GET /api/admin/accounts` | 可选 `q`、`deletionState` | `ManagedAccount[]` |
| `GET /api/admin/accounts/{id}` | 账号标识 | `{account: ManagedAccount, applications: OwnedApplication[]}` |
| `POST /api/admin/accounts/{id}/enable` 或 `/disable` | `{confirmed: true}` | `{status: "APPLIED" \| "UNCHANGED"}` |
| `POST /api/admin/accounts/{id}/deletion/begin` 或 `/deletion/complete` | `{confirmed: true}` | `{status}` |
| `POST /api/admin/accounts/{id}/apps/{appId}/transfer` | `{confirmed: true, recipientId}` | `{status}` |
| `POST /api/admin/accounts/{id}/apps/{appId}/dispose` | `{confirmed: true}` | `{status}` |

删除状态为 `NONE`、`REQUESTED`、`PROCESSING`、`COMPLETED`。列表支持 `REQUESTED` 和 `PROCESSING` 两种删除进度筛选。`ManagedAccount` 包含账号标识、可空登录名和邮箱、启用状态、角色、凭据是否设置和三个删除阶段时间。`OwnedApplication` 包含应用 ID、客户端 ID、名称、启用状态和类型。完成删除后详情使用保留的标识和时间。

管理操作经目标状态和权限校验。`401` 引导登录，`403 reauth_required` 引导退出并重新认证，权限拒绝与状态变更提供明确反馈。暂时无法确认结果时，用户可重新读取账号状态。

## 安全审计

`GET /api/admin/audit` 需要管理员会话，支持精确筛选 `eventType`、`actorAccountId`、`targetAccountId`，以及可选 `cursor` 与 `limit`。`limit` 默认 50，最大 100。响应数据为 `{entries, nextCursor}`。前端沿用当前筛选条件获取后续页面，读取失败时保留已展示结果。

`src/api/securityAudit.ts` 校验事件标识、事件类型和时间。操作者、目标账号、已登记应用、登录提供方、连接地址和客户端信息可以为空。页面只展示审计接口返回的字段。
