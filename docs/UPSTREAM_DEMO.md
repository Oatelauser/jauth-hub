# 第三方登录演示

用独立 H2 数据目录运行 JAuth Hub，接入自己的 GitHub OAuth App 和 Google Web OAuth 客户端。可先配置其中一个提供方。演示采用 `http://127.0.0.1:5173`，请在浏览器、服务配置和上游回调中统一使用该地址。

## 创建测试客户端

| 提供方 | 需要填写的地址 |
| --- | --- |
| GitHub OAuth App | Homepage URL 为 `http://127.0.0.1:5173`，Authorization callback URL 为 `http://127.0.0.1:5173/login/oauth2/code/github`。 |
| Google Web application | Authorized redirect URI 为 `http://127.0.0.1:5173/login/oauth2/code/google`。使用外部受众的 Testing 模式时，将登录账号添加到测试用户。 |

GitHub 的 OAuth App 每个应用只有一个 callback URL，建议为本地演示单独创建。Google 选择 Web application 类型。保管好两个提供方发放的客户端密钥。[GitHub 创建 OAuth App](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/creating-an-oauth-app) · [Google Web Server OAuth](https://developers.google.com/identity/protocols/oauth2/web-server)

## 启动演示

在仓库根目录打包 Java 25 后端，并在另一个终端启动 Vue 前端。Windows 用 `mvnw.cmd`。

```sh
./mvnw -pl auth-server -am package
cd frontend
npm ci
npm run dev
```

在未加载其他部署配置的终端回到仓库根目录。通过本机受保护的环境配置注入 `JAUTH_GITHUB_CLIENT_ID` 与 `JAUTH_GITHUB_CLIENT_SECRET`，以及 `JAUTH_GOOGLE_CLIENT_ID` 与 `JAUTH_GOOGLE_CLIENT_SECRET`。每个提供方的客户端 ID 与密钥须成对设置。密钥仅在 Java 服务端使用。

在该终端设置以下本地演示参数并启动后端。演示显式开启首次开户，使用独立的本地数据库，开户无需邮箱。生产开户按默认关闭策略及实际邮件要求配置。

```powershell
$env:JAUTH_ISSUER = 'http://127.0.0.1:5173'
$env:JAUTH_DATA_DIR = './data/upstream-demo'
$env:JAUTH_DB_URL = 'jdbc:h2:file:./data/upstream-demo/jauth'
$env:JAUTH_ACCOUNT_MAIL_POLICY = 'no-mail'
$env:JAUTH_EXTERNAL_SIGNUP_ENABLED = 'true'
java -jar auth-server/target/auth-server-0.1.0.jar
```

```sh
export JAUTH_ISSUER=http://127.0.0.1:5173 JAUTH_DATA_DIR=./data/upstream-demo
export JAUTH_DB_URL=jdbc:h2:file:./data/upstream-demo/jauth
export JAUTH_ACCOUNT_MAIL_POLICY=no-mail JAUTH_EXTERNAL_SIGNUP_ENABLED=true
java -jar auth-server/target/auth-server-0.1.0.jar
```

也可以用管理员账号登录，从「管理控制台 → 登录提供方」新增并启用提供方。使用这一方式时，省略相同提供方的环境变量配置，登录页重新打开就会显示新入口。环境变量配置的提供方在管理页显示为只读。本地演示可在启动前设置 `JAUTH_ADMIN_MFA_REQUIRED=false`，允许还未绑定验证器的管理员完成密码认证后登录。[管理和绑定说明](UPSTREAM_SIGN_IN.md)

## 验证

1. 打开 `http://127.0.0.1:5173/login`，确认已启用的提供方有对应入口。
2. 选择 GitHub，在 GitHub 登录并完成授权。回到 JAuth Hub 后，确认创建本地账号，再检查「登录方式」中的绑定状态。
3. 按需在新的浏览器会话里验证再次使用 GitHub 登录，或为 Google 重复开户流程。也可以先登录已有本地账号，再从「登录方式」绑定另一身份。

本地可以先检查入口和精确回调。传入已启用的提供方即可。此脚本在浏览器跳转前停止，真实回调仍由上述操作验证。

```sh
node scripts/check-upstream-demo.mjs http://127.0.0.1:5173 github
```

## 暂无测试客户端

可以先用本地模拟 OIDC 提供方运行后端集成演示，无需 GitHub 或 Google 账号。演示通过 HTTPS 发现提供方、发起授权、兑换授权码、验证签名，并检查首次开户与再次登录时复用本地账号。要在浏览器体验业务站点的登录和授权，运行[示例工作台](../example-web/README.md)。

```sh
./mvnw -pl auth-server -am test -Dtest=ManagedOidcSignInIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false
```
