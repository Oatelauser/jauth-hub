# JAuth Hub

JAuth Hub 是面向 Web 应用的 OAuth 2.1 / OIDC 认证中心，支持独立运行和嵌入 Spring Boot 宿主。后端使用 Java 25，提供独立构建的 Vue 前端。 [0.2.0 发行包](https://github.com/Oatelauser/jauth-hub/releases/tag/v0.2.0)

当前版本提供本地注册与登录、TOTP 和恢复码、GitHub 和 Google 身份接入、授权同意、OIDC 发现和公钥，以及带受众校验的不透明访问令牌。示例工作台通过服务端会话无跳转续期。用户可以查看并撤销已授权的应用，也可以退出所有设备。[运行完整示例](example-web/README.md) · [账号与管理员配置](docs/LOCAL_ACCOUNT_SETUP.md) · [接入 GitHub 和 Google](docs/UPSTREAM_SIGN_IN.md) · [令牌与撤销](docs/TOKEN_LIFECYCLE.md)

在「开发者中心」可登记自己的机密或公开 Web 应用。管理员通过「管理控制台」维护开发者准入、目标 API 和可用权限。[应用登记说明](docs/MANAGED_CLIENTS.md)

认证入口与 OAuth 端点使用共享配额。部署方可按入口流量调整阈值。[认证限流与反向代理配置](docs/RATE_LIMITS.md)

## 工程模块

| 模块 | 职责 |
| --- | --- |
| `auth-core` | 纯 Java 账号目录接口、身份与凭据规则、OAuth 客户端输入校验。 |
| `auth-jdbc` | 默认账号目录、应用和权限数据、授权及令牌族存储，以及 H2 与 PostgreSQL 迁移。 |
| `auth-spring` | OAuth/OIDC 端点、安全链、浏览器会话、第三方登录和产品用例编排。 |
| `auth-server` | 独立运行的启动入口、部署配置与集成验证。 |
| `auth-embedded` | 在宿主 JVM 内显式启动和关闭认证服务的库。 |
| `auth-embedded-starter` | Spring Boot 自动配置，按宿主配置启动和关闭嵌入式认证服务。 |
| `example-web` | 通过 OAuth/OIDC 接入的示例应用。 |
| `example-embedded` | 在一个 JVM 内运行宿主业务和认证服务的示例。 |

`auth-server` 依赖 `auth-spring`，后者使用 `auth-core` 和 `auth-jdbc`。认证模块一起打入一个可执行 JAR，在一个 JVM 内运行。Vue 前端独立构建，可由同域入口托管。

## 同 JVM 嵌入

Spring Boot 宿主可以引入 `auth-embedded-starter` 并设置 `jauth.embedded.enabled=true`，由宿主应用管理嵌入式认证服务的生命周期。代码接入也可调用 `EmbeddedAuthServer.start(settings)` 并负责关闭实例。两种方式均启动独立的认证 Web 上下文和监听端口，提供 OAuth/OIDC 端点、内置账号和独立构建的 Vue 前端。宿主通过已验证的 issuer 和 `sub` 关联业务用户。

宿主可注入账号状态查询，用稳定 ID 绑定已有 JAuth 账号，或为已有宿主用户创建并绑定 JAuth 普通账号。开户时可选择由宿主验证已有密码。宿主停用或增加安全版本时，已绑定账号的旧会话与授权凭据失效。[宿主开户接入](example-embedded/README.md#宿主开户)

宿主站点和认证站点使用各自的主机名。浏览器的 Cookie 按主机和路径处理，端口不参与隔离。配置独立的认证数据目录或数据库，并给认证前端和协议端点配置同一个对外地址。[运行嵌入示例](example-embedded/README.md) · [从 GitHub 构件包接入 Maven](docs/EMBEDDED_MAVEN.md)

## 本地运行

准备 Java 25 和满足 [前端引擎要求](frontend/package.json) 的 Node.js。从仓库根目录启动后端。

```sh
./mvnw -pl auth-server -am package
java -jar auth-server/target/auth-server-0.2.0.jar
```

Windows 使用 `mvnw.cmd`。在另一终端启动前端。

```sh
cd frontend
npm ci
npm run dev
```

打开 `http://localhost:5173/login`。页面使用同源请求访问后端，Vite 将健康检查与协议路径代理到本机 8080。普通账号和示例客户端由部署方显式配置。也可以直接请求以下端点检查配置。

```sh
curl -fsS http://localhost:5173/actuator/health/readiness
curl -fsS http://localhost:5173/.well-known/openid-configuration
curl -fsS http://localhost:5173/oauth2/jwks
```

## 部署起点

生产安装可选 Java 25 可执行 JAR 或 JVM 容器，前端静态文件单独部署。[离线产物、镜像与 Nginx 部署](docs/JVM_DEPLOYMENT.md)

| 变量 | 用途 |
| --- | --- |
| `JAUTH_ISSUER` | 完整的认证中心对外地址。默认 `http://localhost:5173`。部署时配置真实的 HTTPS 来源，和反向代理暴露的地址保持一致。 |
| `JAUTH_DATA_DIR` | 本地数据目录，默认 `./data`。用于 H2 文件库和本地开发密钥。目录须跨重启保留。 |
| `JAUTH_DB_URL` | PostgreSQL 的 JDBC 地址。设置后使用该数据源执行迁移，连接失败时停止启动。 |
| `JAUTH_DB_USERNAME`、`JAUTH_DB_PASSWORD` | 数据库连接凭据，由部署环境注入。 |
| `JAUTH_SIGNING_KEY_FILE` | HTTPS 部署挂载的 PKCS#8 RSA 私钥 PEM 文件。在启动前为进程配置读取权限，多实例使用同一份签名材料。 |
| `JAUTH_SIGNING_KEY_DIRECTORY` | 启用多实例共享签名密钥目录与自动轮转。操作见[签名密钥轮转](docs/SIGNING_KEY_ROTATION.md)。 |
| `JAUTH_BRAND_NAME` | 认证页面名称，默认 JAuth Hub。 |
| `JAUTH_BRAND_ACCENT` | 六位十六进制主题色，例如 `#22548c`。浅色会为链接和按钮自动加深。 |
| `JAUTH_BRAND_LOGO_FILE` | 可选 Logo 文件。支持最大 512 KiB 的 PNG、JPEG 或 WebP。 |
| `JAUTH_DEV_BACKEND` | 开发时可覆盖的 Vite 后端地址，默认 `http://127.0.0.1:8080`。 |

使用 `npm run build` 构建独立静态包。将 `frontend/dist` 发布到 HTTPS 入口，参考 [Nginx 路由示例](deploy/nginx/jauth-locations.conf) 将标准端点、上游回调和 API 代理给 JVM。H2 文件库适用于单实例，共享数据库部署使用 PostgreSQL。数据库密码和签名私钥放在工作区之外，备份密钥时同步保护访问权限。

浏览器会话默认使用 JDBC。按需通过 `JAUTH_SESSION_STORE=redis` 和 `JAUTH_REDIS_URL` 选择 Redis。[会话存储配置](docs/SESSION_STORAGE.md)

数据库还原后，按[备份恢复流程](docs/BACKUP_RESTORE.md)清理旧凭据并复核安全变更，再恢复服务。

## 构建验证

```sh
./mvnw verify
cd frontend
npm ci
npm run typecheck
npm run build
```

依赖漏洞扫描需要可用的 NVD 数据源。CI 可用 `NVD_API_KEY` 减少限流，扫描结果属于发版门禁。[Java 质量门禁](docs/CODE_QUALITY_TOOLS.md)
