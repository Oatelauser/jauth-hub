# 认证中心首版技术实施契约

本契约承接[最后技术票](https://github.com/Oatelauser/jauth-hub/issues/11)。版本基线、产品约束与目标环境用于首发开发。模块名、配置键与内部事务布局是实现建议，可通过兼容的工程设计满足同一契约。运行结果以各项验收证据为准。2026-12-02 确认首版后端交付 Java 25 JVM 产物，取代原定的 JVM 与 Native Image 双模式。

## 已确认的输入

| 范围 | 开发约束 |
| --- | --- |
| 形态与界面 | 先发布独立认证中心。后续宿主可在自己的 JVM 加载认证模块，内置账号目录可替换。Vue 3、TypeScript、Vite 和 Element Plus 构建独立静态前端，覆盖登录与同意、账号、开发者、管理员四类入口。[产品形态](https://github.com/Oatelauser/jauth-hub/issues/5) · [前端及公共库](https://github.com/Oatelauser/jauth-hub/issues/11#issuecomment-7315409998) |
| 协议期限 | 登录与授权交互上下文从开始起 10 分钟；授权码从签发起 5 分钟内仅可兑换一次；面向客户端的 ID Token 从签发起 5 分钟。业务不透明访问令牌有效 10 分钟，每枚绑定一个已登记业务 API。刷新令牌闲置 7 天失效，家族最长 30 天，轮转沿用首次签发时间。[协议参数](https://github.com/Oatelauser/jauth-hub/issues/11#issuecomment-7315514447) · [令牌与撤销](https://github.com/Oatelauser/jauth-hub/issues/8#issuecomment-7255166079) |
| 客户端与签名 | 服务端 Web 客户端用 TLS 和 `client_secret_basic`，公开客户端用 `none`，两类授权码流程均校验 S256 PKCE。默认 RS256，每 90 天例行轮转，可配置；新公钥先发布，旧公钥覆盖旧签名尚有效的时间、时钟容差和缓存窗口。[协议参数](https://github.com/Oatelauser/jauth-hub/issues/11#issuecomment-7315514447) |
| 状态存储 | 单机默认 H2 持久文件；PostgreSQL 支持单、双实例。Flyway 维护两种方言的迁移。默认 Spring Session JDBC，显式启用 Redis 后由 Redis 保存会话，账号与授权仍在关系库。[存储与迁移](https://github.com/Oatelauser/jauth-hub/issues/11#issuecomment-7315343022) · [可选 Redis](https://github.com/Oatelauser/jauth-hub/issues/11#issuecomment-7315320814) |

接入示例的业务会话默认闲置 30 分钟、最长 12 小时；由业务系统自行调整。续期请求不算用户活动。部署方可登记内网 HTTPS 目标并挂载企业 CA，管理员可据此接入内网上游。发现文档中的各端点和重定向目标也须满足地址策略与 TLS 主机名校验。[应用会话与内网 OIDC](https://github.com/Oatelauser/jauth-hub/issues/11#issuecomment-7315598031)

## 建议的工程边界

Java 25 配 Spring MVC / Servlet。以 Spring Boot 4.2.0 BOM、对应 Spring Security 7.2.0 为首发开发基线，引入 `org.springframework.boot:spring-boot-starter-security-oauth2-authorization-server`，以 Boot 的有效依赖树核对 Security 组件版本。已读取 Maven Central 的 4.2.0 正式 BOM，其中 Spring Security 为 7.2.0、Spring Session 为 4.2.0、H2 为 2.5.252、PostgreSQL JDBC 为 42.7.14、Flyway 为 12.11.0。实际后端开工后还需核对应用有效 POM 与依赖树。通过 Security 7 的授权服务器 DSL 启用 OIDC，上游登录使用 OAuth2 Client。[正式 BOM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-dependencies/4.2.0/spring-boot-dependencies-4.2.0.pom)[Spring API 核验](https://github.com/Oatelauser/jauth-hub/issues/2)

| 建议模块 | 对外边界 |
| --- | --- |
| `auth-core` | 定义开户、绑定、授权、撤销用例。账号 SPI 按稳定本地 ID 查询账号状态，查找并验证登录凭据，创建账号。默认 JDBC 实现支持完整开户；外部目录由适配器明确声明支持的开户及恢复操作。 |
| `auth-jdbc` | 实现内置账号目录及授权事务，承接 Spring 的 `RegisteredClientRepository`、`OAuth2AuthorizationService` 和 `OAuth2AuthorizationConsentService`。迁移由此模块维护，区分宿主业务表和认证表。 |
| `auth-spring` | 组装 Servlet 安全链、协议处理器、上游客户端和产品 API。嵌入时由宿主显式启用，限定匹配路径，用宿主提供的账号适配器替代默认实现。保留宿主自己的安全链及兜底规则。 |
| `auth-server`、`frontend` | 可执行后端负责装配前述模块；前端独立构建发布。后续嵌入复用同一组用例，可由宿主同进程装配。独立的 A/B 系统各自维护 issuer、用户与会话。[可复用边界研究](https://github.com/Oatelauser/jauth-hub/issues/4) |

账号 SPI 返回稳定身份与状态，本地授权服务拥有客户端同意、令牌及撤销事实。宿主账号状态若来自另一数据库，适配器须能让校验读取权威停用状态；开户使用稳定请求标识支持幂等恢复，不能假设一次本地 JDBC 提交能同时提交远端目录。

## 建议的持久化与事务

1. 身份绑定对提供方和稳定外部主体建唯一约束，已验证联系邮箱在本地唯一。最终建号时在事务中重查开户策略和绑定状态。凭据校验、管理员恢复、MFA 与账号停用沿用[账号决策](https://github.com/Oatelauser/jauth-hub/issues/7)。
2. 授权交互保存服务端上下文，包括客户端、已校验的回调、请求权限、受众、PKCE 参数与会话关联。授权码兑换通过条件更新一次性消费授权码，在同一数据库事务中完成客户端、回调、PKCE 和撤销状态校验及令牌写入。
3. 关系库保存用户、客户端、授权及令牌家族的有效状态。业务令牌记录保存可索引的秘密摘要、受众、权限、期限与家族关系。保留已消费刷新令牌的摘要及家族关联，至少覆盖该家族可能仍有效的窗口，以识别旧令牌复用。
4. 签发、刷新和撤销按相同顺序锁定所需的用户、客户端、授权、家族记录，或使用等价的版本条件写入。刷新成功在一次事务内消费旧令牌并写入新一代；已消费令牌再现则提交家族撤销，再向调用方返回协议错误。服务端客户端合并同一会话的并发刷新，响应丢失按已定规则重新授权。
5. 将应用撤销与授权版本递增一同提交，拒绝旧版本的待兑换码与刷新；全设备退出等账号级操作递增用户安全版本。会话带签发时版本，服务端核对关系库，覆盖 Redis 会话尚未物理清理的窗口。内省从权威库读最新状态，资源 API 同时校验目标受众、scope 与资源归属，不缓存肯定结果。[撤销范围与一致性](https://github.com/Oatelauser/jauth-hub/issues/8)

## 建议的路由、接口与故障行为

| 请求 | 处理契约 |
| --- | --- |
| 浏览器页面 | 同一公网来源按路径转发。页面路由交给静态前端，协议端点、发现元数据、上游登录发起与回调、业务 API 优先转给后端。SPA 的 history fallback 只接管页面 GET。路由表与端点 matcher 共做冲突测试。[前端路由规划](frontend-route-states.md) |
| OAuth / OIDC | 协议链使用 Spring Security 自身处理器。有效授权请求按协议返回已登记回调，无法确认回调可信时在认证中心显示错误。令牌端点保留标准 JSON 错误及适用的状态码、认证挑战头；发现、JWKS、UserInfo 和内省均保持协议响应形态。 |
| 产品 API | 建议在 `/api/` 下按会话、账号、开发者、管理职责组织。返回可识别的业务错误码及关联编号；校验失败、未登录、权限拒绝和冲突分别映射 400、401、403、409。按需接入 spring-plus 的响应及方法授权，测试自定义错误不会被改为 HTTP 200。 |
| 浏览器会话 | 使用 host-only、Secure、HttpOnly 会话 Cookie。同域顶层 GET 跳转场景验证 SameSite=Lax。产品写接口及同意提交验证 Spring CSRF 令牌，跨源部署另外配置允许来源与凭据策略；协议链按具体端点和认证方式处理。上游回调绑定 state，OIDC 校验 issuer、签名、受众及请求中使用的 nonce。 |
| 安全返回 | 登录、MFA 和同意页只传与当前会话绑定的交互标识，让后端恢复并复验上下文。发现超时或会话失效时重新发起流程。原始口令、令牌、恢复码、OAuth 回调查询串和密钥不进入访问日志、前端遥测或审计字段。 |

建议为部署参数提供 `jauth.issuer`、`jauth.session.store`、`jauth.signing.key-directory`、`jauth.http.trusted-proxies` 等具名入口，具体键名由首个配置绑定测试固定。生产由配置指定 HTTPS issuer，仅信任列出的反向代理传递外部地址；多实例检查签名材料、活动 kid 与轮转状态一致。私钥从受控文件读取，部署引用的上游密钥在控制台只读。

显式配置的 PostgreSQL 或 Redis 不可用时，相应授权、会话操作安全失败，向前端区分暂不可用与凭据错误。迁移失败阻止就绪，签名密钥缺失或配置不一致阻止签发。确认凭据泄露后按对象停用客户端、令牌家族或签名密钥，按既定范围撤销、审计并恢复服务。[发布与故障验收](release-acceptance.md)

## 运行及验收细节提案

- 以 Ubuntu 24.04 LTS x86_64 上的 Java 25 JVM 作为首发验证基线。发布候选清单固定实际 JDK 维护版本、构建镜像和运行镜像的摘要，并用相同环境复测。数据库基准取 PostgreSQL 18 的受支持维护版本，H2 使用 Boot BOM 管理版本。离线包包括后端、静态前端、校验值、数据库迁移和配置示例。[Ubuntu 发布周期](https://ubuntu.com/about/release-cycle) · [Spring Boot 系统要求](https://docs.spring.io/spring-boot/4.2/system-requirements.html) · [PostgreSQL 版本支持](https://www.postgresql.org/support/versioning/)
- 同域部署时，网关先转发 `/.well-known/` 元数据、`/oauth2/` 协议与上游发起路径、`/login/oauth2/code/` 回调、`/userinfo`、`/connect/logout` 和 `/api/`，随后才交给静态路由。测试 OAuth 标准表单错误与产品 JSON 错误、会话过期时的可恢复跳转及授权拒绝返回接入方。
- 接入应用仅有一个获准业务资源时，授权服务器按预登记关系确定目标。访问令牌内省的调用方凭自身身份校验目标，并只获取该资源的必要信息。OIDC UserInfo 以获准的 OIDC 权限和相应访问令牌联调，避免将业务 API 令牌与 UserInfo 权限任意互用。刷新后访问令牌的到期时间取当前签发窗口与续期链绝对到期中较早者。
- 建议 ID Token 验签时钟容差 60 秒、JWKS HTTP 缓存上限 5 分钟。常规轮转先在所有节点发布新公钥，经过客户端缓存窗口才切换签名。旧公钥退役以最后一次旧签时间计算，覆盖令牌期限、容差与缓存窗口。泄露处置以限制受影响密钥签发、接入方换钥与会话处置为独立步骤。
- 生产上游登录密钥可用部署只读引用；网页保存的凭据使用外置密钥加密。下游客户端 secret 仅保留可验证的单向值，24 小时例行重叠期间最多两条有效记录，明文仅创建时展示一次。后台日志和监控对令牌、授权码、MFA 与恢复材料执行脱敏。
- 设置页面通过查询仅展示第三方凭据是否已配置。更新请求区分保留原值与显式替换；部署挂载的引用显示为只读。远端配置须通过 issuer、HTTPS、地址许可及证书校验再激活。账号恢复码以单向摘要验证，TOTP 种子以可轮转的外置密钥加密。MFA 重置已撤销原会话时，通过与重置请求绑定的短时受限上下文交付恢复材料，返回正常用户功能仍需重新登录。一次性 secret 的响应丢失时允许停用并替换遗失凭据。
- 权限目录以唯一 scope 名和明确语义存储。用户或开发者不能自行拓展应用可申请范围。主题使用受控颜色值、本地静态 Logo 或经验证并重编码的受支持栅格图片，避免将外来脚本或 HTML 渲染到登录授权页。外部提供方和签名密钥变更的审计只保存操作元数据。
- 从同一份发行 JAR 验证按配置选择 PostgreSQL 或 H2、JDBC 或 Redis 会话存储，以及调整已支持的上游登录提供方。错误配置须在启动或就绪探针中明确报告。
- 工程建成后保存 `./mvnw help:effective-pom` 和 `./mvnw dependency:tree` 输出。以 `./mvnw verify` 运行 JVM 测试及根质量门禁。在 Linux 上启动产物，完成单、双机认证和备份恢复演练。前端通过锁文件安装、类型检查、生产构建和 Playwright 浏览器测试。以上均为拟运行命令，项目脚手架建立后固定模块选择、前端脚本名和报告路径。

## 开工与验收顺序

1. 构建时使用社区迁移包 `io.github.loong95:p3c-pmd-jdk21:3.0.1`。记录规则映射、校验值及违规阻断证据。独立探针结果和产品验收分别记录。[Java 25 门禁预验](java25-quality-probe.md)
2. 用户已亲自审核并批准第三版界面。正式前端按该版本开发和验收。[第三版原型审核](https://github.com/Oatelauser/jauth-hub/issues/12) · [第三版交互原型](https://github.com/Oatelauser/jauth-hub/blob/724b62fa003341e99a56d6d1e191b97ae691c18c/docs/planning/prototypes/jauth-ui-review.html)
3. 建立可执行后端、数据库迁移、配置校验和 Servlet 链匹配，运行 JVM 启动及 OIDC 发现测试。实现账号、上游身份、MFA、同意、刷新和撤销，覆盖双实例并发与故障。按获准原型开发独立前端，与真实 API 联调。
4. 从发布包在 Linux x86_64 上验收 Java 25 JVM 启动、真实上游登录、迁移与备份恢复，执行规约、格式、安全检查及交付前评审。按[发布验收矩阵](release-acceptance.md)留存证据。
