# GitHub OAuth 能力核验与新认证基础设施的取舍依据

查询日期：2026-11-28（Asia/Shanghai）。这是独立资料研究，不是已经实现的产品规格；“首发建议”和“后续候选”均待用户决策。没有读取或借鉴旧 `Oatelauser/jauth-hub` 实现。

研究票：[逐项对照 GitHub 真实能力与候选 OAuth 2.1 / OIDC 清单](https://github.com/Oatelauser/jauth-hub/issues/3)。

## 结论

用户清单混合了 GitHub OAuth Apps、GitHub Apps 的安装与权限模型、GitHub Actions 的工作负载 OIDC，以及标准协议和自定义扩展；不能整体称为“GitHub 标准 OAuth 2.1 功能”。所给文本实际有 **26 个条目（1–25、27，缺 26）**，并非其标题声称的 34 个功能。

新项目适合直接建设 OAuth 2.1 安全基线与 OIDC 认证中心，让未来应用统一接入；可借鉴 GitHub 的开发者应用管理、授权确认、撤销和审计体验，不应复制其历史协议例外，也不应把组织安装平台自动列入登录基础设施的首发范围。

本次查询纠正了几项容易过时的判断：

- **GitHub.com 已支持 PKCE S256**，文档将其列为 strongly recommended；不支持 `plain`。代码换 token 的文档仍要求 `client_secret`，不能据此照搬为本项目公开客户端模型。[G1][G3]
- **GitHub OAuth Apps 现已支持可过期 access token 和 refresh token**：可在应用设置启用，也可请求 `offline_access` 单次启用；access token 为 8 小时，refresh token 按授权文档为 6 个月未使用过期。刷新产生新的一对令牌，旧 refresh token 和旧 access token 失效。旧 GHES 可能不支持，必须检查实际响应。[G1][G2]
- **GitHub 发布了 OAuth/OIDC 形式的发现文档，但没有因此成为通用 OIDC 用户登录提供方**。官方明确说明这些预览文档用于 MCP 客户端发现 OAuth 端点，当前 OAuth 流不实现 OIDC，也不向用户或应用签发 ID Token；Actions 使用另一 issuer 和令牌语义。[G4][G5]
- GitHub 当前 callback 配置允许选择 wildcard matching；关闭时 exact match，打开时允许同主域的子域/子路径。新项目应遵守安全 BCP 的精确匹配要求，不能把 GitHub 的可选兼容行为当作安全标准。[G1][G3][S1]

为避免后续代理沿用旧知识，保留本次 GitHub MCP 读取的关键原文，均来自固定 commit `6dd875c27b0a1262bb71679e979059c80ff8de72`：

> “The access token expires after eight hours, and the refresh token expires after six months without use.” — `authorizing-oauth-apps.md`, Expiring access tokens。
>
> “Once you use a refresh token, that refresh token and the old access token will no longer work.” — 同文件，Refreshing an access token with a refresh token。
>
> “GitHub does not currently implement OpenID Connect in its OAuth flows and does not issue ID tokens for users or apps.” — `github-authentication-discovery-endpoints.md`, Intended use（将源码中的产品模板变量替换为 GitHub）。

## 必须分清的四种产品对象

| 对象 | 它解决的问题 | 对本项目的意义 |
|---|---|---|
| GitHub OAuth App | 用户授权应用访问 GitHub 资源，主要以 scope 限制用户令牌 | 可作为上游第三方登录来源；使用 GitHub 用户稳定 `id` 建立关联 |
| GitHub App | 应用安装到账号/组织，按资源与权限授权；有 installation token、user token 与集中 webhook | 是额外的应用生态/组织授权模型，不能等同于普通 OAuth client |
| GitHub Actions OIDC | 工作流向云平台证明工作负载身份 | 不是“用 GitHub 账号登录”的 OIDC；不能拿它的 issuer 给人类用户登录 |
| GitHub PAT | 用户自己创建、管理、撤销的 API/Git 凭证；分 classic 与 fine-grained | 是独立凭证产品，可复用底层校验与审计，但不是登录迁移步骤，也不是 OAuth 授权模式 |

来源：[G1][G5][G6][G7]。下游应用向 jauth-hub 发起授权，与 jauth-hub 向 GitHub/Google 发起上游登录，是两次不同的协议事务；上游 access token 不可直接充当下游令牌。

## 用户清单逐条核验

“首发建议”表示值得进入首发决策范围，并不表示本研究替用户承诺实施。

| 原编号与条目 | GitHub/标准实际边界 | 建议取舍及必要修正 |
|---|---|---|
| 1. 密码、Passkey、MFA/动态二次验证 | GitHub 有密码、Passkey、2FA；这些属于账户认证。没有查到“请求 admin scope 就统一触发 MFA”的通用 OAuth 保证。[G8][G9] | **拆分决策**：基础登录、恢复流程首发；MFA/Passkey、敏感操作 re-auth 分别定范围。不能把用户密码登录误称为 OAuth password grant；后者应禁用。 |
| 2. OIDC Discovery | OIDC 定义发现机制；GitHub 当前预览发现文档主要服务 MCP，不代表用户 OIDC 登录。[G4][S2] | **首发建议**。issuer 路径必须正确处理；公开支持能力须与实际开启功能一致。Discovery 免去手填端点，不免去客户端注册、信任建立和密钥配置。 |
| 3. JWKS 与签名轮转 | 标准通过发现文档 `jwks_uri` 给出地址，并不强制 `/.well-known/jwks.json`。[S2] | **首发建议**。公开新旧验证公钥的重叠期；签名私钥需受保护且有启停策略。轮转不是简单“新旧私钥随便共存”。 |
| 4. 标准 ID Token | OIDC ID Token 为 JWT；`iss/sub/aud/exp/iat` 为基础必需声明，清单漏了 `iat`。`auth_time` 在 `max_age` 或 Essential Claim 等条件下必需，不是一概必填。[S3] | **首发建议**。明确 nonce、签名、issuer、audience、时效校验；ID Token 不能替代 API access token。GitHub OAuth App 不提供此能力。[G4] |
| 5. UserInfo | OIDC 定义受保护 UserInfo 与 `profile/email` claims；GitHub OAuth 登录使用 `/user` 等 REST API，并非标准 `/userinfo`。[G1][S3] | **首发建议**。声明裁剪与隐私策略在服务端执行；email 缺失、未验证与用户拒绝授权必须有定义。 |
| 6. scope 梯级与前缀 | GitHub scope 不是统一 `[动作]:[资源]`，同时存在 `repo`、`user:email`、`read:org`；GitHub Apps 用 fine-grained permissions 而不是 scopes。[G6][G10] | **首发建议** scope 目录、说明、最小权限；层级是产品语义，不从冒号自动推断继承。最终权限还受用户本身资源权限限制。 |
| 7. 用户可选 scope | GitHub 文档明确 granted scopes 可少于 requested，用户还能修改 token scopes；客户端必须处理不足授权。[G10] | **首发建议** 可理解的 consent 与拒绝路径。可选业务 scopes 与 OIDC 流程必要参数区别处理；不能让前端提交值突破服务端允许集合。 |
| 8. 增量授权 | GitHub 可重新进入授权流请求更多 scope；省略 scope 会复用已授权集合；还有 scope normalization。[G1][G10] | **首发建议** 已授予权限复用、追加请求与拒绝后的行为。没有证据支持一概承诺“只显示新增 scope”；具体交互属于本项目产品决定。 |
| 9. 机密/公开客户端 | OAuth 分类正确；但 confidential 不等于必须 `client_secret`，也可用私钥等认证。GitHub web flow 当前文档仍要求 secret，device flow 不要求。[G1][G3][S1] | **首发建议** 明确 web/BFF、SPA、native、CLI、服务账号 profiles；真正公开客户端不能依赖可提取 secret 证明身份。 |
| 10. 精确 redirect 白名单 | 新项目应遵守 exact match；GitHub 当前可选 wildcard 不是可复制的标准要求。[G1][S1] | **首发建议** 拒绝通配符与开放跳转。native app 还需讨论 claimed HTTPS、应用 scheme、loopback IP 与动态端口；“localhost 以外一律 HTTPS”描述不完整。[S7] |
| 11. 组织安装 | 这是 GitHub Apps 核心模型：installation、资源选择、独立应用身份、权限边界；不是 OAuth Apps scopes 的自然附赠。[G6] | **后续候选**。若需要首发组织能力，先确认组织是资源边界还是隔离身份域，不能默认做多租户 IAM。 |
| 12. Opaque access token/内省 | GitHub token 对调用方作为不透明凭证使用，但不等于 GitHub 开放 RFC 7662 内省。Opaque 是本项目可选令牌策略；RFC 7662 支持查询 active/授权上下文。[G1][S4] | **首发建议** opaque + 受认证内省。部署缓存必须给出撤销传播上限；是否内部 JWT 转换单独决定，不能宣称同时强缓存和绝对即时撤销。 |
| 13. refresh 轮转与重放熔断 | GitHub OAuth Apps 现支持轮转；官方明确旧对失效，但未找到“检测旧 refresh 重放则撤销整家族”的公开保证。BCP 区分 rotation 与泄露检测。[G1][S1] | **首发安全决策**。一旦发行 refresh，就明确并发刷新、重试、原子更新、family 关系与复用响应，不能以“换了一个字符串”声称实现重放防御。 |
| 14. 主动撤销 | GitHub 有按 token 与 authorization 删除的 REST API；这不是统一名为 `/revoke` 的 RFC 7009 协议端点。[G11][S5] | **首发建议** 标准撤销与用户解除授权。服务端可通过状态/删除实现，不强制黑名单；解除授权应明确关联 access/refresh 的范围与缓存传播。 |
| 15. PKCE、禁 implicit/password | GitHub 支持 S256、无 implicit；其 PKCE 是 strongly recommended，不能说 GitHub 对所有 flow 强制。[G1] | **首发建议** 本项目 authorization code 统一强制 S256，禁 implicit/password grant；state/nonce 及回调事务绑定仍需按协议验证。[S1] |
| 16. Phantom Token | 是部署架构模式，不是 GitHub 对外承诺或 OAuth 2.1 必备功能；Curity 的原始模式说明将外部 opaque token 在网关换成供下游使用的 JWT，会引入网关信任、缓存与内部令牌生命周期。[V1][S4] | **后续候选**。首发直接 opaque introspection 足够时不增加转换链。此模式下内部 JWT 不应暴露给浏览器，也不能绕过 audience/撤销策略。 |
| 17. Token Exchange | RFC 8693 是独立扩展，支持 subject/actor、目标 audience/resource、scope；不自带“永远降权”的全部策略。[S6] | **后续候选**。先有真实跨服务委托场景；定义谁能交换、目标受众、权限交集和委托审计。没有证据可把它称为 GitHub OAuth Apps 标准能力。 |
| 18. Header 自愿降权 | 未在核验的 GitHub 官方 OAuth 协议文档发现此通用功能。`X-OAuth-Scopes`/`X-Accepted-OAuth-Scopes` 是响应中的权限信息，不是客户端降权指令。[G10] | **排除原表述**。如需降权，考虑受授权服务器/资源服务器真正执行的短期窄权限 token；客户端自填 Header 不能作为安全保证。 |
| 19. 授权生命周期 webhook | GitHub App 有 `github_app_authorization.revoked` 和 installation 事件；OAuth App 不享有所有资源权限变更的统一通知。[G6][G12] | **后续候选**。事件通知独立于撤销事实；要处理签名、重试、幂等、乱序、接收端 SSRF 与通知失败，不保证“实时必达”。 |
| 20. OIDC back-channel logout | 是 OIDC 可选扩展。它向已注册且支持的 RP 发送带签名 Logout Token；GitHub OAuth 登录不提供此 OIDC 保证。[G4][S8] | **基础退出首发，跨应用登出单独决策**。本地 session、中心 SSO session、下游 RP session 和 token 撤销是不同对象；不能承诺任意第三方全网同步退出。 |
| 21. 动态限流与响应头 | GitHub 有 primary/secondary limits；OAuth token 请求与同用户其他调用共享额度，不是固定 `client_id+user_id` 隔离。`X-RateLimit-*` 是其产品接口，不是 OAuth 必需字段。[G13] | **首发建议** 登录/验证码/token/内省等入口限流；维度和头部按 API 契约定义。考虑代理 IP 可信链、429/Retry-After、防账号枚举和共享 NAT。 |
| 22. 泄露扫描自动作废 | GitHub 自身 token 泄露可自动撤销；自定义 token 的平台扫描需加入 partner program、定义格式、搭建回调验签与撤销服务。[G11][G14] | **首发** 本地日志脱敏、撤销能力；**后续** 平台合作扫描。不以公开 prefix 或创建开源库冒充已接入扫描服务。 |
| 23. 已授权应用看板 | GitHub 提供授权详情/撤销入口，撤销 authorization 会失效关联 tokens。[G1][G11] | **首发页面**。展示应用、granted scopes、授权时间、可得的最近使用记录和撤销反馈；最近访问记录需本项目实际采集，不能凭空展示。 |
| 24. 多 secret 与轮转 | GitHub 最佳实践建议新建 secret、更新应用、删除旧 secret。并未找到 “恰好两个、Current/Pending” 是通用协议规定的证据。[G3] | **首发安全决策** 凭证轮转/撤销；双有效凭证、过渡期限、仅一次显示、哈希存储与审计是本项目模型，不能冒称框架或 GitHub 必备约束。 |
| 25. 安全审计 | GitHub security log 有 `oauth_access`、`oauth_authorization` 等活动；事件名、字段和保留期属于产品约定。[G15] | **首发建议** 登录、授权、撤销、客户端变更、绑定、刷新异常等关键事件。IP 地理位置有误差和隐私成本；绝不记录原始 token/secret/password。 |
| 27. PAT | GitHub PAT 为独立用户凭证，fine-grained 可限制 owner、repositories、permissions，并受组织策略约束；不是迁移兼容协议。[G7] | **后续/独立决策**。如支持，必须有专门创建、一次展示、到期、用途、撤销页面；不默认长期不过期，不将 PAT 作为第三方网页登录方式。 |

## 清单遗漏但影响“以后统一用它登录”的决策

1. **账户生命周期和关联**：注册是否开放、邮箱验证、密码重置、锁定/禁用、账号删除、第三方首次登录创建还是绑定；上游身份采用稳定 `(provider, subject)`，不能仅按可修改用户名/邮箱自动合并。GitHub 官方要求每次登录验证新获取 token 的用户身份，稳定 `id` 作为关联依据。[G1][G3]
2. **服务对服务与设备场景**：`client_credentials` 是本项目可考虑的机器身份场景，不能用用户 PAT 替代全部服务身份；CLI/无浏览器可以考虑 RFC 8628 Device Authorization，同时要有 device code 输入、确认设备信息、拒绝、过期和轮询限流行为。[G1][S9]
3. **会话与前后端分离**：独立前端工程不意味着 access/refresh token 必须放 localStorage。应选择同站反向代理+BFF/服务端 session，或明确 SPA public-client 模型；设置 Secure/HttpOnly/SameSite、CSRF、精确 CORS、登录事务过期/重放保护。GitHub token 端点文档不支持 OPTIONS 预检，浏览器直接换码不能被假定可行。[G1][G3]
4. **授权关系的边界**：client、用户 consent、session、token family、上游身份关联、资源权限是不同实体；撤销其中一个不自动意味着其他全部删除。权限校验不能止于 scope 字符串，仍要检查资源所有权/组织权限。[G6][G10]
5. **协议互操作与生产验收**：发现文档、错误码、授权码单次使用、PKCE、redirect 验证、consent 降权、refresh 并发/重放、撤销可见性、key rotation、公私客户端隔离需可重复验证。资料查询不能替代这些测试。

## 前后端分离页面的最低候选集

以下是待页面决策票确认的可操作页面与状态，不是已实现的路由；实现时必须有独立前端构建和明确后端 API/协议边界。

| 页面/候选路由 | 核心交互及异常状态 |
|---|---|
| 登录 `/login` | 本地登录、GitHub/Google入口、上游取消/故障、账号禁用、已登录用户切换；展示目标应用，防伪装授权 |
| 授权确认 `/consent` | 应用信息、scope说明、选授/拒绝、权限不足与事务失效；不能相信前端直接传回的 client/redirect/scope |
| 账号与绑定 `/account/connections` | 已绑定提供方、添加/解除绑定、冲突与重新认证；防止解除最后一种可用登录方式 |
| 用户安全 `/account/security` | 密码/恢复方式、活跃会话与退出；MFA/Passkey启用后必须配注册、恢复、丢失设备状态 |
| 已授权应用 `/account/authorized-apps` | 权限、授权时间、最近使用、撤销确认和结果 |
| 开发者应用列表与编辑 `/developer/apps` | 创建client、profile、精确redirect、允许scopes、凭证生成/轮转/撤销、secret一次展示 |
| 必要管理端 `/admin` | 用户停用、客户端停用、scope目录、审计查询和提供方配置状态；管理权限与普通登录权限分开 |
| 注册与恢复（条件性） | 若提供本地账户，必须明确注册、邮箱验证、忘记密码与恢复结果页；不能只完成登录入口 |
| 设备授权/PAT（条件性） | 只在相应能力被选入时建立专门页面，不用开发者工具替代用户流程 |

## 资料与证据

所有引用均为官方文档、标准或第一方源码。GitHub MCP 实际执行了 `get_file_contents` 与 `search_code`；主要文档源码固定在 commit **`6dd875c27b0a1262bb71679e979059c80ff8de72`**。同时使用 Python `urllib.request` 在线获取 `docs.github.com`、`raw.githubusercontent.com`、`openid.net`、`rfc-editor.org` 页面，检查当前发布文本与版本条件。

- [G1: GitHub OAuth Apps 授权（在线文档）](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/authorizing-oauth-apps)；[MCP固定源码](https://github.com/github/docs/blob/6dd875c27b0a1262bb71679e979059c80ff8de72/content/apps/oauth-apps/building-oauth-apps/authorizing-oauth-apps.md)。
- [G2: OAuth token expiration 的版本条件](https://github.com/github/docs/blob/6dd875c27b0a1262bb71679e979059c80ff8de72/data/features/oauth-token-expiration.yml)（GitHub.com 与 GHES >=3.23）；[PKCE版本条件](https://github.com/github/docs/blob/6dd875c27b0a1262bb71679e979059c80ff8de72/data/features/pkce_support.yml)（本次仅标 GitHub.com/ghec）。
- [G3: OAuth App 安全最佳实践](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/best-practices-for-creating-an-oauth-app)；[固定源码](https://github.com/github/docs/blob/6dd875c27b0a1262bb71679e979059c80ff8de72/content/apps/oauth-apps/building-oauth-apps/best-practices-for-creating-an-oauth-app.md)；[可选 wildcard 匹配源码](https://github.com/github/docs/blob/6dd875c27b0a1262bb71679e979059c80ff8de72/data/reusables/apps/redirect-uri-wildcard-matching.md)。
- [G4: GitHub Authentication Discovery 的用途和限制](https://docs.github.com/en/apps/github-authentication-discovery-endpoints)；[MCP固定源码](https://github.com/github/docs/blob/6dd875c27b0a1262bb71679e979059c80ff8de72/content/apps/github-authentication-discovery-endpoints.md)。本次 GET [实际metadata](https://github.com/login/oauth/.well-known/openid-configuration) 成功，JSON虽含 `openid` 和 `jwks_uri`，不能覆盖官方明确写出的“不签发ID Token”限制。官方还警告数据驻留环境和部分 GHES 上的元数据含不正确信息，不能仅因 URL 可访问就信任配置。
- [G5: GitHub Actions OIDC](https://docs.github.com/en/actions/concepts/security/openid-connect)。
- [G6: GitHub Apps 与 OAuth Apps 对比](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/differences-between-github-apps-and-oauth-apps)；[固定源码](https://github.com/github/docs/blob/6dd875c27b0a1262bb71679e979059c80ff8de72/content/apps/oauth-apps/building-oauth-apps/differences-between-github-apps-and-oauth-apps.md)。
- [G7: PAT 管理](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/managing-your-personal-access-tokens)。
- [G8: GitHub 2FA](https://docs.github.com/en/authentication/securing-your-account-with-two-factor-authentication-2fa/configuring-two-factor-authentication)。
- [G9: GitHub Passkeys](https://docs.github.com/en/authentication/authenticating-with-a-passkey/about-passkeys)。
- [G10: OAuth scopes、用户降权与normalization](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/scopes-for-oauth-apps)；[MCP固定源码](https://github.com/github/docs/blob/6dd875c27b0a1262bb71679e979059c80ff8de72/content/apps/oauth-apps/building-oauth-apps/scopes-for-oauth-apps.md)。
- [G11: GitHub token过期与撤销](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/token-expiration-and-revocation)；[应用凭证REST API](https://docs.github.com/en/rest/apps/oauth-applications)。
- [G12: github_app_authorization webhook](https://docs.github.com/en/webhooks/webhook-events-and-payloads#github_app_authorization)。
- [G13: REST API限流](https://docs.github.com/en/rest/using-the-rest-api/rate-limits-for-the-rest-api)。
- [G14: Secret Scanning Partner Program](https://docs.github.com/en/code-security/tutorials/secret-scanning-partner-program)；[MCP固定源码及官方验签示例](https://github.com/github/docs/blob/6dd875c27b0a1262bb71679e979059c80ff8de72/content/code-security/tutorials/secret-scanning-partner-program.md)。
- [G15: GitHub安全日志](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/reviewing-your-security-log)。
- [S1: RFC 9700 OAuth 2.0 Security BCP](https://www.rfc-editor.org/rfc/rfc9700.html)，特别是redirect匹配、PKCE、refresh rotation与复用检测。
- [S2: OIDC Discovery 1.0](https://openid.net/specs/openid-connect-discovery-1_0.html)。
- [S3: OIDC Core 1.0](https://openid.net/specs/openid-connect-core-1_0.html)，§2 ID Token、§5 UserInfo与claims。
- [S4: RFC 7662 Token Introspection](https://www.rfc-editor.org/rfc/rfc7662.html)。
- [S5: RFC 7009 Token Revocation](https://www.rfc-editor.org/rfc/rfc7009.html)。
- [S6: RFC 8693 Token Exchange](https://www.rfc-editor.org/rfc/rfc8693.html)。
- [S7: RFC 8252 OAuth 2.0 for Native Apps](https://www.rfc-editor.org/rfc/rfc8252.html)。
- [S8: OIDC Back-Channel Logout 1.0](https://openid.net/specs/openid-connect-backchannel-1_0.html)。
- [S9: RFC 8628 Device Authorization Grant](https://www.rfc-editor.org/rfc/rfc8628.html)。
- [V1: Curity 对 Phantom Token 模式的第一方说明](https://curity.io/resources/learn/phantom-token-pattern/)；这是模式发布方资料，不是 GitHub 或 IETF 标准。

## 验证边界

已完成在线文档、GitHub MCP 源码和公开 discovery JSON 核验；未注册测试 OAuth/GitHub App，未执行真实用户授权、refresh重放、webhook投递或token撤销，因此不把文档声明表述为端到端实测。没有获得 GitHub 私有服务端实现，不能证明其内部存储、令牌家族撤销或微服务 JWT 架构。“未发现”表示本次核验的公开文档未提供保证，不是数学意义的不存在。

页面抓取曾使用过两个错误根路径并收到404，随后根据官方发现文档读取正确路径；secret-scanning旧源码路径404后通过GitHub MCP搜索定位到当前路径。本次没有留下抓取缓存或临时脚本。OAuth 2.1 draft状态页面的一次HTTPS读取失败，本报告不据此声称其最终RFC发布状态；协议版本基线由Spring/标准研究票另行收口。
