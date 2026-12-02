# 示例工作台接入

在 `http://localhost:8081` 打开示例业务站点。业务后端通过 OIDC 接入认证中心，并用不透明访问令牌调用同一个示例 JVM 内的受保护 API。令牌保存在服务器会话，浏览器使用 HttpOnly 会话 Cookie。

访问令牌临近到期时，业务后端在当前请求中续期。同一会话的并发请求共用续期结果，后端保存轮转后的令牌。轮转结果无法确认时，工作台结束本地会话并返回登录。业务会话闲置 30 分钟失效，从登录起最长 12 小时。续期没有后台任务。示例部署使用一个 JVM；部署多个业务实例时，需要对共享会话的续期实现跨实例互斥。

## 本地准备

准备 Java 25、Node.js 以及生成 BCrypt 哈希的工具。下列终端示例使用 OpenSSL 和 Apache `htpasswd`。在仓库根目录打包两个应用。

```sh
./mvnw -pl auth-server,example-web -am package
```

在一个终端启动独立前端。认证中心以 `http://localhost:5173` 作为本地 issuer。

```sh
cd frontend
npm ci
npm run dev
```

在另一个终端回到仓库根目录，准备普通用户和两份独立客户端凭据。第一条 `htpasswd` 命令会交互式要求输入密码，登录时使用这个密码。

```sh
umask 077
mkdir -p data/example
htpasswd -nBC 12 demo | sed 's/^[^:]*:/username=demo\npasswordHash=/' > data/example/account.properties
export JAUTH_LOCAL_ACCOUNT_FILE="$PWD/data/example/account.properties"
export JAUTH_DATA_DIR="$PWD/data/example/state"

export EXAMPLE_WEB_CLIENT_SECRET="$(openssl rand -hex 32)"
export EXAMPLE_API_CLIENT_SECRET="$(openssl rand -hex 32)"
export JAUTH_WEB_CLIENT_SECRET_HASH="{bcrypt}$(printf '%s\n' "$EXAMPLE_WEB_CLIENT_SECRET" | htpasswd -niBC 12 web | cut -d: -f2)"
export JAUTH_RESOURCE_CLIENT_SECRET_HASH="{bcrypt}$(printf '%s\n' "$EXAMPLE_API_CLIENT_SECRET" | htpasswd -niBC 12 resource | cut -d: -f2)"

java -jar auth-server/target/auth-server-0.1.0-SNAPSHOT.jar &
auth_pid=$!
trap 'kill "$auth_pid" 2>/dev/null || true' EXIT
```

访问 `http://localhost:5173/actuator/health/readiness` 返回 `UP` 后，在同一终端启动业务应用。

```sh
java -jar example-web/target/example-web-0.1.0-SNAPSHOT.jar
```

账号文件只导入普通用户。数据库中已有同名用户时，导入会保留原账号。重新走一套示例时继续使用同一密码或选择新的数据目录。客户端密钥由示例业务侧持有，授权服务器只配置对应的 BCrypt 哈希。回调地址必须与实际 URL 精确一致。默认值是 `http://localhost:8081/login/oauth2/code/jauth`，分别可通过 `JAUTH_WEB_REDIRECT_URI` 和 `EXAMPLE_WEB_REDIRECT_URI` 配置。

## 实际走查

1. 打开 `http://localhost:8081` 并点击登录，浏览器进入认证中心。
2. 用 `demo` 和刚设置的密码登录。授权页会展示业务应用和请求的权限。
3. 保留 `example.read` 并确认。业务后端兑换授权码，校验 ID Token 并请求受保护 API。
4. 拒绝授权时回到业务端错误页。取消可选的 `example.read` 后仍能确认身份，业务端会提示当前授权缺少读取权限。
5. 撤销应用授权后，已登录的示例网站会提示重新授权。认证中心暂时无法校验时，资料接口返回 HTTP 503，页面提供手动重试。续期响应丢失或结果不明确时，示例结束自己的会话，用户可手动发起新的授权。

生产认证中心使用 HTTPS issuer 和挂载的签名密钥。此示例绑定本机回环地址，使用独立于认证中心的 Cookie。后续生产应用应为自己的站点配置 TLS、会话及密钥。[实施契约](../docs/planning/technical-implementation-contract.md)
