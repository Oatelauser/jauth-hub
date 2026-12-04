# 首版验证记录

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
