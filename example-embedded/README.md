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

### 宿主账号状态

用 `EmbeddedAuthServer.start(settings, accountStateSource)` 传入 `HostAccountStateSource`。宿主验证绑定授权后，从受信任代码调用 `server.bindAccount(jauthSubject, hostAccountId)`。两边均使用不可重用的稳定标识，JAuth 的 subject 仍可从已验证的 OIDC 登录结果取得。首次绑定会结束旧凭据的有效性，重复提交同一对标识不会重复撤销。

假设宿主的用户表名是 `host_users`，以下适配器从宿主自己的数据源查询状态。将返回的实例注册为宿主的可关闭 Bean。

```java
var accountQueries = new JdbcTemplate(hostDataSource);
accountQueries.setQueryTimeout(2);
HostAccountStateSource accountStateSource = id -> accountQueries.query(
        "select enabled, security_revision from host_users where id = ?",
        (row, index) -> new HostAccountStateSource.State(row.getBoolean(1), row.getLong(2)),
        id).stream().findFirst();
var server = EmbeddedAuthServer.start(settings, accountStateSource);
```

适配器读取宿主主库已提交的启停状态和安全版本，配置连接及查询超时。每次停用、启用或主动撤销时，在宿主事务中同步递增版本。先提交宿主事务，再调用 JAuth，避免两个数据库互相等待。即使 JAuth 在停用期间没有收到请求，恢复启用后的旧会话、授权码和令牌仍然失效。已进入执行的业务请求可能继续完成。

查不到绑定用户、宿主查询不可用或版本回退时，绑定账号无法认证或使用令牌。未绑定账号继续使用内置目录，可以保留独立的应急管理员。管理控制台仍展示 JAuth 自己的启停状态。JAuth 管理本地密码、MFA、身份绑定和授权同意。整库恢复时，在恢复流量前核对并补回恢复点之后的绑定，宿主的安全版本也需保持单调递增。

### 宿主开户

宿主可为已经提交且处于启用状态的宿主用户创建 JAuth 普通账号。先由宿主验证调用方身份、开户权限和目标用户归属，再从同进程的受信任管理代码调用。公开注册仍由各自的开户开关控制。

```java
String subject = server.provisionAccount(requestId, hostAccountId, username, initialPassword, verifiedEmail);
```

宿主应为每次开户操作生成并持久保存一个随机 `UUID`。`initialPassword` 是为 JAuth 单独生成的初始密码，请通过受保护的渠道交给用户。`verified-email` 模式要求宿主核实邮箱归属后传入 `verifiedEmail`，`no-mail` 模式允许传入 `null`。JAuth 在同一个事务中创建账号和绑定，并返回稳定的 `subject`。

超时后，用原请求标识、宿主用户 ID 和用户名重试。若绑定和账号仍符合原请求，返回原 `subject`，保留当前密码和邮箱。请求与绑定不符、用户名已变更或账号已删除时，重试会被拒绝。新请求遇到已绑定的宿主用户或被占用的用户名、已验证邮箱时会失败。删除账号后，JAuth 在账号墓碑上保留随机请求标识，防止延迟重试重新开户。需要为仍有效的宿主用户重新开户时，由宿主重新核验并发起新请求，JAuth 将分配新的 `subject`。

从备份恢复时，开放开户前核对宿主保留的请求记录及恢复点之后的删除。恢复后的库可能缺少后来写入的请求标识。

### 使用宿主管理的密码

通过 `HostAccountPasswordVerifier` 接入宿主现有的密码验证器，再使用 `provisionHostPasswordAccount` 为已启用的宿主账号开户。使用上文相同的开户授权、请求标识和邮箱策略。

```java
HostAccountPasswordVerifier verifier = hostCredentials::verifyAndReadRevision;
var server = EmbeddedAuthServer.start(settings, accountStateSource, verifier);
String subject = server.provisionHostPasswordAccount(requestId, hostAccountId, username, verifiedEmail);
```

实现 `verifyAndReadRevision` 时，用宿主稳定 ID 从权威库读取同一份已提交的启用状态、密码散列和安全版本。按宿主规则验证用户输入，成功返回该快照的 `OptionalLong.of(revision)`，验证失败返回 `OptionalLong.empty()`，存储故障抛出异常。适配器须沿用宿主的限流和锁定策略，设置连接与读取超时，避免记录密码或将散列传给 JAuth。

用户在 JAuth 登录页输入开户时登记的 JAuth 用户名和已有宿主密码。宿主密码沿用表单的 256 长度限制（按 Java `String.length()` 计算）。登录、MFA 和第三方身份绑定仍走原流程，解绑最后一个可用的第三方登录方式前需要验证宿主密码。修改和找回宿主密码由宿主处理。宿主在同一事务中更新密码与安全版本，JAuth 会拒绝过时的密码验证结果并撤销旧会话及授权。原有 `provisionAccount` 账号继续使用自己的 JAuth 密码。
