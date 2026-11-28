# Spring 授权服务器当前能力核验

调研日期：2026-11-28（Asia/Shanghai）。对象是从零实现的新认证基础设施；未以旧 `Oatelauser/jauth-hub` 实现为参考。本文是事实研究和设计建议，不是实现完成报告，也不替用户关闭产品决策。

## 1. 结论与版本证据

新项目应沿 **Java 25 + Spring Boot 4.x + Spring Security 内的 Authorization Server** 路线评估，不再以独立 Spring Authorization Server 1.5.x 为新功能基线。

| 项目 | 实际核验结果 | 证据 |
|---|---|---|
| Spring Boot | `4.2.0`，正式发布于 2026-11-19；发布说明将 Security 升至 `7.2.0` | [Boot 发布](https://github.com/spring-projects/spring-boot/releases/tag/v4.2.0) |
| Spring Security | `7.2.0`，正式发布于 2026-11-20；文档 Stable 栏同时列出 7.2.0、7.1.3、7.0.9、6.5.11 | [Security 发布](https://github.com/spring-projects/spring-security/releases/tag/7.2.0)、[官方授权服务器文档](https://docs.spring.io/spring-security/reference/servlet/oauth2/authorization-server/index.html) |
| 独立 SAS | `1.5.8`，发布于 2026-06-09；仓库已迁至 `spring-attic`；官方 README 声明 1.5.x 是最后一代，新功能从 Security 7.0 起继续演进 | [独立 SAS 发布](https://github.com/spring-attic/spring-authorization-server/releases/tag/1.5.8)、[迁移公告](https://spring.io/blog/2025/09/11/spring-authorization-server-moving-to-spring-security-7-0)、[README](https://github.com/spring-attic/spring-authorization-server#readme) |
| Java / Native | Boot 4.2.0 要求至少 Java 17，兼容到 Java 27；Java 25 在范围内。Native 要求 GraalVM 25+，文档列出 Native Build Tools 1.1.18 | [Boot 系统要求](https://docs.spring.io/spring-boot/system-requirements.html) |

**版本查询陷阱：** 本次 GitHub MCP `get_latest_release(spring-security)` 返回维护线 `7.0.9`，并不是最高稳定版本。用 Boot 发布说明、Security `get_release_by_tag(7.2.0)` 和 Stable 文档交叉验证后，才确定 `7.2.0` 存在。不能只用 GitHub “latest” 结果或旧教程锁版本。

这是候选技术基线，不提前替最终技术票锁定依赖。指定第三方库、Java 25 分析工具和 Native 的实际兼容性仍需集成验证。

## 2. 依赖、API 与分离式前端的接缝

Boot 4.2.0 新项目优先使用以下正式 Starter，由 Boot BOM 管理 Security 版本：

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-security-oauth2-authorization-server</artifactId>
</dependency>
```

Boot 源码已验证该 Starter 依赖 Security、Web MVC 和授权服务器自动配置模块：[固定源码](https://github.com/spring-projects/spring-boot/blob/3a36e91f4d92d2e5986092baf8fa1e4848098f01/starter/spring-boot-starter-security-oauth2-authorization-server/build.gradle)。不使用 Boot 时，核心坐标是 `org.springframework.security:spring-security-oauth2-authorization-server`。

**文档差异：** Security 7.2 Getting Started 仍举 `spring-boot-starter-oauth2-authorization-server` 的示例；Boot 4.2 源码已存在上述带 `security` 的正式模块。应以所选 Boot 版本的依赖模型为准，不混抄不同代际 Starter。

Security 7.2 官方入口已提供 `HttpSecurity.oauth2AuthorizationServer(...)` Lambda DSL；OIDC 需要显式启用：

```java
http.oauth2AuthorizationServer(server -> {
    http.securityMatcher(server.getEndpointsMatcher());
    server.oidc(Customizer.withDefaults());
});
```

这只是已核实 API 的说明片段，缺少完整认证、授权、异常处理和页面配置，不是可上线配置。[固定示例](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/docs/modules/ROOT/pages/servlet/oauth2/authorization-server/getting-started.adoc#L156)。不要将旧 `applyDefaultSecurity` 或旧配置包名直接迁入新设计。

核心扩展点包括 `RegisteredClientRepository`、`OAuth2AuthorizationService`、`OAuth2AuthorizationConsentService`、`OAuth2TokenGenerator` 和各端点的 converter / authentication provider / validator / success handler。它们提供协议基础，用户目录、业务权限、客户端自助管理、审计和产品页面仍由项目提供。[官方组件模型](https://docs.spring.io/spring-security/reference/servlet/oauth2/authorization-server/core-model-components.html)。

前后端分离不意味着协议端点全部改为 JSON CRUD。授权与第三方登录仍有标准浏览器跳转；独立前端负责登录、同意授权、账号安全和控制台，后端维护可信的认证/授权事务。必须明确以下三种角色：

- 本项目作为 Authorization Server / OIDC Provider，给下游业务应用签发自己的令牌。
- 本项目作为 OAuth2 / OIDC Client，通过 `oauth2Login(...)` 向 GitHub、Google 登录，再映射到本地身份。
- 下游 API 作为 Resource Server，验证本项目发出的 access token。

不能把 GitHub access token 当成本项目 access token，也不能把 ID Token 当 API 访问凭证。浏览器是否经 BFF 使用 HttpOnly 会话 Cookie，或作为 public client 直接持有访问令牌，是后续前端安全决策，不由“前后端分离”四个字自动决定。[Spring OAuth2 总览](https://docs.spring.io/spring-security/reference/servlet/oauth2/index.html)。

## 3. 能力矩阵：协议支持与产品义务分开

| 能力 | 7.2.0 核验情况 | 新项目仍需决定或实现 |
|---|---|---|
| Authorization Code + PKCE | 原生；默认 `ClientSettings.builder()` 的 `requireProofKey` 已为 `true`；校验只接受 `S256` | 所有客户端配置持续强制，负向测试禁止缺省/降级；不新增 implicit/password grant |
| Client Credentials | 原生 | 机器身份、允许的资源/audience、scope 与凭证轮转政策 |
| Opaque access token | 原生 `OAuth2TokenFormat.REFERENCE` | 持久化、内省权限、撤销一致性、缓存失效和保护存储；默认格式并非自动变为 opaque |
| Refresh token rotation | 原生 `reuseRefreshTokens(false)`；默认是 `true` | token family、已用令牌历史、原子消费、防并发双花、重放熔断全系列不由这个开关完成 |
| Public client refresh | 默认授权码场景不发 refresh token | 前端/BFF 与原生客户端持续登录方案；若扩展需独立安全论证，不能宣传“开轮转即支持 SPA refresh” |
| Introspection / Revocation | 原生标准端点 | 调用方认证和资源隔离、令牌撤销范围、审计与缓存传播；“即时撤销”不能忽略缓存 |
| OIDC Discovery / ID Token / UserInfo | 原生，OIDC 显式启用 | 正确本地 `sub`、claims 来源、scope 裁剪及 opaque access token 在 UserInfo 的认证配置 |
| JWKS | 原生，配置 `JWKSource` 才暴露 | 密钥生成/托管、备份、轮换、旧公钥保留窗口、`kid` 与多副本一致性；不是默认生产级 KMS |
| Consent | 原生协议与 consent service | 前端勾选界面、增量授权提示、必选/可选 scope、实际准许交集；scope 前缀不自动产生继承关系 |
| Device Authorization | 原生，7.2 默认未启用相关端点 | 设备码输入、确认、拒绝、过期页面和抗钓鱼、限流；是否首发由场景决定 |
| Token Exchange / RFC 8693 | 原生 provider 与 token endpoint grant | audience/resource、scope 交集、可代理主体和跨服务信任策略；不能把协议存在等同“自动安全降权” |
| PAR / RFC 9126 | 原生 configurer；调用 `pushedAuthorizationRequestEndpoint(...)` 注册 | 开启策略、客户端支持、请求对象存储和超时；不能因此宣称 JAR 同时支持 |
| DPoP / RFC 9449 | 原生 DPoP-bound access token 支持 | 客户端密钥和资源服务器 proof 验证、重放治理、opaque 组合测试；DPoP proof 自身是 JWT |
| JAR / RFC 9101 | 本次功能矩阵未列出；限定源码检索未取得原生实现证据 | 标为“未证实”，如需要，另做验证，不把搜索零命中当作绝对不存在的证明 |
| Dynamic Client Registration | OAuth2 与 OIDC 原生；默认关闭 | 注册准入、软件信任、初始访问凭证和限额；开发者控制台不要求开放任意动态注册 |
| RP-Initiated Logout | 授权服务器原生 `/connect/logout` | 会话与令牌撤销策略，以及各应用退出行为 |
| Provider 发出 Back-Channel Logout | 本次未发现授权服务器内置完整广播能力 | session/client 关联、Logout Token、重试、幂等、失败隔离；Security Client 接收能力不能算成 Provider 发送能力 |
| 多 client secret 平滑轮换 | `RegisteredClient` 默认只有单一 `clientSecret`；默认 provider 匹配该值 | 多凭证模型、过渡窗口、认证 provider 扩展、审计及旧凭证撤销 |
| 密码/Passkey/MFA | Spring Security 提供认证构件；不是 AS 开箱产品功能 | 注册恢复、因素绑定、丢失恢复、敏感操作 step-up、反枚举和页面；需专门决策 |
| PAT、组织安装、生命周期 webhook、泄漏扫描、配额、审计控制台 | 不在 AS 标准协议矩阵中 | 属于产品与运营能力，按真实场景选入；不可一概称 GitHub OAuth2.1 标准功能 |

主要证据：[固定功能矩阵](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/docs/modules/ROOT/pages/servlet/oauth2/authorization-server/index.adoc)、[协议端点文档](https://docs.spring.io/spring-security/reference/servlet/oauth2/authorization-server/protocol-endpoints.html)、[配置模型](https://docs.spring.io/spring-security/reference/servlet/oauth2/authorization-server/configuration-model.html)。

## 4. 最容易误判的源码边界

### 4.1 轮转不等于 family 重放熔断

`OAuth2RefreshTokenAuthenticationProvider` 先按当前 refresh token 查授权，检查 active，再按 `reuseRefreshTokens` 决定是否生成新值并保存。旧值找不到时抛 `invalid_grant`；这段默认实现没有本项目要求的历史 family 重放追踪和系列撤销状态机。

因此，必须为“两个请求同时使用同一 refresh token”以及“旧值被攻击者再次提交”分别设计原子状态转换。纯 `findByToken → save` 不能自动证明并发安全。源码证据：[Refresh Provider](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/authentication/OAuth2RefreshTokenAuthenticationProvider.java)、[默认 TokenSettings](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/settings/TokenSettings.java)。

`OAuth2RefreshTokenGenerator` 明确在 public client + authorization_code 情况返回 null；DPoP 的存在不自动移除该限制。[Refresh Generator](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/token/OAuth2RefreshTokenGenerator.java)。

### 4.2 Opaque + OIDC UserInfo 需要联调

`OAuth2AccessTokenGenerator` 支持 REFERENCE；`OidcUserInfoAuthenticationProvider` 可按认证后的 access token 查询授权并按 scope 输出 claims。但授权服务器 configurer 默认为 UserInfo 配置 JWT 资源服务器认证。仅改 `TokenSettings.accessTokenFormat(REFERENCE)` 不足以证明 opaque bearer 可以通过 UserInfo 前置认证。

需显式设计授权服务器内部对 opaque token 的验证接缝，避免自调用内省形成递归或额外网络依赖；同时保留签名 ID Token 和相应 JWK/JWT 能力。实际接缝选择、端点安全链顺序和 HTTP 联调用最终技术票确定。

证据：[AccessTokenGenerator](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/token/OAuth2AccessTokenGenerator.java)、[AS Configurer](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/config/src/main/java/org/springframework/security/config/annotation/web/configurers/oauth2/server/authorization/OAuth2AuthorizationServerConfigurer.java#L427)、[UserInfo Provider](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/oidc/authentication/OidcUserInfoAuthenticationProvider.java)。

### 4.3 Token Exchange 不自带业务降权政策

本次核验的 provider 按 `OAuth2AuthorizationService` 查 subject/actor token，并验证有效性；其 `validateRequestedScopes` 检查请求 scope 是否属于交换客户端注册的 scope。不能据此推断“新令牌 scope 必须是原令牌 scope 子集、audience 必定正确、跨 issuer 任意令牌都可接受”。新项目若使用此能力，应再施加原授权、调用者、目标资源三者权限交集与信任政策。

证据：[TokenExchange Provider](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/authentication/OAuth2TokenExchangeAuthenticationProvider.java#L207)。

### 4.4 PKCE 与回调地址

7.2 `ClientSettings.builder()` 默认启用 PKCE；授权请求校验只接受 `S256`。回调校验对普通地址使用精确字符串匹配，对 loopback IP 有原生应用随机端口例外。不能把标准的 loopback IP 例外粗略写成“任何 localhost 任意匹配”；生产 HTTPS、原生 app scheme / claimed HTTPS、测试地址准入需按客户端类型制定注册政策。

证据：[ClientSettings](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/settings/ClientSettings.java#L106)、[请求 Validator](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/authentication/OAuth2AuthorizationCodeRequestAuthenticationValidator.java#L218)、[RFC 8252](https://www.rfc-editor.org/rfc/rfc8252.html)。

### 4.5 登出角色与多 Secret

Security OAuth2 Login 文档的 Back-Channel Logout 描述的是 **Client 接收 Provider 发出的登出请求**。AS 功能矩阵列的是 **RP-Initiated Logout**。两个方向不同，不能由前者推断本项目已有全网后台登出广播。[Client 登出文档](https://docs.spring.io/spring-security/reference/servlet/oauth2/login/logout.html)、[AS OIDC Configurer](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/config/src/main/java/org/springframework/security/config/annotation/web/configurers/oauth2/server/authorization/OidcConfigurer.java)。

同理，“一个 client 同时 current/pending 两个 secret”需扩展，因为默认 `RegisteredClient` 和 `ClientSecretAuthenticationProvider` 是单值接口。[RegisteredClient](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/client/RegisteredClient.java)、[ClientSecret Provider](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/authentication/ClientSecretAuthenticationProvider.java)。

## 5. 默认端点不等于清单示例路径

| 协议能力 | Spring 默认路径 |
|---|---|
| Authorization | `/oauth2/authorize` |
| Token | `/oauth2/token` |
| Introspection | `/oauth2/introspect` |
| Revocation | `/oauth2/revoke` |
| JWKS | `/oauth2/jwks` |
| UserInfo | `/userinfo` |
| OIDC RP-Initiated Logout | `/connect/logout` |
| PAR | `/oauth2/par` |
| Device Authorization / Verification | `/oauth2/device_authorization` / `/oauth2/device_verification` |
| OAuth2 / OIDC Client Registration | `/oauth2/register` / `/connect/register` |

OIDC Discovery 在 issuer 的 `/.well-known/openid-configuration`；JWKS 由发现元数据的 `jwks_uri` 指定，**标准没有强制必须叫 `/.well-known/jwks.json`**。端点可以通过 `AuthorizationServerSettings` 配置；配置路径不等于该功能已启用。部署时必须稳定设置 issuer 并处理受信任代理头，不能从任意 Host/Forwarded 请求头决定公开身份。

证据：[AuthorizationServerSettings 固定源码](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/settings/AuthorizationServerSettings.java#L211)、[OIDC Discovery](https://openid.net/specs/openid-connect-discovery-1_0.html)。

## 6. 公共库可行性与需保留的验证门槛

Spring 官方将该能力定位为构建 OAuth2/OIDC 产品的可定制基础，因此提供通用能力是可行的。建议后续决策比较“独立认证中心 + 下游接入 Starter/SDK”与“额外支持嵌入宿主的授权服务器 Starter”；两者不是同一复杂度。库不应硬编码业务用户表、组织模型、UI 框架或某供应商身份属性。用户明确要求的完整前端应成为独立前端应用，不能因为做成库就省略。[官方 Use Cases](https://docs.spring.io/spring-security/reference/servlet/oauth2/authorization-server/index.html#oauth2AuthorizationServer-use-cases)。

Native 方面，Boot 的 Java/GraalVM 支持是基础能力，不能当成整套认证应用的 Native 验证结果。指定第三方库、持久化序列化、密码算法、JWK 读取、数据库驱动、反射、OAuth2 登录和 Session 都须在 Native 可执行文件上覆盖关键流。生成密钥不得依赖每次启动重新随机生成；集群和滚动发布要共享稳定密钥状态。

建议后续验收包含：授权码 + S256 的成功/失败；public/confidential 客户端区别；opaque introspection + UserInfo；refresh 并发与重放；撤销/缓存一致性；第三方账号绑定防接管；精确 redirect；跨前后端 Cookie/CSRF/CORS；密钥轮转；JVM 与 Native 同一协议测试集。此处仅提出验证范围，尚未执行。

## 7. 本次执行证据与局限

- 已执行 GitHub MCP：`get_latest_release`（Boot、Security、独立 SAS）、`get_release_by_tag(7.2.0)`、`search_code`（AS configurer、Back-Channel、request_object 等）、`get_file_contents`（固定 `7.2.0` / `v4.2.0` 源码）。经 `get_tag` 剥离 annotated tag 后核实 Security commit `00d500621a9561f353e63b596f4128230a70862c` 和 Boot commit `3a36e91f4d92d2e5986092baf8fa1e4848098f01`，引用已固定到 commit。
- 已通过 Python `urllib.request` 在线读取 `docs.spring.io` 官方页面及 `raw.githubusercontent.com/spring-projects` 对应 tag 文件，以 `ThreadPoolExecutor` 并行独立读取，提取版本、DSL、默认值与实现分支。
- `spring.io/projects/spring-authorization-server` 本次 HTTP 403；迁移事实改由官方仓库 README 及 Security 已合入源码验证。两个猜测的 Security how-to 路径 404，未当作证据。GitHub 零命中仅记录为“未取得证据”。
- 最后自审通过 `get_tag` 确认 annotated tag 对象与 commit 的区别，修正固定源码链接，并重新从真实 commit 在线核对 18 个独立检查项（默认值、DSL、Starter、BOM、授权服务器功能与客户端登出角色等）；全部取得对应文本证据，UserInfo 的一次 SSL EOF 经重试成功。此检查是来源核验，不是应用测试。固定链接不能直接采用 MCP `repo://.../sha` 中的 annotated tag SHA。
- 尚未建立 Maven 工程、下载依赖构建、运行授权 HTTP 流、执行 Java 25/Native 测试或性能测试；没有宣称这些已通过。
- 查询产物直接形成本文；未下载 scratch 工程、缓存源码或保留临时脚本。
