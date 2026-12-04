# 单 JVM 嵌入示例

宿主工作台和 JAuth Hub 在两个独立的 Spring Servlet 应用上下文中运行，共用一个 JVM。宿主监听 `http://localhost:8081`，认证中心监听 `http://127.0.0.1:8082`，分别管理安全链、Cookie 和生命周期。关闭宿主时，Spring 调用嵌入实例的 `close()`。

工作台使用标准 OIDC 授权码和 S256 PKCE 登录。宿主持有自己的登录会话。访问 `/workbench/me` 时，工作台用不透明访问令牌向认证中心内省，并核对受众、权限与 ID Token 的主体。业务身份使用 `issuer` 和 `subject` 这一对稳定值。若用户撤销授权或访问令牌到期，工作台拒绝资料读取，用户可以从首页重新登录授权。

## 启动

需要 Java 25、Node.js 及生成 BCrypt 摘要的工具。先构建独立的 Vue 静态资源，再在仓库根目录打包宿主。Windows 使用 `npm.cmd` 与 `mvnw.cmd`。

```sh
(cd frontend && npm ci && npm run build)
./mvnw -pl example-embedded -am package
```

以下示例适用于装有 `htpasswd` 与 OpenSSL 的 shell。首次运行时为本地普通账号输入至少 12 个字符的密码。

```sh
umask 077
mkdir -p data/embedded-example
htpasswd -nBC 12 demo | sed 's/^[^:]*:/username=demo\npasswordHash=/' > data/embedded-example/account.properties
export EMBEDDED_AUTH_ACCOUNT_FILE="$PWD/data/embedded-example/account.properties"
export EMBEDDED_AUTH_UI_DIR="$PWD/frontend/dist"
export EMBEDDED_WEB_CLIENT_SECRET="$(openssl rand -hex 32)"
export EMBEDDED_RESOURCE_CLIENT_SECRET="$(openssl rand -hex 32)"
java -jar example-embedded/target/example-embedded-0.1.0.jar
```

PowerShell 中可引用已有的账号文件，并使用 .NET 产生两份独立客户端密钥。[账号文件格式](../docs/LOCAL_ACCOUNT_SETUP.md)

```powershell
$env:EMBEDDED_AUTH_ACCOUNT_FILE = 'C:/path/to/account.properties'
$env:EMBEDDED_AUTH_UI_DIR = (Resolve-Path frontend/dist).Path
$env:EMBEDDED_WEB_CLIENT_SECRET = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
$env:EMBEDDED_RESOURCE_CLIENT_SECRET = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
java -jar example-embedded/target/example-embedded-0.1.0.jar
```

打开 `http://localhost:8081`，点击「使用 JAuth Hub 登录」。在认证中心登录并保留 `example.read` 后，页面返回工作台，展示认证中心发行者与用户主体。另开 [已授权应用](http://127.0.0.1:8082/account/apps) 页面撤销应用授权，刷新工作台资料应返回 HTTP 401。启动示例时只需运行上述一个 JAR。

## 移植到宿主

宿主通过 `EmbeddedAuthServer.start(Map<String, Object>)` 显式启动 JAuth，并在自身停止时关闭返回的实例。宿主传入认证中心的发行者、监听端口、独立数据目录和所需的数据库或上游配置。开发时可以挂载编译后的 Vue 目录，生产的 HTTPS 反代使用认证中心发行者对应的来源。

将宿主的组件扫描限定在自己的业务包。示例的宿主入口在 `io.github.oatelauser.embeddedexample`，JAuth 组件由认证上下文单独装配。Spring Boot 4.2 的宿主已有数据源并继续使用 Servlet 容器会话时，可排除 `org.springframework.boot.session.jdbc.autoconfigure.JdbcSessionAutoConfiguration`，避免认证依赖带入的 Spring Session JDBC 改变宿主会话。使用 JDBC 会话的宿主继续配置自己的存储。示例排除了 Spring Plus 的 Web 和异常自动配置，已有 Spring Plus 配置的宿主可沿用自身选择。

浏览器 Cookie 不按端口隔离。本示例使用不同的本机主机名，应用接入仍以精确登记的 `http://localhost:8081/login/oauth2/code/jauth` 为准。更换认证端口时同时设置 `EMBEDDED_AUTH_PORT` 和 `EMBEDDED_AUTH_ISSUER`。更换宿主端口时同步设置 `EMBEDDED_HOST_CALLBACK`。

宿主负责该 JVM 的日志配置。保留 `org.apache.coyote.http11.Http11Processor` 的 `WARN` 级别，避免 Tomcat 的解析诊断记录 OAuth 回调参数。宿主持有原始的两份客户端密钥，嵌入实例只接收 BCrypt 摘要。
