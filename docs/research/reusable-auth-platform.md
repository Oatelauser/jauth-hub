# 通用认证基础设施与前后端分离可行性研究

查询日期：2026-11-28（Asia/Shanghai）。状态：研究结论与候选方案，未替用户决定产品范围，未实现或运行认证服务。

研究只读取 Spring、OpenID、IETF、Google、GitHub 与 Sonatype 官方资料和上游源码；未参考既有 `Oatelauser/jauth-hub` 代码或沿用其设计。用户已明确：全新实现、Java 25 + Spring Boot 4.x、直接 OAuth 2.1 + OIDC、必须前后端分离，今后项目复用这里提供的登录认证能力。

## 结论：可以通用化，优先复用协议与服务

**可以做成公共项目、公共 Java 库和可部署的通用认证中心，但三者是不同交付物。** Spring 官方把授权服务器定位为可定制的 OAuth 2.1 / OpenID Connect 产品基础，提供授权服务器框架；Spring Boot 官方支持第三方 auto-configuration / Starter。因此这些形态有直接技术支撑，不需要自行实现 OAuth 协议。[S1][S2]

最符合“以后认证和登录就用当前项目能力”的候选主线是：独立认证中心维护用户身份与浏览器登录会话，未来项目通过标准 OIDC/OAuth 接入；公共库封装产品策略、必要扩展与集成配置。非 Java 项目也能接入。如果把授权服务器 Starter 装进每个业务服务并各自独立配置身份域，就会产生多个 issuer、用户库和密钥管理主体；**不会因为共享同一 Java 依赖就自动形成统一登录**。这是产品形态推论，需在形态决策票确认。

| 形态 | 调用者如何接入 | 适合场景 | 真实成本与限制 | 建议 |
|---|---|---|---|---|
| 独立认证中心 + 独立前端 | 标准发现、授权码流程、UserInfo、introspection；可用各语言标准客户端 | 多个新项目统一登录，跨语言接入 | 认证中心可用性、会话存储、备份恢复、密钥轮转需要专门运营 | 作为默认交付形态候选 |
| 授权服务器嵌入 Starter | 宿主加载库、提供配置及必要适配器，对外成为 issuer | 必须独立部署身份域，或宿主需要拥有用户体系 | 与宿主 FilterChain、持久化、bean、依赖版本和升级节奏耦合；每个宿主承担安全运营 | 可扩展形态；不应仅为“公共库”而强制首发 |
| 下游接入 Starter / 示例 | 配置 issuer、client registration 或 introspection，并约定 claims 映射 | 重复出现的 Java 业务接入 | Spring 已有标准客户端/资源服务器支持，重复包装可能增加耦合 | 先给最小接入示例，仅抽取真正重复的产品约定 |
| 只发核心库，无完整服务与页面 | 使用方自己组合用户库、登录、授权、管理与运维 | 认证平台开发团队 | 普通使用者仍要建大量身份产品；不满足本项目明确的页面目标 | 不作为唯一交付物 |

若公共 Java 库以 Java 25 为编译目标，嵌入库和接入 Starter 的消费者运行时也必须支持该字节码版本；标准 HTTP/OIDC 客户端不受 Java 版本限制。当前 Spring Boot 官方系统要求页显示 4.2.0 可运行于 Java 17–27，因而 Java 25 在框架范围内；这不代表任意第三方库、静态分析工具和 Native Image 都已兼容。[S3] 服务端采用 Java 25 已是用户要求，是否将来另做低版本接入库并未决定；精确依赖版本及最终第三方库仍留到技术收口票。

## 最小合理边界，暂不按想象拆大量模块

以下是职责边界候选，不是已经确定的 Maven 模块数量或公共 API：

1. **认证产品后端**：用户与外部身份映射、会话、客户端登记、consent、撤销与审计；协议能力交给 Spring Security 授权服务器组件。
2. **独立前端工程**：登录与授权页面、用户自助区、开发者区、必要管理区；有独立构建和部署产物，通过受保护 API 与后端协作。
3. **必要适配边界**：用户查询/认证、授权数据持久化、签名密钥来源、通知或审计输出。先支持确定的一套生产组合，存在第二种真实需求时再拆可复用适配器。
4. **标准接入样例**：至少一个下游 Web 应用和资源服务器验证登录、授权、续期、撤销。是否发布额外 Starter 取决于样例中确有重复配置。

Spring 已提供 `RegisteredClientRepository`、`OAuth2AuthorizationService`、`OAuth2AuthorizationConsentService` 等接缝，不宜再造同义 DAO 抽象套一层。用户领域和授权领域也不能直接等同：外部身份、内部用户、OAuth Client、资源服务器、用户授权记录、浏览器会话是不同概念。[S4]

默认 JDBC 授权存储的源码文档明确说明它是简化实现，高吞吐环境可能表现不好，使用方应按部署要求提供实现。因此“用了 JDBC 持久化”不是高并发能力的证据；刷新竞争、撤销一致性、令牌索引、事务和容量必须验证。[S5]

## 前后端分离如何保持标准流程

**前后端分离约束代码、构建和部署职责，不要求把 OAuth token 暴露给浏览器，也不要求生产跨站部署。** 可由反向代理把静态前端和后端 API 暴露在同一站点下，实际仍为独立前后端产物。

需要分别考虑认证中心自己的 UI 和接入认证中心的业务 UI：

- **认证中心 UI**：建议登录、consent、账号管理和开发者管理使用后端会话与 CSRF 防护；后端保存授权事务、验证上游登录的 state、适用的 OIDC nonce 及允许的回跳位置。下游应用发来的 state 由认证中心按协议返回，其关联校验由下游客户端负责。UI 可以呈现授权请求，但不能自行提交任意 client、scope 或 redirect URI 让后端信任。登录表单验证本地凭证不等于启用被禁用的 OAuth password grant。
- **下游 Web 应用 UI**：优先评估 BFF。BFF 是机密 OAuth Client，在服务端保存 access/refresh token；浏览器持受保护的会话 cookie，通过 BFF 调用 API。它可以与静态 SPA 分开部署。[S6]
- **纯 SPA 作为 public client**：本项目网页登录应使用授权码 + PKCE，浏览器无法安全保管 client secret。Spring 旧版官方 SPA 指南明确推荐 BFF，并明确不给 public client 签发 refresh token；本轮 Spring 研究已进一步以 Security 7.2.0 源码确认授权码 public client 的 refresh generator 返回 null。[S7][S8] 因而“SPA + refresh token 续期”不能当成框架默认现成功能；利用现有身份会话重新发起授权是另一个机制，也受浏览器策略影响。

浏览器安全不能简化成打开 CORS：

- 凭证 cookie 应采用 `Secure`、`HttpOnly`，尽量限制 host/path；SameSite 取值必须结合跨站 OAuth 回调方式实测。不能机械设置 Strict 后假定第三方回跳会自动带回原会话。
- 若生产 UI/API 必须跨 origin，配置明确的允许源与 credential 策略；跨站第三方 cookie 限制是另一问题，CORS 不能解决。
- 保留修改状态请求的 CSRF 防御。Spring SPA 集成有 BREACH token 编码及 deferred token 特殊处理；登录成功和登出后旧 CSRF token 会清除，前端必须取得新 token 才能继续 POST。[S9]
- 不把 access/refresh token 默认存放 localStorage。IETF 浏览器应用草案说明同源恶意 JavaScript 能读取这些存储；BFF 降低 token 被直接窃取的暴露面，但 XSS 仍可代用户发请求，需要持续处理。[S6]
- 授权页和上游提供方登录通过顶层浏览器跳转完成；不要把跨站 `/authorize` 当作普通 AJAX 登录 API。

IETF 浏览器应用资料在本文引用的是明确版本的 Internet-Draft，不能宣称其所有建议已成为正式 RFC。[S6]

## 明确的前端页面候选

下表描述应在页面决策票逐项确认的实际路由、交互与边界。页面不是后端接口的简单 CRUD 外壳。路由名称只是候选，不代表已经实现或最终 API 合约。

| 页面 / 路由候选 | 角色与目的 | 必须考虑的状态 | 与后端的边界 |
|---|---|---|---|
| `/login` | 访客；本地登录、GitHub/Google 登录入口 | 凭证错误、账号禁用、限流、提供方暂不可用、已登录 | 后端建立会话；第三方按钮跳转 OAuth authorization 入口；不向浏览器传上游 secret |
| `/register`、`/verify-email` | 访客；创建及验证本地身份 | 是否开放注册、验证码过期/重放、账号存在时避免枚举 | 是否首发取决于开放注册还是邀请/管理员建号的策略 |
| `/password/forgot`、`/password/reset` | 用户；恢复访问能力 | 通用响应、防枚举、一次性凭证过期、成功后的会话处置 | 仅当支持密码账号时纳入；凭证不出现在日志/第三方脚本 |
| `/consent` | 已登录用户；理解应用、请求权限并批准/拒绝 | 首次授权、增量 scope、必选与可选权限、请求失效、用户拒绝 | 服务端校验待授权请求、计算实际 scope；前端不可修改授权归属 |
| `/auth/error` | 登录或授权参与者；可理解地处理失败 | state/nonce 失败、用户取消、上游错误、非法回调 | 错误不泄漏凭证/堆栈；不对未验证回调地址跳转 |
| `/account/profile` | 用户；管理展示信息与可修改资料 | 邮箱未验证、修改冲突、敏感操作需再认证 | 展示名/email 与稳定用户标识分离 |
| `/account/security` | 用户；密码、安全设置与恢复方式 | 再认证、最后一个登录方式保护、锁定 | MFA/Passkey 是否首发由范围票决定；选中后才提供完整注册/撤销/恢复流程 |
| `/account/connections` | 用户；绑定/解绑 GitHub、Google | 已绑定他人、已绑定当前用户、取消、上游信息缺失、只剩一个登录方式 | 后端将当前登录用户与完成认证的外部主体显式绑定，不能按 email 自动合并 |
| `/account/sessions` | 用户；查看并结束登录会话 | 当前/其他会话、过期、撤销失败、全部退出 | 会话撤销与 OAuth grant/token 撤销分别建模，UI清楚说明效果 |
| `/account/applications`、`/account/applications/:id` | 用户；查看已授权应用和撤销授权 | 空列表、scope 变更、撤销确认与完成 | 展示实际授权；“最近使用”需要有可靠采集来源，不能凭空推断 |
| `/developer/apps`、`/developer/apps/new` | 开发者；创建、查看应用 | 无应用、登记成功、校验失败、提交中重复点击 | client profile、允许 flow、redirect URI、scope 都由后端策略限制 |
| `/developer/apps/:id`、`/developer/apps/:id/credentials` | 应用所有者；设置回调、查看接入信息、轮转凭证 | secret 一次展示、遗失需重置、并发编辑、撤销应用 | public client 不生成 secret；secret 不可从列表/详情重新读出 |
| `/developer/apps/:id/integration` | 开发者；完成首次接入 | 配置缺失、测试成功/失败 | 提供 issuer、发现信息、示例步骤；不把内部实现细节塞进终端用户页面 |
| `/admin/users`、`/admin/users/:id` | 管理员；禁用/恢复账号、处理身份问题 | 权限不足、目标变更、敏感操作再认证、审计记录 | 防越权；不能以 scope 字符串代替管理权限模型 |
| `/admin/apps`、`/admin/providers` | 管理员；管理应用与第三方登录提供方 | 提供方启停、配置缺失/失效、敏感配置遮蔽 | 保存上游 secret 和允许回调配置，严禁向浏览器回传明文 |
| `/admin/audit` | 安全管理员；追溯登录、授权、凭证操作 | 无结果、分页、受限字段、保留策略 | 避免存储 token/secret；日志读取也需要权限和审计 |

页面整体还需要键盘操作、焦点返回、响应式布局、加载/空/错误状态和用户可理解的拒绝/重试提示。组织安装、PAT、设备码验证、Webhook 等若进入范围，须增加对应页面并评估其完整生命周期，不在本票默认承诺。

## 第三方身份是登录来源，不是本地用户主键

Spring OAuth2 Login 已有 GitHub 与 Google 的 provider 默认配置；官方 `CommonOAuth2Provider` 为 Google 使用 OIDC `sub`，为 GitHub 用户资料使用 `id`，且两者不是同一协议/claims 模型。[S10] GitHub OAuth 登录并不因此变成本项目对下游提供的 OIDC 身份；本地用户应有稳定自己的 subject。

建议的外部身份键：OIDC 使用经过验证的 issuer + subject，严格遵守对应提供方的 issuer 校验规则，不自行用大小写或 URL 归一化合并不同 issuer；GitHub 使用受控 provider/部署标识 + 稳定用户 id。**禁止仅凭相同 email 静默关联两个账户。** OIDC 定义 subject 在 issuer 内唯一且不重分配；Google 明确 email 可改变，必须用 sub 作为身份标识。[S11][S12]

自动新建账号、首次登录补充资料、已有本地账号的显式绑定是三个不同业务流程。官方社交登录指南给出了捕获外部用户并实现 federated account linking / JIT provisioning 的扩展位置，但其内存示例不是生产级账户合并策略。[S13]

需要在产品决策中说明：是否允许自助注册、第三方账号首次登录是否自动开户、解绑最后一种登录方式如何处理、外部用户被禁用/删除时本地账号何时失效。第三方 OAuth token 到期与本地会话/token 到期也并不自动同步。

## 公共库需要承担的安全与兼容责任

以下是从通用化目标推导的设计验收项，不是框架已经自动保证的功能：

- **可覆盖但不失去安全默认值**：Starter 使用明确的配置命名空间、条件装配和用户 bean 覆盖规则；不全局禁用 CSRF，不无条件覆盖宿主所有 FilterChain，不偷偷启用未请求的 grant。[S2]
- **签名密钥独立于部署包**：不能每次重启随机生成生产签名私钥；应支持稳定密钥来源及轮转。JWKS 仅暴露公钥，私钥及上游 client secret 留在服务端凭证存储。KMS/HSM/文件/数据库的最终选型留最后票。
- **令牌持久化与泄漏控制**：opaque 令牌并不等于数据库泄漏安全；需设计可查询的安全存储、撤销和审计脱敏。默认 JDBC schema/source 包含 token value 字段，不能未经验证声称默认已散列保存。[S5]
- **撤销与缓存的取舍**：远程 introspection 缓存会引入撤销生效窗口；声称“立即撤销”之前必须给出缓存失效机制或明确上界，并处理认证中心不可用时的 fail-closed 行为。
- **用户授权和应用业务权限分离**：scope 描述客户端被授予的访问范围；资源级所有权、管理员权限、组织边界必须由明确政策和资源服务器执行，不能靠 `write:*` 命名自动推导。
- **刷新竞争必须实测**：token rotation 不等于已实现 token-family 重放检测；并发刷新、网络重试、已使用 refresh token 重放的行为需要事务级设计与测试。
- **公共 API 兼容承诺**：如果导出 Spring 授权服务器内部对象，框架升级会直接影响库消费者；先界定公开配置/接口和受支持组合，不承诺所有 Boot 4.x 任意搭配。
- **Native Image 是独立验收**：Spring AOT 在构建期处理 bean；native classpath 固定，反射、资源、序列化、动态代理需要可达性信息。用户要求二进制原生部署，因此第三方库、密码算法、数据库驱动、社交登录、持久化和签名密钥路径必须在真正 native 二进制中验证，而非以 JVM 测试替代。[S14]

Spring 上游代码带 Apache-2.0 许可头，参考/复用时需遵守对应许可和 NOTICE/版权要求；本项目自己的许可证仍应由用户决定，不能从旧仓库继承为已确认事实。[S10] 发布 Maven Central 还需要已验证命名空间、签名、sources/javadoc、完整 POM（license、developer、SCM 等）。`io.github.oatelauser` 可作为候选，但需验证账号当前命名空间权限，不能仅因有 GitHub 账号就声称已具备发布能力。[S15][S16] 发布与持续安全维护、文档、兼容性和升级公告属于长期成本。

## 建议留给后续决策票的问题

1. 默认交付是否为独立认证中心？授权服务器嵌入是否为首发必需，还是后续扩展？
2. 第一批接入方是 Web/BFF、纯 SPA、原生 App、CLI 还是服务间调用？它决定必须验证的 flow 与页面，而不是先全部实现。
3. 登录方式与账号生命周期：本地密码、自助注册、GitHub/Google、恢复、MFA/Passkey 各自首发边界是什么？
4. 前端页面信息架构、角色边界与最低交互验收；同站反向代理/BFF还是必须跨站部署？
5. 是否需要组织权限边界或多 issuer/身份隔离？“通用”本身不等于必须同时拥有所有租户模型。
6. 外部接入合同：token 形态、scope、授权撤销及登出语义、可用性与 Native Image 验收、公开扩展面。
7. **最后技术票**：用户指定第三方库、本地 Spring Authorization Server demo、数据库与缓存、前端框架/组件库、native 构建链、许可证与发布细节；在前述产品决策稳定后再做兼容验证与最终选择。

## 来源与实际核验记录

本轮通过 Python `urllib.request` 在线读取下列官方 HTML，并提取相关正文；通过 GitHub MCP `search_code` / `get_file_contents` 搜索并读取 Spring 上游源码。已验证的是官方说明和源码接缝；没有启动 Spring 应用、进行浏览器 E2E、调用真实 Google/GitHub 登录、编译 Java 25/native 或验证 Maven Central 账号权限。一次 UTF-8 输出编码错误已改为 JSON ASCII 安全输出后重查；一个猜测的 Security 新社交登录指南路径 404 后改用实际存在的官方 SAS 指南。后者仅作为扩展设计参考，不假定其示例 DSL 可直接用于新版本。终审时 raw.githubusercontent.com 对 [S8] 返回 404；后续确认 MCP 的 ref 资源 URI 含 annotated tag object，不能直接当作 blob 链接中的 commit。现已改用剥离后的真实 7.2.0 commit `00d500621a9561f353e63b596f4128230a70862c`，并以 MCP `get_commit` 和原始源码 HTTP 200 双重核验。另一个来源 commit `187895ce347cb342820b9f9eccbd594baad970d2` 也经同样方式核验。组件模型 HTML 的一次 TLS EOF 改以 MCP 读取其文档源码完成核验。

- **[S1]** [Spring Security OAuth 2.1 Authorization Server](https://docs.spring.io/spring-security/reference/servlet/oauth2/authorization-server/index.html)：官方产品定位与能力目录。
- **[S2]** [Creating Your Own Auto-configuration](https://docs.spring.io/spring-boot/reference/features/developing-auto-configuration.html)：第三方 auto-configuration、条件装配、Starter 和 `AutoConfiguration.imports`。
- **[S3]** [Spring Boot System Requirements](https://docs.spring.io/spring-boot/system-requirements.html)：查询时正文为 Boot 4.2.0，Java 17–27。具体版本锁定见独立 Spring 研究。
- **[S4]** [RegisteredClientRepository 固定源码](https://github.com/spring-projects/spring-security/blob/187895ce347cb342820b9f9eccbd594baad970d2/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/client/RegisteredClientRepository.java)：GitHub MCP 搜索返回的真实接口与 commit；[7.2.0 官方组件模型固定文档源码](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/docs/modules/ROOT/pages/servlet/oauth2/authorization-server/core-model-components.adoc)经 MCP 读取确认三个存储接口。
- **[S5]** [JdbcOAuth2AuthorizationService 固定源码](https://github.com/spring-projects/spring-security/blob/187895ce347cb342820b9f9eccbd594baad970d2/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/JdbcOAuth2AuthorizationService.java)：MCP 完整读取；生产吞吐限制、数据库字段、存储行为。
- **[S6]** [OAuth 2.0 for Browser-Based Applications，draft-ietf-oauth-browser-based-apps-26](https://www.ietf.org/archive/id/draft-ietf-oauth-browser-based-apps-26.html)：§6.1 BFF、cookie/CSRF，§8 浏览器存储；明确为草案引用。
- **[S7]** [SAS 官方 SPA + PKCE 指南](https://docs.spring.io/spring-authorization-server/reference/guides/how-to-pkce.html)：public client 不发 refresh、BFF 推荐、CORS；旧独立 SAS 文档，不用来锁定当前依赖或 DSL。
- **[S8]** [Security 7.2.0 OAuth2RefreshTokenGenerator 固定源码](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/token/OAuth2RefreshTokenGenerator.java)：本研究终审再次通过 GitHub MCP 按 `ref=7.2.0` 完整读取，确认授权码 public client guard 返回 null；与 [S7] 对照。
- **[S9]** [Spring Security CSRF / Single-Page Applications](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html)：cookie token、BREACH、登录/登出后的 token 更新。
- **[S10]** [CommonOAuth2Provider 固定源码](https://github.com/spring-projects/spring-security/blob/187895ce347cb342820b9f9eccbd594baad970d2/config/src/main/java/org/springframework/security/config/oauth2/client/CommonOAuth2Provider.java)：MCP 完整读取，Google `sub` / GitHub `id` 与 Apache-2.0 许可头；[OAuth2 Login 官方配置](https://docs.spring.io/spring-security/reference/servlet/oauth2/login/core.html)。
- **[S11]** [OpenID Connect Core 1.0](https://openid.net/specs/openid-connect-core-1_0.html)：subject/issuer 定义、ID Token claims 与验证要求。
- **[S12]** [Google OpenID Connect](https://developers.google.com/identity/openid-connect/openid-connect)：`sub` 稳定不重用、email 会变化、iss/aud/签名验证。
- **[S13]** [SAS 官方 Social Login 指南](https://docs.spring.io/spring-authorization-server/reference/guides/how-to-social-login.html)：首次用户捕获、federated account linking / JIT provisioning 接缝；示例不是生产账户策略。
- **[S14]** [Introducing GraalVM Native Images](https://docs.spring.io/spring-boot/reference/packaging/native-image/introducing-graalvm-native-images.html)：闭世界、构建期 classpath、AOT 与 runtime hints。
- **[S15]** [Maven Central 发布要求](https://central.sonatype.org/publish/requirements/)：签名、sources、javadoc、POM 元数据。
- **[S16]** [Maven Central 命名空间](https://central.sonatype.org/register/namespace/)：GitHub 身份验证和 `io.github.<username>` 命名空间。
