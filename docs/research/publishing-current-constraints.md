# 2026 年发布渠道与 Maven Central 约束核验

查询日期：2026-11-29（Asia/Shanghai）。用于[交付与验收规划](https://github.com/Oatelauser/jauth-hub/issues/10)，仅记录事实与成本；首发渠道及 Central 上线时间仍由产品决策确认。本次未修改旧发布手册、未操作 Git、未查询用户凭据或实际发布。

## 已核实的纠正

| 主题 | 当前官方规则 | 对本地旧手册的影响 |
|---|---|---|
| OSSRH | Sonatype 明确：**2025-06-30 已关闭 OSSRH，全部 namespace 已迁往 Central Publisher Portal**。[S1] | “新账号用 Portal、老账号仍用旧 OSSRH”与旧 `oss.sonatype.org` / `s01.oss.sonatype.org` 发布路径已过时，不能直接作为新项目操作指令。 |
| 旧工具兼容 | Central 另有 OSSRH Staging API 兼容服务，仅翻译部分 Nexus 2 API；使用 **Central Portal User Token**，旧 OSSRH token 会返回 401。[S2] | 兼容服务不代表旧 OSSRH 仍在运行；新项目没有必须保留旧插件的理由。 |
| namespace 与坐标 | namespace 是发布权限前缀，约束 **groupId** 及其子命名空间；GAV 为 `groupId:artifactId:version`。[S3] | “artifactId 都得以 com.example 开头”错误。例：获准 `io.github.oatelauser` 后，可使用 `io.github.oatelauser:jauth-hub-starter:0.1.0`；这里只是坐标示例，未证明用户当前已获该 namespace 权限。 |
| 账号与验证 | 一个发布组织可管理一个或多个 namespace；GitHub 登录通常可自动验证相应个人 `io.github.<username>`，其他情况按 DNS/代码托管所有权验证。[S4] | “一个账号对应一个 namespace”“自助申请即无条件可用”均过度简化；实际必须处于已验证且有发布权限状态。 |
| 正式版不可变 | 已发布到 Central 的构件不能修改、覆盖或删除后重发；错误需发布新版本。[S5] | 删除未发布的 deployment/staging 只能清理待发布内容，不能解锁已发布 GAV；旧手册“drop 后重发”不能用于正式发布版本。 |
| SNAPSHOT | Central 正式仓库的 release 版本不能以 `-SNAPSHOT` 结尾；Portal 另有可按 namespace 开启的 snapshot 仓库，当前文档说明约 90 天清理、不走相同验证与保留保证。[S6][S7] | “Central 不收 SNAPSHOT”须限定正式仓库，不能推导为 Portal 完全不支持快照。快照也不能替代正式发布验收。 |

关键原文：“As of June 30, 2025 OSSRH has reached end of life and has been shut down. All OSSRH namespaces have been migrated to Central Publisher Portal.”[S1]

## 当前 Maven 发布的实际成本与完成判据

- 官方插件文档当前示例为 `org.sonatype.central:central-publishing-maven-plugin:0.12.0`，发布说明标注 2026-10-13。本次没有把此版本写入 POM，也不将它冻结为未来发布日的最新版本。[S8]
- 需要已验证 namespace、Portal token、PGP 签名、校验和、完整 POM 元数据，以及适用构件的 sources/javadoc 包；`pom` packaging 对源码/文档包有例外。插件可生成校验和，**不会自动替项目生成全部签名、源码、文档或正确元数据**。[S6][S8]
- `autoPublish` 默认 `false`；`mvn deploy` 默认等待上传并验证，不等同于已公开发布。自动发布后可使用 `waitUntil=published` 等待发布状态，仍需核对目标 GAV 能否从正常消费路径解析。[S8]
- 官方文档链接的插件仓库 README 当前提示：Maven 3.9.x 支持，3.10.x 从 0.12.0 支持，**Maven 4 尚未支持，可能构建成功却未发布**。这是插件仓库的兼容性声明，未来应随实际采用版本重新验证；不能把 Java 25 或 Spring Boot 4 与 Maven 4 混为一谈。[S9]
- 发布仓库规则通过，不代表本项目测试、安全、Native Image 或 API 兼容性验收通过。不能通过关闭 Javadoc 错误或上传占位包来替代本项目要求的真实文档交付。
- 2026 年官方政策仍称普通社区开源发布免费，但新增按组织统计的发布量规则，当前具体阈值以 Usage Center 为准；官方还规定具有商业性质的构件自 2026-10-01 起需 Publisher Pro，与发布量是独立条件。**本研究未判断本项目是否属于商业性质，也未核验用户账号用量、豁免或费用**；到 SDK 发布阶段需按当时项目定位和政策核实，不能承诺任何规模、用途都免费。[S10]

## 对“先 GitHub Release，后 Central”候选方案的影响

该候选方案在渠道能力上可行：GitHub Release 支持基于 Git tag 发布说明与二进制附件，因此可承载可执行 JAR、独立前端压缩包和 Linux native 包；单附件须小于 2 GiB。它不要求用户先建立 Central 发布身份。[G1]

首发是独立运行的认证服务时，先提供这些运行产物能直接满足部署需求。后续提供供其他工程通过 Maven/Gradle 引用的 embedded SDK / starter 时，再投入 Central 坐标、签名、发布身份、公共 API 版本及依赖消费验证，职责更清楚。这是成本分析与建议，**不是已接受决定**；延后 Central 不妨碍现在采用合理模块边界，也不保证后续嵌入式改造无成本。

仍需分别承担的交付成本：

- GitHub 附件中的可执行 JAR 不会自动成为 Central 可解析的库依赖；SDK 阶段需明确哪些普通 JAR、starter、BOM 等作为公共构件发布。
- 独立静态前端须有与后端版本对应的配置/部署说明及完整登录旅程验证；只上传 HTML/JS 压缩包不代表已部署或通过 UI 验收。
- Linux native 必须明确并实测 CPU 架构、运行库/基础系统要求；“Linux”不能代表所有发行版和架构通用。容器还需要镜像仓库、版本标签与 digest、构建及实际启动验证，GitHub Release 附件不会自动完成这些步骤。
- 无论是否采用 Central，都要核对源码 tag、构建产物、校验值及真实运行证据；Java 质量门禁、Native Image 和用户最终 UI 审核不因渠道变化而豁免。

## 来源与核验边界

- [S1 — Sonatype OSSRH Sunset](https://central.sonatype.org/pages/ossrh-eol/)。
- [S2 — Central OSSRH Staging API 兼容服务](https://central.sonatype.org/publish/publish-portal-ossrh-staging-api/)。
- [S3 — Namespace 与 groupId 的区别](https://central.sonatype.org/faq/namespaces-vs-groupids/)。
- [S4 — Namespace 注册与验证](https://central.sonatype.org/register/namespace/)。
- [S5 — 已发布构件不可修改](https://central.sonatype.org/faq/can-i-change-a-component/)。
- [S6 — Central 构件要求](https://central.sonatype.org/publish/requirements/)。
- [S7 — Portal Snapshot 发布](https://central.sonatype.org/publish/publish-portal-snapshots/)。
- [S8 — Central Maven 插件官方使用文档](https://central.sonatype.org/publish/publish-portal-maven/)。
- [S9 — 官方文档链接的插件仓库 README，GitHub MCP 固定 commit `83b36c7986db3bf141c379426dee42636b521452`](https://github.com/sonatype-nexus-community/central-publishing-maven-plugin/blob/83b36c7986db3bf141c379426dee42636b521452/README.md)。该仓库自身声明属于 Sonatype Nexus Community，不应将其描述为具有官方支持 SLA。
- [S10 — Maven Central 当前发布用量与商业发布规则](https://central.sonatype.org/publish/maven-central-publishing-limits/)。
- [G1 — GitHub Releases 与附件限制](https://docs.github.com/en/repositories/releasing-projects-on-github/about-releases)。

实际执行：以 Python `urllib.request` 在线读取以上官方页面，并以 GitHub MCP `get_file_contents` 读取插件 README；对页面正文核对日期、坐标定义、发布状态、版本不可变和 snapshot 保留限制。初次输出遇本地终端编码错误，随后用 ASCII 转义 JSON 成功重读；两个猜测文档路径返回 404，已从官方导航定位并读取正确 URL。未进行账户验证、PGP 签名、Maven 构建、上传、发布或下游依赖解析测试；无下载缓存或临时脚本落盘。
