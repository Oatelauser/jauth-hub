# 嵌入版 Maven 接入

在对应提交的 GitHub Actions 运行记录中下载 `jauth-hub-embedded-maven` 并解压。包内的 `repository/` 提供 JAuth Maven 构件，`frontend/` 提供已构建的认证页面，`example/` 是可单独构建的 Spring Boot 4.2 宿主示例。使用 Java 25 和 Maven。Spring Boot、数据库驱动及其他第三方依赖仍通过宿主配置的 Maven 仓库获取，例如 Maven Central。 [GitHub Actions](https://github.com/Oatelauser/jauth-hub/actions)

`BUILD-INFO.txt` 的 `Version:` 一行给出完整候选版本，`Source:` 记录完整提交 SHA。候选版本使用提交 SHA 的前 16 位。Windows 若提示路径过长，可解压到靠近盘符根目录的位置。接入宿主时固定这个版本，并保留对应的构件包。

## 验证并运行样例

从解压根目录校验文件，再给 Maven 指定本地文件仓库。示例的集成测试运行宿主和认证服务，验证 OIDC 登录、宿主账号接入及令牌撤销。也可以使用示例随附的 Maven Wrapper，把 `mvn` 或 `mvn.cmd` 换成 `sh example/mvnw` 或 `.\example\mvnw.cmd`。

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

打开宿主工作台，点击「使用 JAuth Hub 登录」，在认证页完成登录并保留 `example.read` 权限。返回工作台后可以查看账号主体与发行者。宿主和认证服务共用应用 JVM，默认分别使用 `localhost:8081` 和 `127.0.0.1:8082`，通过不同主机名隔离浏览器 Cookie。 [宿主工作台](http://localhost:8081)

## 在自己的项目中使用

将文件仓库和 `auth-embedded` 依赖加入宿主 POM，使用 `BUILD-INFO.txt` 中的完整版本替换示例值。 [Maven 仓库目录规范](https://maven.apache.org/repositories/layout.html)

```xml
<properties>
  <jauth.version>0.1.0-embed.gREPLACE_WITH_16_HEX</jauth.version>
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
    <artifactId>auth-embedded</artifactId>
    <version>${jauth.version}</version>
  </dependency>
</dependencies>
```

如果 Maven 配置了覆盖全部仓库的镜像，在 `settings.xml` 的镜像匹配规则里保留 `jauth-embedded-bundle` 这一本地仓库，例如 `*,!jauth-embedded-bundle`。其他依赖继续通过镜像解析。

宿主通过 `EmbeddedAuthServer.start(settings)` 启动认证服务，并在宿主停止时关闭返回的实例。设置独立认证发行者、端口和数据目录，把编译好的 `frontend/` 路径传给 `jauth.embedded.ui-directory`。宿主通过 OIDC 授权码和 S256 PKCE 登录，用已验证的发行者及 `sub` 关联业务用户。宿主接管账号启停、开户或密码验证时，可沿用示例中的适配接口。 [移植到宿主](../example-embedded/README.md#移植到宿主) · [宿主账号状态](../example-embedded/README.md#宿主账号状态) · [宿主管理的密码](../example-embedded/README.md#使用宿主管理的密码)
