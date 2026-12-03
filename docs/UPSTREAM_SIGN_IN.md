# 接入 GitHub 和 Google 登录

[运行本地演示](UPSTREAM_DEMO.md)，查看测试客户端的回调、启动命令和验证步骤。

在对应平台创建客户端，把回调地址填为部署的 `JAUTH_ISSUER` 加上以下路径。生产使用实际对外的 HTTPS 地址。

| 提供方 | 回调路径 | 部署环境变量 |
| --- | --- | --- |
| GitHub OAuth App | `/login/oauth2/code/github` | `JAUTH_GITHUB_CLIENT_ID`、`JAUTH_GITHUB_CLIENT_SECRET` |
| Google Web OAuth 客户端 | `/login/oauth2/code/google` | `JAUTH_GOOGLE_CLIENT_ID`、`JAUTH_GOOGLE_CLIENT_SECRET` |

每个提供方的 ID 和密钥需成对配置。服务进程环境中的提供方在管理页只读，优先于同名的数据库配置。生产代理参考 [Nginx 示例](../deploy/nginx/jauth-locations.conf) 将回调转发至后端，回调查询参数里有一次性授权码，应关闭该路径的完整 URL 日志。

## 在管理页维护登录方式

管理员完成登录后可以在「接入管理 → 登录提供方」中添置 GitHub、Google 或已批准的 OIDC 提供方。页面会显示精确回调地址，先在上游登记它，再填入客户端 ID 和密钥。保存并启用后，登录页下次打开时读取新入口，无需重启。修改配置须满足最近重新认证要求。[管理员 TOTP 设置](LOCAL_ACCOUNT_SETUP.md#totp-与会话)

数据库配置的密钥使用 `JAUTH_MFA_KEY_FILE` 加密保护，部署的多个节点需要同一份密钥材料。编辑时留空会沿用现有密钥。更换上游客户端 ID 时须同时提交新密钥。停止提供方会收起登录按钮，已有身份绑定保留。切换配置期间尚未完成的授权需重新发起。

## 接入内网 OIDC

| 部署环境变量 | 用途 |
| --- | --- |
| `JAUTH_OIDC_ALLOWED_ISSUERS` | 以逗号分隔的完整 HTTPS issuer。管理员选择其中一个生成提供方。 |
| `JAUTH_OIDC_ALLOWED_ORIGINS` | 发现文档的授权、令牌、公钥或用户资料端点确实分布在其他主机时，登记那些额外 HTTPS 来源。默认仅使用批准 issuer 所在的来源。 |
| `JAUTH_OIDC_CA_FILE` | 可选企业 CA PEM 文件。只用于通用 OIDC 的 HTTPS 验证，并继续校验证书主机名。 |

通用提供方标识以 `oidc-` 开头，上游登记的回调是 `JAUTH_ISSUER` 加 `/login/oauth2/code/` 和该标识。配置保存时通过 HTTPS 校验发现文档，issuer 必须完全匹配。既有提供方的 issuer 保持稳定，新身份源使用新标识。

如果上游 A 也是 JAuth Hub，在 A 给 B 登记机密客户端，目标选「用户身份资料」，并按需允许 `openid` 和 `email`。用户在 B 主动选择「使用 A 登录」时，可复用已有 A 会话；B 仍独立检查账户、开户和 MFA 规则。

## 首次使用与账号绑定

- 已有本地账号的用户先登录，在「登录方式」中确认本地密码，再选择 GitHub 或 Google 完成绑定。之后可用已绑定的身份登录同一账号。
- 第一次使用未绑定的提供方时，须开放「第三方首次开户」并满足邮箱策略。用户在确认页选择本地用户名并明确提交。该开关默认关闭，可由管理员维护，也可由部署方通过 `JAUTH_EXTERNAL_SIGNUP_ENABLED` 固定。
- `JAUTH_ACCOUNT_MAIL_POLICY` 默认 `verified-email`。管理页可对 Google 或可信 OIDC 显式启用对已验证邮箱的信任。部署声明的 Google 通过 `JAUTH_TRUST_GOOGLE_VERIFIED_EMAIL` 开启信任。没有可信已验证邮箱的用户，在首次开户页填写邮箱，并在发起登录的浏览器打开邮件链接完成确认。邮件确认沿用本次第三方登录的 10 分钟有效期，重发不会延长。发送依赖 [邮件配置](LOCAL_ACCOUNT_SETUP.md)。无邮件内网选择 `no-mail` 可创建无邮箱的第三方账号。
- 联系邮箱已被占用时，使用原账号登录后绑定。身份匹配依据 GitHub 用户 ID 或 Google 的签发者和主体标识。

GitHub 请求 `read:user`，Google 请求 `openid email`。回调成功后创建或复用对应的本地账号会话，上游令牌不保存在本地会话中。
