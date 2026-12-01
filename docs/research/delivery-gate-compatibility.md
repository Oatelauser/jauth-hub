# Java 25 门禁与 Native 交付边界核验

调研日期：2026-11-29（Asia/Shanghai）。支持“交付与质量门禁”决策，不替最后技术票选择工具版本或第三方库。仅查阅本地工具手册、上游官方文档和 GitHub MCP 源码，未参考旧 jauth-hub 实现。

## 问题一：现有 PMD/P3C 固定版本不能直接作为 Java 25 全量门禁

本地 `docs/CODE_QUALITY_TOOLS.md` 要求 `maven-pmd-plugin 3.21.x` 与 `p3c-pmd 2.1.1`，并建议对新语法解析问题排除文件。这与项目 Java 25 目标、全量检查及“不靠豁免让构建变绿”的要求存在需要明确解决的冲突。

| 核验项 | 一手证据 | 结论边界 |
|---|---|---|
| PMD 6.55.0 语言支持 | 官方表最高为 Java `20` / `20-preview`；`JavaLanguageModule` 源码注册相同版本 | **没有 Java 25 源级支持**。在 JDK 25 上启动分析工具，与正确解析/分析 Java 25 源码是两回事；本次也未验证其 JDK 25 运行兼容性。 |
| Maven PMD Plugin 代际 | Maven 官方历史表列 3.21.0 使用 PMD 6.55.0、3.22.0 使用 PMD 7.0.0 | 不能只升级插件、继续装载原 P3C 规则就宣布迁移完成。 |
| 当前 PMD 7 | GitHub 最新发布为 7.30.0；其语言表列 Java 25 自 7.16.0 支持，7.30.0 源码仍注册 `25` | 有支持 Java 25 标准源级的上游基础；不代表所有 PMD 7 版本都支持 Java 25，也不代表本项目全部规则已兼容。preview 语言支持应单独核验。 |
| P3C 官方规则包 | 当前官方 `p3c-pmd/pom.xml` 为 2.1.1，`pmd.version=6.15.0`；`AbstractAliRule` 使用旧类型解析器、`RuleContext.getSourceCodeFilename()` 等接口，规则使用旧 AST 节点 | 本次未取得官方 P3C 已适配 PMD 7 的证据。PMD 官方迁移指南明确自定义规则/API/AST 需要迁移；不能把旧规则包当 PMD 7 即插即用插件。 |

来源：

- [PMD 6.55 Java 语言表](https://docs.pmd-code.org/pmd-doc-6.55.0/pmd_languages_java.html)；[6.55 固定源码](https://github.com/pmd/pmd/blob/ef3455348603aa25f86894b9930f05f141f44d20/pmd-java/src/main/java/net/sourceforge/pmd/lang/java/JavaLanguageModule.java)。
- [Maven 插件与 PMD 版本历史](https://maven.apache.org/plugins/maven-pmd-plugin/examples/upgrading-PMD-at-runtime.html)；[PMD 7.30 Java 语言表](https://docs.pmd-code.org/pmd-doc-7.30.0/pmd_languages_java.html)；[7.30 固定源码](https://github.com/pmd/pmd/blob/c07be4e769c304d9bfc58ab9f24daa92d0c5cf4f/pmd-java/src/main/java/net/sourceforge/pmd/lang/java/JavaLanguageModule.java)。
- [P3C 固定 POM](https://github.com/alibaba/p3c/blob/6c59c8c36ecd8722c712d5685b8c3822c1c8b030/p3c-pmd/pom.xml)；[P3C 基类](https://github.com/alibaba/p3c/blob/6c59c8c36ecd8722c712d5685b8c3822c1c8b030/p3c-pmd/src/main/java/com/alibaba/p3c/pmd/lang/java/rule/AbstractAliRule.java)；[PMD 7 自定义规则迁移指南](https://docs.pmd-code.org/pmd-doc-7.30.0/pmd_userdocs_migrating_to_pmd7.html)。

**对交付决策的建议：** 保留 Java 25 和规约覆盖要求，将“门禁工具链与规则兼容性实证”列为实现前必须解决的技术前置条件。最后技术票确定规则迁移/替代/组合方式及对应的手册修订；本次不选方案、不修改手册。

完成该前置条件的证据应至少包括：在实际 Java 25 工程和实际依赖上全量解析无错误；规则确实被加载；代表性违规样例能够让构建失败；原有规约检查项与新工具链逐项对应，缺口明确处理。不得通过把分析源级伪装为旧版本、排除无法解析的业务源码、跳过规则加载错误、降低阈值或只报零违规，制造“全量通过”。PMD 能解析 Java 25 也不自动证明类型分析、P3C 规则、格式化器及字节码安全工具全部兼容。

## 问题二：Native 构建成功不等于动态认证配置与登录流程可用

Spring Boot 官方 Native/AOT 文档规定：classpath 在构建期固定；Spring Bean 定义不能在运行期变化；影响 Bean 是否存在的 `@Profile`、`@ConditionalOnProperty`、`.enabled` 类属性受构建期决策限制。反射、资源、序列化和动态代理还需要相应可达性信息。

这不等于“所有配置必须编译进二进制”。需要区分两类变化：

| 变化 | Native 下应如何理解 |
|---|---|
| 运行时新增/修改下游 RegisteredClient、回调地址、scope、secret，或更新已有上游 provider 的配置数据 | **可以设计为数据操作**：由已编入镜像的服务、仓储和协议实现读取。是否无需重启生效取决于仓储、缓存和刷新机制；不能仅凭 Native 支持推断已实现热更新。 |
| 运行时增加未编入的认证插件/JAR、改变条件 Bean 的存在性、切换未构建的 Spring 配置拓扑 | **不能作为同一 Native 二进制的默认承诺**。需要预先纳入实现和可达性，或重新构建相应产物。 |

因此，若管理端允许运行时配置 GitHub/Google 等上游，必须在 AOT 阶段保留 OAuth2 Client 基础设施，把运行时启停设计为既有组件读取配置数据后的行为；不能仅依靠构建时为空的 `spring.security.oauth2.client.registration.*` 或一个条件 Bean，指望上线后填数据就自动出现原本没有的安全链。此为根据官方 AOT 约束得到的架构要求，具体仓储与自动配置行为需最后技术票实证。

交付验证应包含**启动实际 Native 可执行文件并执行关键流**：在镜像构建之后新增/更新客户端及已支持的上游配置，再完成授权码 + PKCE、第三方登录、opaque UserInfo/内省、refresh 轮转、撤销，以及外置密钥读取/轮换和重启后的持久化恢复。反射缺失、序列化、TLS/证书与加密提供者问题可能只在相应路径执行时暴露。测试工具和精确矩阵留最后技术票确定，不因本研究扩展已确认首发范围。

官方提供 `mvn -PnativeTest test` 执行 Native 测试；AOT 生成后的 JVM 启动也可辅助定位问题，但两者都不能把“仅运行 native:compile 成功”改称完整 Native 验收。此处列命令仅说明官方能力，**本次未执行**。

来源：[Spring Boot Native/AOT 限制](https://docs.spring.io/spring-boot/reference/packaging/native-image/introducing-graalvm-native-images.html)、[AOT 与运行时 Bean 限制](https://docs.spring.io/spring-boot/reference/packaging/aot.html)、[官方 Native 测试方法](https://docs.spring.io/spring-boot/how-to/native-image/testing-native-applications.html)。本地 Native 手册自身也要求测试可执行文件及全部关键路径，不能止于构建成功。

## 实际执行与未验证项

- 已读取本地质量工具与 Native 手册；通过 GitHub MCP 查询 PMD 发布、6.55.0/7.30.0 语言模块、P3C POM 与规则源码，使用 `get_tag` 取得真正 commit 固定引用。
- 已在线读取 PMD、Apache Maven 和 Spring Boot 官方文档，核对语言支持、规则迁移、AOT 限制和 Native 测试入口。
- **未运行** Maven/PMD/P3C 兼容测试、Java 25 编译、Native 编译或任何认证流程；未选定最终库与版本，未修改工具手册或业务源码，未执行 Git/远端写操作。
- 无下载的 scratch 工程、依赖缓存或临时脚本需要清理；研究资产只有本文。
