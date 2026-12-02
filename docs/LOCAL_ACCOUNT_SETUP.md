# 本地注册与首个管理员

## 注册策略

本地自助注册和第三方首次开户独立开关，默认关闭。使用 `JAUTH_LOCAL_SIGNUP_ENABLED=true` 开放本地注册。

| `JAUTH_ACCOUNT_MAIL_POLICY` | 本地注册行为 |
| --- | --- |
| `verified-email`（默认） | 使用发起注册的浏览器打开验证邮件并在 15 分钟内确认。确认成功后可返回登录。 |
| `no-mail` | 用户提交用户名和密码后可直接登录。适用于无法发送邮件的内网。 |

用户名可使用英文字母、数字、下划线、点和连字符，长度 1 至 96 个字符。密码至少 12 个字符，UTF-8 编码最长 72 字节。

邮件模式需配置 `JAUTH_MAIL_FROM` 和 Spring Boot 的 `spring.mail.host`。可使用 `SPRING_MAIL_HOST`、`SPRING_MAIL_PORT`、`SPRING_MAIL_USERNAME`、`SPRING_MAIL_PASSWORD` 传入服务地址及凭据。按邮件服务要求启用认证和 TLS。项目默认给 SMTP 和 SMTPS 设置 5 秒的连接、读和写超时。[Spring Boot 邮件配置](https://docs.spring.io/spring-boot/reference/io/email.html)

验证邮件指向实际对外的 `JAUTH_ISSUER`。每个邮箱两次发送申请至少间隔一分钟。验证邮件过期后可以重新申请。邮件不可用时，验证模式的注册会报告暂不可用。

## 管理员初始化

部署方创建受权限保护的 UTF-8 属性文件，将路径传入 `JAUTH_ADMIN_BOOTSTRAP_FILE`，再启动认证中心。

```properties
username=platform-admin
passwordHash=<离线生成的 BCrypt 密码摘要>
```

BCrypt 摘要的工作因子使用 10 至 16。使用 `verified-email` 策略时，部署方须先核验管理员联系邮箱，再填入 `verifiedEmail`。采用 `no-mail` 策略时可省略邮箱。选择未被占用的用户名。初始化完成后可移除文件和配置，使用设定的密码登录并完成强制 TOTP。

数据库永久记录首次初始化结果。双实例启动共用同一个数据库时，最多创建一个管理员。即使最初的管理员后来被删除，再挂载文件也不会重新执行初始化。数据库同时保留 `admin.bootstrapped` 审计事件。

`JAUTH_LOCAL_ACCOUNT_FILE` 继续用于导入普通账号和示例。已有普通账号的权限保持原样。

## 密码、验证器和身份恢复

用户从登录页打开「找回密码」。邮件模式会向具备本地密码的账号发送链接，收件地址使用该账号的已验证邮箱。页面统一显示受理结果。链接中的凭据有效 15 分钟，成功使用或再次签发后失效。邮件连接故障时可在配置修复后重试。内网模式下，管理员使用「账号恢复」核验用户身份后签发一次性凭据，由用户在重置页面输入。选择可信渠道交付该凭据，页面退出后需要重新签发才能获取。

已登录用户可在「账号安全」中更改密码。改密和密码重置结束所有本地会话，撤销访问和刷新令牌及未兑换授权码，同时保留原有验证器。用户使用新密码和原有二次验证重新登录。管理员核验后的验证器重置会撤销同范围的访问，清除现有验证器和恢复码。管理员下次登录需要重新设置 TOTP。

「登录方式」支持绑定和解绑第三方身份。敏感操作需要近期登录确认。账号有本地密码时，新增绑定或启用 TOTP 还要输入该密码。解绑前必须保留一种可用登录方式。解绑成功后，请使用保留的方式重新登录。

### 全部管理员失去访问时

部署方进入维护状态，确认目标为当前启用的管理员。将只允许服务进程读取的 UTF-8 属性文件挂载到 `JAUTH_ADMIN_RECOVERY_FILE`。使用新生成的一次性 UUID 和离线生成的 BCrypt 摘要，工作因子使用 10 至 16。

```properties
recoveryId=<新生成的 UUID>
username=<已核验的管理员用户名>
passwordHash=<新密码的 BCrypt 摘要>
```

启动后查验 `admin.emergency_recovered` 审计事件，再从各实例移除文件和环境变量。目标管理员随后使用新密码完成 TOTP 设置。恢复记录由共享数据库保存。执行备份恢复前移除历史应急文件，防止恢复点倒退导致已执行的恢复指令再次出现。

## TOTP 与会话

HTTPS 部署通过 `JAUTH_MFA_KEY_FILE` 挂载仅进程可读的文件，内容为 32 字节随机密钥的 Base64 编码。所有认证实例使用同一份密钥。单机回环开发环境可在数据目录自动生成 `mfa-key.base64`。将此密钥与数据库备份同步保护，缺失时已绑定的 TOTP 和恢复码会失去验证能力。

管理员首次登录须使用验证器完成 TOTP 设置并确认已收到恢复码。以后使用验证码或一次性恢复码登录。普通用户在「登录方式」中验证密码后，可启用 TOTP。恢复码只在生成时显示，请离线保管。

| 会话 | 闲置期限 | 最长期限 |
| --- | --- | --- |
| 普通用户 | `jauth.session.user-idle`，默认 30 分钟 | `jauth.session.user-absolute`，默认 12 小时 |
| 普通用户选择保持登录 | `jauth.session.remembered-idle`，默认 7 天 | `jauth.session.remembered-absolute`，默认 30 天 |
| 管理员 | `jauth.session.admin-idle`，默认 15 分钟 | `jauth.session.admin-absolute`，默认 8 小时 |
