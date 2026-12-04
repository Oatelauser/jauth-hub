# Java 25 部署与交付

生产验收基线为 Ubuntu 24.04 LTS x86_64。后端通过 Java 25 可执行 JAR 或 JVM 容器运行，Vue 静态文件单独部署。Nginx 使用同一个 HTTPS 入口提供页面，并将协议和 API 路由转到本机 8080。

## 构建离线产物

在 Linux x86_64 的构建主机上准备 Java 25、Node.js 24、Docker 和网络。先构建与验证，再预装官方 Java 25 Ubuntu 24.04 基础镜像。打包脚本生成独立 JAR、前端压缩包、镜像压缩包及 `SHA256SUMS`。基础镜像已在本地时，打包阶段可离线运行。[Eclipse Temurin 官方镜像](https://hub.docker.com/_/eclipse-temurin)

```bash
./mvnw -B -ntp verify
(cd frontend && npm ci && npm run typecheck && npm run build)
docker pull --platform linux/amd64 docker.io/library/eclipse-temurin:25-jre-noble
version=0.1.0
bash scripts/package-jvm.sh "$version" "auth-server/target/auth-server-$version.jar" frontend/dist target/jvm-release
bash scripts/smoke-jvm-package.sh "$version" target/jvm-release
```

冒烟验证会使用本机 `18443`、Nginx、curl、OpenSSL 和 Python 3。它加载镜像压缩包，验证 Linux amd64、容器用户、HTTPS 反代、会话 Cookie，以及替换容器后的 H2 会话和公钥连续性。使用 Podman 时，先预装相同平台的基础镜像，再为两条脚本命令设置 `CONTAINER_ENGINE=podman`。Ubuntu 24.04 CI 执行完整构建并保存工作流验收产物。

## 安装镜像与前端

从 [GitHub Release](https://github.com/Oatelauser/jauth-hub/releases/tag/v0.1.0) 获取产物和 `BUILD-INFO.txt`。该文件记录源码提交、构建平台和镜像版本摘要。有注册表访问权限的部署环境也可按其中的 `Registry image` 使用 `docker pull`，然后将下文 `docker run` 的镜像参数替换成该摘要引用。

离线部署时，将整个产物目录带到部署主机，并预先准备 [Nginx 路由示例](../deploy/nginx/jauth-locations.conf)。在产物目录验证摘要，加载镜像并提取前端文件。

```bash
version=0.1.0
sha256sum -c SHA256SUMS
docker image load -i "jauth-hub-$version-linux-amd64-image.tar.gz"
sudo install -d -m 0755 /srv/jauth/frontend
sudo tar -xzf "jauth-hub-$version-frontend.tar.gz" -C /srv/jauth/frontend
sudo install -d -o 10001 -g 10001 -m 0750 /srv/jauth/data /srv/jauth/keys
```

镜像进程使用 UID/GID `10001`。数据目录需要可写，签名私钥和 MFA 密钥需要可读。将生产密钥放在 `/srv/jauth/keys`，部署账号设置只读权限并保护备份。RSA 私钥使用 PKCS#8 PEM，MFA 密钥文件包含 32 字节随机值的 Base64 编码。保留相同密钥并挂载到所有认证实例。[管理员和 MFA 配置](LOCAL_ACCOUNT_SETUP.md)

在 `/etc/jauth/jauth.env` 写入部署设置，限制该文件的读取权限。将示例域名替换成实际 HTTPS 入口，文件路径使用容器内的位置。

```dotenv
JAUTH_ISSUER=https://auth.example.org
JAUTH_SIGNING_KEY_FILE=/run/jauth/keys/signing.pem
JAUTH_MFA_KEY_FILE=/run/jauth/keys/mfa.base64
```

启用共享签名轮转时，再设置 `JAUTH_SIGNING_KEY_DIRECTORY=/run/jauth/keys`，确保 `JAUTH_SIGNING_KEY_FILE` 指向该目录内的初始私钥。轮转和应急操作的受控文件通过 `JAUTH_SIGNING_OPERATION_FILE` 挂载，在实例启动时处理。所有实例使用同名、内容一致的私钥文件。[签名密钥轮转](SIGNING_KEY_ROTATION.md)

使用 PostgreSQL 时，通过部署环境设置 `JAUTH_DB_URL`、`JAUTH_DB_USERNAME` 和 `JAUTH_DB_PASSWORD`。容器里的 `localhost` 指向容器自己，地址应使用容器可访问的数据库域名。未设置数据库地址时，单实例使用挂载数据目录里的 H2 文件。共享数据库实例按统一迁移顺序发布。

```bash
docker run -d --name jauth-hub --pull never \
  --read-only --tmpfs /tmp:rw,nosuid,nodev,mode=1777 \
  --cap-drop ALL --security-opt no-new-privileges \
  --publish 127.0.0.1:8080:8080 --env-file /etc/jauth/jauth.env \
  --mount type=bind,source=/srv/jauth/data,target=/var/lib/jauth \
  --mount type=bind,source=/srv/jauth/keys,target=/run/jauth/keys,readonly \
  "localhost/jauth-hub:$version"
```

将路由示例放进对应的 Nginx HTTPS `server` 块，并在 `http` 块加载标准 `mime.types`。配置 TLS 证书后，运行 `nginx -t` 并由部署服务重载。外部请求使用认证中心的完整发行者地址，同时保留容器发布端口的本机绑定。

```bash
curl -fsS https://auth.example.org/login >/dev/null
curl -fsS https://auth.example.org/actuator/health/readiness
curl -fsS https://auth.example.org/.well-known/openid-configuration
```

## 两个认证实例共用 PostgreSQL

1. 两个实例使用同一个 `JAUTH_ISSUER` 和 PostgreSQL 库，挂载相同的签名与 MFA 密钥。默认 JDBC 会话也存到该库。启用 Redis 时，两个实例使用相同的 Redis 配置。[会话存储配置](SESSION_STORAGE.md)
2. 初装或升级时先关闭外部流量。升级前备份数据库与密钥，停止旧实例。仅启动一台新实例，由 Flyway 完成迁移。检查启动日志中的迁移版本，并确认本机就绪端点返回 `UP`。再启动第二台，确认 Flyway 校验通过且没有待执行迁移。迁移失败时继续维护并按[恢复流程](BACKUP_RESTORE.md)处置。
3. 在同一主机运行两个容器时，使用不同容器名和本机发布端口，例如 `127.0.0.1:8080:8080` 与 `127.0.0.1:8082:8080`。两个容器分别挂载运行数据目录，共用只读密钥。Nginx 的 `http` 块可使用如下流量池。

```nginx
upstream jauth_backend {
    server 127.0.0.1:8080;
    server 127.0.0.1:8082;
}
```

将[路由示例](../deploy/nginx/jauth-locations.conf)内的认证后端地址改为 `http://jauth_backend`，按实例探测就绪，启用时间同步。登录与令牌一致性依赖共享状态，流量池可将同一用户的后续请求分配给另一节点。切换流量前，检查两台返回相同 issuer 和活动公钥，并执行跨节点授权撤销演练。

## 使用独立 JAR

通过 Java 25 和专用服务账号启动。沿用同域入口和本机 8080 反代，环境中的 `JAUTH_DATA_DIR`、`JAUTH_SIGNING_KEY_FILE` 和 `JAUTH_MFA_KEY_FILE` 指向宿主机受保护的路径。环境配置沿用上面的 PostgreSQL 或 H2 选择。

```bash
java -jar "jauth-hub-$version.jar"
```

持久化数据和签名材料需要一起备份。例行升级在维护窗口部署经过验收的产物，并在切换流量前核对就绪端点及发行者信息。[版本发布流程](RELEASE_PROCESS.md) · [备份与恢复](BACKUP_RESTORE.md)

## 健康检查与指标

负载均衡器使用 `/actuator/health/readiness` 判断实例是否接流量。持续失败时检查数据库、签名密钥和已配置的 Redis。用 `/actuator/health/liveness` 监测进程是否存活，避免数据库暂时故障触发所有实例同时重启。

部署方可设置 `JAUTH_JMX_METRICS=true`，用同机、具备权限的 JVM 管理客户端查看 `org.springframework.boot` 下的 `Metrics` 和 `Health`。可先观察 `jvm.memory.used`、`hikaricp.connections.pending` 和 `http.server.requests`。生产告警按实测基线设置，并关注就绪实例数、数据库连接等待和 HTTP 5xx 持续上升。

首版的过期令牌与放弃的授权请求会被拒绝，部分历史记录仍保留在数据库中。部署时按授权量监控数据库占用和备份时间。保留已消费刷新令牌的历史是检测重放的一部分，清理数据前需核对保留范围。已授权应用页会逐项读取应用信息，授权应用较多时纳入响应耗时监控。

离线部署可使用本地账号和批准的内网 OIDC。开启 GitHub 或 Google 登录时，用户浏览器需能访问提供方的授权页，JVM 也需出站连接相应的 HTTPS 令牌与身份端点。GitHub 使用 `github.com` 和 `api.github.com`；Google 使用 `accounts.google.com`、`oauth2.googleapis.com` 和 `www.googleapis.com`。从生产网络实测连通与证书验证后再开放入口。[第三方登录演示](UPSTREAM_DEMO.md)
