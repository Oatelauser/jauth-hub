# 嵌入版 Maven 接入

从 GitHub Release 下载 `jauth-hub-0.2.0-embedded-maven.tar.gz` 和发行页的 `SHA256SUMS`。核对压缩包的 SHA-256 后解压到单独的目录。包内的 `repository/` 提供 JAuth Maven 构件，`frontend/` 提供已构建的认证页面，`example/` 是可单独构建的 Spring Boot 4.2 宿主示例。使用 Java 25 和 Maven。Spring Boot、数据库驱动及其他第三方依赖仍通过宿主配置的 Maven 仓库获取，例如 Maven Central。 [GitHub Release](https://github.com/Oatelauser/jauth-hub/releases/tag/v0.2.0)

`BUILD-INFO.txt` 的 `Version:` 记录 Maven 版本，`Source:` 记录完整提交 SHA。正式发行使用 `0.2.0`，分支候选版使用带提交标识的版本并由 GitHub Actions 提供。Windows 若提示路径过长，可解压到靠近盘符根目录的位置。接入宿主时固定版本并保留对应构件包。 [GitHub Actions](https://github.com/Oatelauser/jauth-hub/actions)

## 验证并运行样例

从解压根目录校验文件，再给 Maven 指定本地文件仓库。示例的集成测试运行宿主和认证服务，验证 OIDC 登录、宿主账号接入、令牌撤销。另有一套测试验证 Starter 的自动配置和生命周期。也可以使用示例随附的 Maven Wrapper，把 `mvn` 或 `mvn.cmd` 换成 `sh example/mvnw` 或 `.\example\mvnw.cmd`。

Linux

```bash
sha256sum --check --strict SHA256SUMS &&
  JAUTH_MAVEN_REPOSITORY_URL="$(python3 -c 'from pathlib import Path; print(Path("repository").resolve().as_uri())')" &&
  export JAUTH_MAVEN_REPOSITORY_URL &&
  mvn -f example/pom.xml test
```

Windows PowerShell

```powershell
Get-Content -LiteralPath SHA256SUMS | ForEach-Object {
    if ($_ -notmatch '^([0-9a-fA-F]{64})  (.+)$') { throw "Invalid checksum entry" }
    $expected = $Matches[1]
    $file = $Matches[2]
    if ((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash -ne $expected) {
        throw "Checksum mismatch for $file"
    }
}
$env:JAUTH_MAVEN_REPOSITORY_URL = ([Uri](Resolve-Path -LiteralPath repository).Path).AbsoluteUri
mvn.cmd -f example/pom.xml test
```

手动试用登录页时，按账号文件格式准备一个普通账号。继续使用上面配置的构件仓库地址，设置示例所需的账号文件和客户端密钥。 [账号文件格式](LOCAL_ACCOUNT_SETUP.md)

```bash
export EMBEDDED_AUTH_ACCOUNT_FILE=/absolute/path/to/account.properties
export EMBEDDED_AUTH_UI_DIR="$PWD/frontend"
export EMBEDDED_WEB_CLIENT_SECRET="$(openssl rand -hex 32)"
export EMBEDDED_RESOURCE_CLIENT_SECRET="$(openssl rand -hex 32)"
mvn -f example/pom.xml package
java -jar example/target/example-embedded.jar
```

```powershell
$env:EMBEDDED_AUTH_ACCOUNT_FILE = 'C:/path/to/account.properties'
$env:EMBEDDED_AUTH_UI_DIR = (Resolve-Path -LiteralPath frontend).Path
$env:EMBEDDED_WEB_CLIENT_SECRET = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
$env:EMBEDDED_RESOURCE_CLIENT_SECRET = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
mvn.cmd -f example/pom.xml package
java -jar example/target/example-embedded.jar
```

打开宿主工作台，点击「使用 JAuth Hub 登录」，在认证页完成登录并保留 `example.read` 权限。返回工作台后可以查看账号主体与发行者。工作台手动注册 `EmbeddedAuthServer` Bean，演示宿主控制认证实例的方式。宿主和认证服务共用 JVM，默认分别使用 `localhost:8081` 和 `127.0.0.1:8082`，通过不同主机名隔离浏览器 Cookie。 [宿主工作台](http://localhost:8081)

## 在自己的项目中使用

将文件仓库和 `auth-embedded-starter` 依赖加入宿主 POM，使用 `BUILD-INFO.txt` 中的完整版本替换示例值。 [Maven 仓库目录规范](https://maven.apache.org/repositories/layout.html)

```xml
<properties>
  <jauth.version>0.2.0</jauth.version>
</properties>

<repositories>
  <repository>
    <id>jauth-embedded-bundle</id>
    <url>${env.JAUTH_MAVEN_REPOSITORY_URL}</url>
    <releases><checksumPolicy>fail</checksumPolicy></releases>
    <snapshots><enabled>false</enabled></snapshots>
  </repository>
</repositories>

<dependencies>
  <dependency>
    <groupId>io.github.oatelauser.jauth</groupId>
    <artifactId>auth-embedded-starter</artifactId>
    <version>${jauth.version}</version>
  </dependency>
</dependencies>
```

如果 Maven 配置了覆盖全部仓库的镜像，在 `settings.xml` 的镜像匹配规则里保留 `jauth-embedded-bundle` 这一本地仓库，例如 `*,!jauth-embedded-bundle`。其他依赖继续通过镜像解析。

在宿主的 `application.yaml` 中显式开启 Starter，并配置发行者、独立监听端口和数据目录。可选的 `ui-directory` 指向包内编译好的 `frontend/`。

```yaml
jauth:
  embedded:
    enabled: true
    issuer: http://127.0.0.1:8082
    port: 8082
    data-dir: ./data/embedded-auth
    ui-directory: /path/to/frontend
    settings:
      '[server.address]': 127.0.0.1
      '[JAUTH_ACCOUNT_MAIL_POLICY]': no-mail
```

启用后，Starter 创建 `EmbeddedAuthServer` Bean，并在宿主停止时关闭它。子上下文读取 `settings` 中的额外运行时配置。同一项同时出现在外层显式属性和 `settings` 中时，以外层显式属性为准。使用带方括号的键将点号和大写字母保留给认证服务。宿主自己的 `server.*` 和数据源继续由宿主配置。生产部署应将 `issuer` 设为客户端可访问的认证服务地址，并配置相应的 HTTPS 入口。

宿主组件扫描应限定在业务包。嵌入依赖会将 JDBC、会话和安全相关类加入宿主 classpath，Spring Boot 仍会按宿主的配置和依赖应用相应的自动配置。有数据源且使用 Servlet 容器会话的宿主可在宿主侧排除 `JdbcSessionAutoConfiguration`，已有 JDBC 会话的宿主继续配置自己的会话存储。示例在宿主侧排除了数据源及 Spring Plus Web 和异常处理的自动配置。 [宿主自动配置说明](../example-embedded/README.md#移植到宿主)

使用 Starter 时，可以将 `HostAccountStateSource` 和 `HostAccountPasswordVerifier` 注册为宿主 Bean。提供密码验证 Bean 时，也要提供账号状态 Bean。宿主通过 OIDC 授权码和 S256 PKCE 登录，用已验证的发行者及 `sub` 关联业务用户。 [宿主账号状态](../example-embedded/README.md#宿主账号状态) · [宿主管理的密码](../example-embedded/README.md#使用宿主管理的密码)

如果要把 JAuth 管理员绑定到宿主账号，先保留一位启用且未绑定的本地应急管理员。宿主查询失败或账号被停用时，已绑定的管理员也会失去访问。本地改密不会恢复该宿主绑定的有效状态。 [管理员应急恢复](LOCAL_ACCOUNT_SETUP.md#全部管理员失去访问时)

手动接入可继续依赖 `auth-embedded`，由宿主调用 `EmbeddedAuthServer.start(settings)` 并负责关闭。使用 Starter 时，宿主自定义的 `EmbeddedAuthServer` Bean 优先。
