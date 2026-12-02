# 接入 GitHub 和 Google 登录

在对应平台创建客户端，把回调地址填为部署的 `JAUTH_ISSUER` 加上以下路径。生产使用实际对外的 HTTPS 地址。

| 提供方 | 回调路径 | 部署环境变量 |
| --- | --- | --- |
| GitHub OAuth App | `/login/oauth2/code/github` | `JAUTH_GITHUB_CLIENT_ID`、`JAUTH_GITHUB_CLIENT_SECRET` |
| Google Web OAuth 客户端 | `/login/oauth2/code/google` | `JAUTH_GOOGLE_CLIENT_ID`、`JAUTH_GOOGLE_CLIENT_SECRET` |

每个提供方的 ID 和密钥需成对配置。重启后，独立前端从同源 API 读取已配置的提供方，自动显示对应登录入口。密钥通过服务进程环境注入。生产代理参考 [Nginx 示例](../deploy/nginx/jauth-locations.conf) 将回调转发至后端，回调查询参数里有一次性授权码，应关闭该路径的完整 URL 日志。

## 首次使用与账号绑定

- 已有本地账号的用户先登录，在「登录方式」中确认本地密码，再选择 GitHub 或 Google 完成绑定。之后可用已绑定的身份登录同一账号。
- 第一次使用未绑定的提供方时，只有 `JAUTH_EXTERNAL_SIGNUP_ENABLED=true` 且符合邮箱策略才可开户。用户须在确认页选择本地用户名并明确提交。默认关闭首次开户。
- `JAUTH_ACCOUNT_MAIL_POLICY` 默认 `verified-email`。将 `JAUTH_TRUST_GOOGLE_VERIFIED_EMAIL` 显式设为 `true` 后，Google ID Token 中经签名验证的已验证邮箱可用于开户。需要补做邮件验证的用户，当前可使用现有本地账号绑定。无邮件内网选择 `no-mail` 可创建无邮箱的第三方账号。
- 联系邮箱已被占用时，使用原账号登录后绑定。身份匹配依据 GitHub 用户 ID 或 Google 的签发者和主体标识。

GitHub 请求 `read:user`，Google 请求 `openid email`。回调成功后创建或复用对应的本地账号会话，上游令牌不保存在本地会话中。
