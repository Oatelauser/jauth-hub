# 会话存储

JAuth Hub 默认使用 JDBC 保存认证中心的浏览器会话。H2 和 PostgreSQL 均可用，按现有数据库配置运行即可。仅设置 Redis 地址会继续用 JDBC。

| 配置 | 含义 |
| --- | --- |
| `JAUTH_SESSION_STORE` | 默认 `jdbc`。设为 `redis` 后启用 Redis 会话。 |
| `JAUTH_REDIS_URL` | Redis 模式需要此项。示例为 `redis://cache.internal:6379/0`，使用 TLS 时采用 `rediss://cache.internal:6380/0`。带认证的地址由部署环境注入，地址中的特殊字符需做 URL 编码。 |
| `SPRING_DATA_REDIS_SSL_BUNDLE` | 可选的 Spring Boot TLS bundle 名称。使用企业 CA 时，可用 `SPRING_SSL_BUNDLE_PEM_CORP_TRUSTSTORE_CERTIFICATE=file:/run/secrets/redis-ca.pem` 配置名为 `corp` 的 CA。 |

Redis 保存会话、CSRF、授权跳转和登录过程中的临时状态。账号、OAuth 授权、令牌与撤销状态始终由关系数据库维护。账号级撤销会在下一次受保护请求检查数据库时生效。

同一 issuer 的各节点使用相同的 Redis 和关系数据库。同一 Redis 服务上的 issuer 使用各自的 `jauth:session:sha256:<issuer 摘要>` 命名空间。Redis 属于认证服务的信任边界，部署时应限制会话键的读写权限，并保留证书和主机名校验。

Redis 模式下，就绪检查会同时检查数据库及 Redis。Redis 不可用时，依赖会话的操作失败，就绪状态为 `DOWN`。服务不会自动改用数据库会话。默认的 Redis 会话实现使用 Redis 自身的过期机制。

切换存储需要让同一 issuer 的所有节点一起生效，浏览器须重新登录。切回曾使用的存储前应清除该 issuer 的旧会话，以免原先未到期的会话再次被识别。

## 验证

普通构建验证默认 JDBC 和 Redis 访问失败时的就绪状态。运行真实 Redis 用例时，向 Maven 进程设置 `JAUTH_TEST_REDIS_URL` 并运行以下命令。测试使用的 Redis 应独立于实际用户会话。TLS 测试另可通过 `JAUTH_TEST_REDIS_TLS_CERT` 指定测试 CA 的 PEM 路径。[Spring Boot 会话配置](https://docs.spring.io/spring-boot/reference/web/spring-session.html) · [Spring Boot Redis 连接配置](https://docs.spring.io/spring-boot/reference/data/nosql.html)

```sh
./mvnw -pl auth-server -am test -Dtest=SessionStoreConfigurationTest,RedisSessionStoreIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false
```
