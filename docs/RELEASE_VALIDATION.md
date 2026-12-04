# 首版验证记录

## 嵌入版候选升级与回退演练

旧版使用 GitHub Release 的 `v0.1.0` JVM JAR，SHA-256 为 `743d7b903bb5daddc7ad924cce334b9a13f0dd786391719639f27ac19dc62290`，同时核对 Release 构件摘要和 `SHA256SUMS`。候选使用提交 `c5e8c5403140c3ebb0cf37bce2f06f809bf37b46` 本地构建的 JVM JAR，摘要为 `b279d18f943c9575b287801c7338c7b33f2e47c7c210db50a8e1ad3060f4ca1d`。演练使用 Java 25.0.3、独立 H2 文件和 PostgreSQL 18.7 测试库。 [旧版构件](https://github.com/Oatelauser/jauth-hub/releases/tag/v0.1.0)

- **原地升级**。两种数据库均由旧版初始化至 V19，候选启动后迁至 V22。已有本地账号、主体标识、上游绑定及 OIDC 发行者和签名公钥保持连续。升级前仍有效的访问凭据可继续使用，已撤销的授权保持失效。H2 另用本地 OIDC 提供方验证原绑定可以再次登录。
- **回退探测**。将旧 JAR 指向 V22 的隔离副本时，Flyway 报告库版本较新。旧版可能继续通过就绪检查，正式回退使用升级前的 V19 副本，配合旧版 JAR 自带的恢复命令。 [恢复流程](BACKUP_RESTORE.md#升级失败时回退)
- **候选版恢复**。候选 JAR 的 `restore prepare` 将 H2 的 V19 备份副本迁至 V22。处于待复核状态时启动被阻止，错误恢复 UUID 被拒绝。补回备份后的改密结果并执行匹配的 `restore reconcile` 后，就绪检查、OIDC 发现和 JWKS 恢复。用备份前实际签发的旧会话 Cookie、访问令牌、刷新令牌和未兑换授权码重新请求，均被拒绝。旧密码也失效，新密码可登录并完成授权。
- **旧版受控回退**。在另一份 H2 V19 副本上使用 `v0.1.0` JAR 执行准备和复核，迁移版本保持 V19。补回改密结果后，旧会话、访问和刷新令牌及旧密码保持失效。新密码及已绑定的 OIDC 身份均能重新登录，主体标识和签名公钥与升级前一致。
- **PostgreSQL 恢复和回退**。`pg_dump -Fc` 生成 V19 备份，`pg_restore` 还原到两个独立库。分别使用候选 JAR 和 `v0.1.0` JAR 执行准备和复核，最终库版本分别为 V22 和 V19。两库都拒绝未复核启动和错误 UUID，清空旧会话，并按记录补回改密、停用和解绑。重新开放后，旧访问令牌、刷新令牌和未兑换授权码仍失效，新密码可登录并签发新令牌。

演练使用独立运行的 JVM JAR 和合成账号。H2 在实例正常关闭后复制文件，PostgreSQL 使用独立的本机实例。本次校验覆盖上述数据和凭据状态，嵌入宿主自身的数据与安全状态按部署的恢复记录另行核对。

连接隔离 PostgreSQL 实例后执行 `mvnw.cmd -o -B -ntp -pl auth-server -am -Dtest=RestorePreparationIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`，H2 与 PostgreSQL 恢复集成测试共 4 项通过，0 失败、0 跳过。

## 0.1.0 冻结验证

- 使用 Java 25.0.3 在 Windows 本地执行 `mvnw.cmd -B -ntp -pl auth-server -am -Dtest=ManagedClientProtocolIntegrationTest,LocalWebAuthorizationTest -Dsurefire.failIfNoSpecifiedTests=false spotless:apply test`。17 项全过，覆盖 V19 迁移后大写 HTTPS、默认端口、较长的合法权限组合、停用应用后的同意记录展示，以及授权和会话撤销。独立 H2 数据样本验证从 V18 到 V19 的已有来源回填与同意记录保留。
- 第三版前端在 Chromium 实测键盘操作和无障碍树。登录报错把焦点移到提示，下一次 Tab 到达账号输入。确认框关联影响说明，默认聚焦取消，关闭后返回触发位置。320 像素宽度用键盘打开菜单并切换至管理控制台。
- 首发产物中的 `BUILD-INFO.txt` 记录对应源码提交、GitHub Actions 运行、构建工具与基础镜像、测试结果和容器摘要。JAR、前端与镜像归档使用 `SHA256SUMS` 校验。[首发部署与离线验证](JVM_DEPLOYMENT.md)

## 构建与部署

- V18 候选构建在 Java 25.0.3 上运行 `mvnw.cmd spotless:apply verify`，覆盖 H2、独立 PostgreSQL 18.7，以及启用 TLS 的 Redis 8.6.8。认证后端 111 项、示例工作台 12 项测试通过，0 跳过。Spotless、P3C、SpotBugs / FindSecBugs 和 OWASP NVD 扫描通过。Sonatype OSS Index 需要单独凭据，本轮扫描覆盖 NVD。前端通过 `npm run typecheck` 和 `npm run build`。
- 候选分支由 GitHub Actions 在 Ubuntu 24.04 x86_64 上使用 Java 25、PostgreSQL 18 和 Redis 8 验证，并生成 JAR、Vue 静态包及 JVM 镜像。离线包烟测覆盖 HTTPS 反向代理、登录 Cookie、容器替换后的 H2 会话与签名公钥连续性。[Linux 构建与烟测](https://github.com/Oatelauser/jauth-hub/actions/workflows/verify-jvm-package.yml?query=branch%3Acodex%2Frelease-operability)
- 使用 V18 集成 JAR 运行 `restore prepare`，将独立 H2 恢复副本从 V16 迁移到 V18。待复核时正常启动被拒绝，错误 UUID 也被拒绝。匹配的 `restore reconcile` 成功后，服务就绪返回 HTTP 200 `UP`，OIDC 发现和 RSA JWKS 正常，原始数据库校验值未变。上一轮还用 PostgreSQL 18.7 进行了物理备份恢复演练，按审计证据重新应用停用，并核对恢复审计事件。[恢复演练](https://github.com/Oatelauser/jauth-hub/issues/27)

## 浏览器和联邦登录

- 在第三版 Vue 生产构建中实测从账号概览进入已授权应用、开发者应用列表和管理控制台，再进入第三方登录设置。管理员可以在保存提供方前核对回调地址。桌面及移动端都能从统一导航切换当前账号有权限的工作区。
- 使用 V18 集成 JAR 和 Vue 生产构建实测管理员 TOTP、恢复码确认及开户设置。390 像素宽页面无横向溢出，确认对话框默认聚焦取消。管理员提交本地开户开关后，独立访客刷新注册页即可看到开放或关闭状态。部署方固定的第三方开户开关显示为只读。
- 通过 Vite 同域代理运行 V18 后端、生产构建的 Vue 前端和示例工作台。取消可选 `example.read` 时，工作台提示缺少权限并提供重新授权入口。补授权限后显示实时资料。用户在认证中心撤销授权后，既有业务会话再次读取时提示授权失效，页面未返回账号标识。
- 使用独立来源的纯浏览器公开应用实测同一 V16 构建。普通用户通过开发者 API 登记公开应用，浏览器以 Web Crypto 生成 S256 挑战并校验 state。在跨来源令牌请求中不带 Cookie 或客户端密钥，取得不透明访问令牌和 OIDC ID Token。返回中没有刷新令牌。跨来源 UserInfo 返回本次获准的用户名和主体，未获准的邮箱未返回。未登记来源的浏览器请求被拒绝。
- 使用两套实际 JVM 实例、独立 H2 文件及受信任的 HTTPS 证书，走完系统 A 到系统 B 的 OIDC 登录。A 登录后，B 保持未登录。用户主动在 B 选择 A，复用 A 会话。B 首次开户关闭时拒绝，开启后在确认页创建独立账号并续接原授权请求。使用 B 的公钥验证 ID Token，内省不透明令牌得到 B 应用的受众。A 退出后 B 的独立会话继续有效。
- GitHub 和 Google 已验证登录入口、精确回调、state 和 S256 PKCE 请求。用户在本地 Demo 完成真实 GitHub 授权并确认首次开户。随后用同一浏览器核对本地会话有效，账号显示 GitHub 已绑定。按 2026-12-03 确认的验收范围，本轮实登验收以 GitHub 为准。[第三方登录 Demo](UPSTREAM_DEMO.md)

## 内省性能

本地 V18 候选 JAR SHA-256 为 `badd61de214e30f302e1c0868765b84653c6aa9d6dd5d0f1a180037a00b9fea1`。Windows 11 x86_64（26200），Intel i7-14650HX（16 物理核、24 逻辑核），可见内存 31.6 GiB，Oracle HotSpot Java 25.0.3。两个 JVM 通过本机连接共享 PostgreSQL 18.7，使用 JDBC 会话，每个 JVM 的 Hikari 连接池为 2 至 10 个连接。

用授权码、S256 PKCE 和用户同意为 8 个账号签发 8 枚不透明访问令牌。使用同一个资源客户端（BCrypt 工作因子 10），4 个 Python 请求线程在同机通过 HTTP/1.1 保活访问 `/oauth2/introspect`，每节点 2 个线程。启用默认限流，每个请求内省最新状态。15 秒预热后，以约 24 请求/秒运行 60 秒并校验每次查询的有效性、受众及权限。

同一 JAR 另测一个 JVM 和文件型 H2 2.5.252。主机、请求数、连接池参数和限流保持一致，4 个请求线程都访问单节点。

| 拓扑 | 请求数 | 实测吞吐 | HTTP 往返 p50 | p95 | p99 | 错误率 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 单 JVM、H2 | 1,440 | 24.00 请求/秒 | 52.78 ms | 79.37 ms | 86.49 ms | 0% |
| 双 JVM、PostgreSQL | 1,440 | 23.98 请求/秒 | 85.97 ms | 111.86 ms | 130.49 ms | 0% |

该数据描述本机、固定负载下的观察结果。生产部署按实际 TLS、网络和令牌规模复测。
