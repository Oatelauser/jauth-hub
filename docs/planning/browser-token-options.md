# 浏览器令牌方案：研究对照与决策入口

核验日期：2026-11-29（Asia/Shanghai）。本文最初用于比较方案和协议约束；用户随后已确认推荐的接入方向，正式记录见[默认后端保管令牌，支持前端直连的中间方案](https://github.com/Oatelauser/jauth-hub/issues/8#issuecomment-7254727040)。本文保留三种方案的研究对照，不代表所有方案均已纳入首发，也不更改此前账号、退出或注册规则。

## 先回答：前端可以持有 refresh token

**协议没有一概禁止 SPA 持有 refresh token。** RFC 9700 要求授权服务器先根据风险评估决定是否发放；对 public client 发放时，必须使用发送者约束（sender-constrained）或 refresh token rotation 保护刷新令牌。不给 refresh token 是授权服务器可以采用的策略，不是所有 OAuth 系统必须遵守的禁止规则。[1]

RFC 9700 描述的轮转不仅是“每次返回新字符串”：旧令牌失效，同时保留令牌之间的关联；检测到已经失效的旧令牌被再次使用时，撤销仍有效的 refresh token，迫使客户端取得新的授权。PKCE 保护授权码交换，不能代替 refresh token 的这些保护措施。[1]

需要分清三层：**协议允许什么、选定框架默认实现什么、本项目决定支持什么**。已核验 Spring Security 7.2.0 授权服务器源码：默认不向授权码模式的 public client 发放 RT，支持此能力需要扩展，详见下文。框架默认不提供某功能，不等于协议禁止该功能。[3]

AT 指 access token，用于调用资源 API；RT 指 refresh token，用于申请新的 AT。下面三种方案都可以采用前后端分离，也都不要求使用自定义 JWT 登录。

## 三种方案比较

| 比较项 | SPA 持有 AT 和 RT | 后端保管 RT，浏览器持有 AT | BFF 保管 AT 和 RT |
|---|---|---|---|
| OAuth Client 是谁 | 浏览器中的 SPA，属于 public client，不保存 client secret | 后端作为 confidential client；即 token-mediating backend | BFF 作为 confidential client |
| 浏览器 JavaScript 得到什么 | AT、RT；若授权服务器策略允许 RT | AT；不获得 RT | 不获得 AT 或 RT；通过 HttpOnly 会话 cookie 使用 BFF |
| 调用业务 API 的路径 | SPA 直接带 AT 调用 API | SPA 直接带 AT 调用 API | SPA 请求应用后端，由后端处理自身业务，或加 AT 调用独立资源 API |
| AT 到期 | SPA 用 RT 调 token endpoint | 后端使用 RT 续期，再向 SPA 提供 AT | BFF 负责续期，浏览器通常无需感知 |
| 页面重新加载 | 纯内存 token 会丢失，需要恢复授权；持久化存储可保留 token，但增加暴露时间 | 后端会话仍有效时，SPA 可重新取得 AT | BFF 会话仍有效时，SPA 可恢复使用 |
| XSS 可直接窃取的 OAuth token | AT 和 RT 均有暴露风险 | AT 有暴露风险；RT 留在后端 | 正确实现下，JavaScript 无法直接读取 AT、RT 或 HttpOnly 会话 cookie |
| XSS 仍能做什么 | 盗用 token、持续窃取新 token、代用户调用 API；可能运行新的授权流程 | 请求后端取得 AT、持续窃取 AT、代用户调用 API | 利用用户当前浏览器会话请求 BFF，执行用户有权执行的操作、读取返回数据 |
| Cookie / CSRF | Bearer API 不因浏览器自动附带 cookie 而获得认证，但 OAuth 回调和任何额外 cookie 会话仍须各自防护 | 获取 AT 的后端接口依赖 cookie，会话与取 token 接口需要 CSRF 防护 | 浏览器到 BFF 的认证通常依赖 cookie，需要会话保护和 CSRF 防护 |
| 主要工程代价 | 前端 OAuth 状态、RT 安全存储与轮转、多标签竞争、恢复授权体验；授权服务器要支持 public client RT | 维护少量登录/会话/取 AT 后端接口；API 仍可由前端直连；管理 AT 的 scope/audience 和 CORS | 应用后端承担会话运维；跨服务访问时还承担转发容量、流式/文件上传等适配 |
| 适合比较的场景 | 无可用应用后端或明确要求纯静态部署，并愿意承担客户端令牌风险与实现成本 | 希望避免 RT 暴露，但 API 需要浏览器直连、不适合统一转发 | 对个人数据和敏感操作保护要求较高，业务 API 可以经应用后端访问 |

上述角色、流程和风险依据 IETF 浏览器应用草案 §6.1、§6.2、§6.3。[2] 草案按 BFF、token-mediating backend、浏览器 OAuth Client 的顺序比较安全属性，优先建议评估 BFF。标准资料的建议与用户的产品选择分别记录，吞吐、部署或直连需求方面的取舍仍需按实际场景处理。

## 内存和 localStorage：登录体验不同，均不是 XSS 隔离边界

**只放内存**会缩短 token 的持久暴露时间，但普通页面重新加载后原执行上下文消失，AT/RT 也消失。随后可以重新发起授权码流程；若授权服务器已有有效登录会话且授权策略允许，未必需要重新输密码。然而仍可能发生页面跳转或用户确认，不能承诺跨站 iframe“静默登录”在所有浏览器里稳定可用。新标签页也不能假定自动继承另一个标签页的内存 token。[1][2]

**localStorage**可跨页面重载保留，并供同源标签页共享；同源恶意 JavaScript 同样可读取它。sessionStorage 限于标签页生命周期，但也能被该上下文的恶意脚本访问。IndexedDB 或闭包变量并不能自动把持续 XSS 变成安全场景。[2，§8.4–8.5]

在中间方案里，把 AT 仅放内存的恢复成本较低：页面加载后可凭有效后端会话重新取 AT，RT 不必持久化到浏览器。BFF 同样可以保留页面重载后的登录体验，但体验期限受后端会话、RT、撤销和重新认证策略共同约束。

**轮转有检测价值，但不消除 XSS。** 恶意脚本可能持续窃取最新令牌，或让合法应用不再使用被盗 RT，从而避免出现可检测的双重使用。发送者约束也不能保证阻止正在浏览器里执行的攻击代码借用客户端发请求。三种方案都仍需治理 XSS；不能把 HttpOnly、DPoP 或 rotation 宣传成“前端遭入侵也安全”。[2，§5.1、§9.2]

## Cookie 和 BFF 也有明确边界

- HttpOnly 禁止 JavaScript 读取 cookie，不阻止恶意 JavaScript 发出会自动携带 cookie 的同源请求。因此 BFF 降低 token 被带离浏览器长期使用的风险，但不消除当前浏览器被利用的风险。[2，§6.1]
- 会话 cookie 应采用 Secure、HttpOnly，并限制作用域。SameSite、明确的允许源、CSRF token/请求校验需要结合部署设计；SameSite 的“同站”与 CORS 的“同源”不是一回事，同站恶意子域仍可能构成威胁。OAuth 回调的 state/nonce/PKCE 检查和业务 cookie 请求的 CSRF 防护也不是同一层。[1][2，§6.1.3、§6.2.3]
- 仅把 RT 改放 HttpOnly cookie，不自动构成完整 BFF，也不自动获得机密客户端身份。若浏览器直接向授权服务器发送该 cookie，这是额外的 cookie 刷新接口设计，须说明 CSRF、跨站 cookie、撤销和协议兼容性；不能与本文“后端作为 OAuth Client 保管 RT”的中间方案混称。
- BFF 是职责，不必是额外独立 JVM。只要安全边界清楚，它可以作为应用后端的一个组成部分；前端仍可独立开发、构建和部署。是否需要代理到另一服务取决于实际拓扑，不应为了术语强制增加一次无意义网络跳转。

## 对当前项目的决策价值

### Spring 默认支持与扩展成本

通过 GitHub MCP 核对 Spring Security 7.2.0 对应提交 `00d500621a9561f353e63b596f4128230a70862c`，没有使用旧 jauth-hub 实现作为参考：[3]

- `OAuth2RefreshTokenGenerator` 对授权码模式的 public client 明确返回 `null`，因此仅注册 `refresh_token` grant type 不会让 SPA 自动获得 RT。
- **只替换 RT 生成器仍不够。** 默认 `PublicClientAuthenticationConverter` 只处理带 `code_verifier` 的授权码请求，其 provider 依赖该次授权码的 PKCE 验证。普通 refresh 请求不能直接复用这条客户端认证路径。刷新 provider 又要求存在已认证的客户端对象，并校验令牌与客户端绑定、grant、有效性和 scope。
- 如选择 SPA RT，需要一并设计 public client 刷新请求的处理路径，保留 client/token 绑定与权限边界，并实现及验证轮转关联、重放处置、原子消费、并发与网络重试。刷新 provider 中存在 `NONE`/DPoP 分支，不代表默认转换器已经提供完整可用的 public refresh 路径。
- 后端保管 RT 的两种方案采用 confidential client，能沿用框架现有刷新路径；但本项目承诺的严格令牌家族撤销、并发控制及失效传播仍须实现和验收，不能把默认轮转开关视为全部安全能力。

以上是默认实现及扩展范围的源码核验，尚未完成运行验证。不得通过把 SPA 假装成 confidential client 并把 client secret 发到浏览器来绕过限制。

### 选择建议

如果用户希望“页面刷新后继续登录，但不想让全部 API 绕经代理”，**后端保管 RT、浏览器仅持 AT** 是需要认真比较的中间选项，不能把讨论简化成“前端放 RT”与“完整 BFF”二选一。

如果用户明确要求纯 SPA 持有 RT，可以把它作为需要授权服务器支持与专门安全验收的客户端能力。至少应覆盖轮转及关联重放检测、绝对/闲置期限、并发刷新和网络重试、scope/resource 约束、撤销传播、内存或持久化存储的体验取舍。不要把机密客户端的 client secret 放入 SPA 来绕过框架对 public client 的策略。

另外需分别定位讨论对象：认证中心自己的登录/consent/管理 UI、独立业务应用的 OAuth Client，以及同 JVM 嵌入业务的 UI，并不必然使用同一种浏览器令牌模式。应按场景选择，不能因选定一种接入示例就把它套到所有界面。

本文不修改此前已确认的退出语义。草案对浏览器 RT 期限与授权服务器会话关联有建议，但本项目如何把普通退出、全设备退出、撤销授权及敏感变更对应到会话和令牌，仍应按已确认产品边界与令牌票继续收口。

## 来源与验证范围

1. [RFC 9700 §4.14.2：Refresh Token Recommendations](https://www.rfc-editor.org/rfc/rfc9700.html#section-4.14.2)，同时核对 [§2.2.2](https://www.rfc-editor.org/rfc/rfc9700.html#section-2.2.2)。正式 OAuth Security BCP：按风险决定是否发放 RT；public client 的 RT 使用发送者约束或轮转；绑定 scope/resource；轮转保留关联并检测重用。
2. [OAuth 2.0 for Browser-Based Applications，draft-ietf-oauth-browser-based-apps-26](https://www.ietf.org/archive/id/draft-ietf-oauth-browser-based-apps-26.html)：§5 攻击模型，§6.1 BFF，§6.2 token-mediating backend，§6.3 浏览器 OAuth Client，§8 存储，§9.2 发送者约束。本文核对的是明确版本的 **Internet-Draft**，不将其称为已发布 RFC，也不声称它是查询日最新版本。
3. Spring Security 7.2.0 固定提交源码：[OAuth2RefreshTokenGenerator](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/token/OAuth2RefreshTokenGenerator.java)、[PublicClientAuthenticationConverter](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/web/authentication/PublicClientAuthenticationConverter.java)、[PublicClientAuthenticationProvider](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/authentication/PublicClientAuthenticationProvider.java)、[OAuth2RefreshTokenAuthenticationProvider](https://github.com/spring-projects/spring-security/blob/00d500621a9561f353e63b596f4128230a70862c/oauth2/oauth2-authorization-server/src/main/java/org/springframework/security/oauth2/server/authorization/authentication/OAuth2RefreshTokenAuthenticationProvider.java)。

实际验证：通过 Python `urllib.request` 在线读取两份一手协议文档，逐段核对三类流程、public client RT 条件、CSRF、存储及 XSS 剩余风险；通过 GitHub MCP 核对上述 Spring 官方源码。没有读取旧项目代码，没有搭建或测试浏览器流程。后续产品选择以本文开头链接的决策记录为准，选择方案不等于实现或验收完成。
