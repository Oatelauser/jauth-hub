# Java 25 规约门禁预验

2026-12-01，在 Windows x86_64、Oracle JDK 25.0.3、Maven 3.9.10 上对照仓库手册的 P3C 配方和 PMD 7。输入为隔离的正反例，认证服务尚无产品源码参与检查。[交付验收要求](https://github.com/Oatelauser/jauth-hub/issues/11#issuecomment-7314661043)

## 输入与实际运行结果

两个 Java 25 类都在调用父类构造器前初始化局部变量，使用 Java 25 正式支持的构造器语法。正例在 `finally` 中执行 `release();`，反例只将该行改为 `return 2;`。两者均由同一 JDK 的 `javac --release 25` 编译成功。

| 源级和工具链 | 正例退出码 | 反例退出码 | PMD 结果 |
|---|---|---|---|
| Java 25，插件 3.28.0，PMD 7.29.0 | 0 | 1 | 正例零违规。反例第 15 行唯一命中 `ReturnFromFinallyBlock`，优先级 3，解析错误 0。 |
| Java 25，插件 3.21.2，PMD 6.55.0，P3C 2.1.1 | 1 | 1 | 均报 `Unsupported targetJdk value '25'`，检查在规则执行前终止。 |
| Java 17，插件 3.21.2，PMD 6.55.0，P3C 2.1.1 | 0 | 1 | 构造器改用 `super(Math.abs(cents));`，两份源码均通过 `javac --release 17`。反例第 14 行唯一命中 `AvoidReturnInFinallyRule`，优先级 2，解析错误 0。 |

该样例验证了新旧工具在一个行为上的判定和构建失败效果。两条规则的优先级不同；更多控制流、例外情况及消息策略仍需逐项比对。

## 复核配置

- 源文件为 `src/main/java/demo/CheckedAmount.java`。Java 25 构造器内的两条语句是 `int normalized = Math.abs(cents);` 和 `super(normalized);`。方法的 `try` 块执行 `return 1;`，两个版本的 `finally` 语句见上表。
- 插件配置均设 `targetJdk` 为相应源级，`analysisCache=false`、`printFailingErrors=true`，保留默认失败阈值。先将类编译到 `target/classes`。现代组为插件显式指定 `pmd-core` 与 `pmd-java` 7.29.0，唯一规则为 `category/java/errorprone.xml/ReturnFromFinallyBlock`。旧组使用仓库手册的九个 `ali-*.xml` 规则集。
- 实际命令为 `mvn -o -B -ntp -Dstyle.color=never org.apache.maven.plugins:maven-pmd-plugin:3.28.0:check` 或对应的 `3.21.2:check`。Java 17 旧组使用相同离线命令，省略 `-Dstyle.color=never`。有分析结果的运行均核对 `target/pmd.xml`。首次离线试跑未显式指定引擎，因本机缺少默认 7.17.0 依赖失败；表中现代组结果使用 7.29.0。

## 规则覆盖基数

从 Maven Central 下载正式 P3C 2.1.1 JAR 到内存，逐个读取规则集 XML 的直接 `rule` 定义。JAR 的 SHA-256 为 `e7afec9340a0f30f56f4fdcd3b9c49e79ed24253719fcb9f457f5bcb43e54860`。[发布构件](https://repo.maven.apache.org/maven2/com/alibaba/p3c/p3c-pmd/2.1.1/)

| 手册加载的规则集 | naming | oop | concurrent | set | constant | exception | comment | flowcontrol | other | 合计 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| XML 定义数 | 11 | 7 | 9 | 6 | 2 | 3 | 6 | 4 | 7 | 55 |

发布包另有一条 `ali-orm.xml` 规则，现有手册配置未加载。上述官方 PMD 7 内置规则实验只对照了一种行为。产品 Native 编译与登录流程属于独立验收项。

## 保留原规则的社区迁移包

另行读取中央仓库的 `io.github.loong95:p3c-pmd-jdk21:3.0.1`。该 JAR 的 SHA-256 为 `0360c9e33ddd220df4ffe2e3b43b6c7c6255a6d59e45902dfd8871fbb5e6669d`，发布 POM 使用 PMD 7.26.0。按九个规则集中的直接规则定义生成[逐项映射表](p3c-rule-map.csv)。比对确认 55 项规则名、定义的优先级和实现类名一一对应，55 个实现类均在候选 JAR 中。另外新增一条 `AvoidUseDeprecatedMethodRule`。上游集成测试使用 Java 21。规则清单匹配仍需配合 Java 25 的实际加载、判定与构建阻断结果使用。[社区项目源码及测试](https://github.com/loong95/p3c-cmd-jdk21/tree/14c3c4d46b9a1fb44643bfe050e3063bc35fd3e3) · [Maven Central 正式构件](https://repo.maven.apache.org/maven2/io/github/loong95/p3c-pmd-jdk21/3.0.1/)

## 社区规则包 Java 25 实测

在同一 JDK 与 Maven 下，将官方 Maven PMD 插件 3.28.0 的 `pmd-core` 和 `pmd-java` 锁为 7.29.0，并为其添加上述社区规则包。对社区依赖排除重复的 `pmd-java` 和未使用的 `pmd-cli`、`pmd-velocity`。启用手册九组 Java 规则，包含 55 条原名规则及一条新增规则，共 56 个定义。保持插件默认失败阈值。

| Java 25 输入 | 实际结果 |
|---|---|
| 正例，构造器在 `super` 前初始化变量，`finally` 中调用释放方法 | 编译 0，Maven 0，XML 零违规。 |
| 只改为在 `finally` 中返回 | 编译 0，Maven 1，唯一违规 `AvoidReturnInFinallyRule`，第 15 行，优先级 2。 |
| 加入 Spring Core 7.0.11，调用 `!StringUtils.hasLength(text)` | 编译 0，Maven 0，XML 零违规。 |
| 只改为调用相同依赖中已弃用的 `StringUtils.isEmpty(text)` | 编译 0，Maven 1，唯一违规 `AvoidUseDeprecatedMethodRule`，第 21 行，优先级 1。 |

四次均以 `javac --release 25` 编译。实际检查命令如下，临时仓库仅承接探针产生的文件，依赖读取本机已准备的缓存。

```text
mvn -o -B -ntp -Dstyle.color=never -Dmaven.repo.local=<temp-repo> -Dmaven.repo.local.tail=<warm-cache> org.apache.maven.plugins:maven-pmd-plugin:3.28.0:check
```

四份 XML 均没有处理错误、配置错误及被抑制的违规。Spring 例验证了从依赖解析出方法上的弃用标记。该依赖用于工具测试；认证项目的 Boot BOM 和产品类路径独立验证。全部自建样例目录和下载到临时仓库的材料已清理。

九组规则已整组加载，55 项原规则的配置映射有文件可复核。本次验证了其中一项原规则以及新增弃用规则的代表性行为，其他 54 项原规则未做逐条语义对照。正式发布仍须在真实产品源码与依赖类路径运行全量检查。

## 已采用的构建配方

用户选定 3.0.1 社区兼容包，仅作为 Maven 检查插件的依赖。JAR 的 SHA-256 见上文。在 Java 25 的项目手册和后端开发模板中，固定 `maven-pmd-plugin:3.28.0`、`pmd-core:7.29.0`、`pmd-java:7.29.0` 及九组完整规则，配置 `targetJdk=25` 和 `skipPmdError=false`。老项目可沿用其受支持源级的既有配方。

从最终手册抽取 XML 后重跑，正常样例退出 0，两份违规样例分别退出 1；加入语法无效源码后退出 1 并报告一项处理错误。由此避免扫描失败仍报告通过。模板在独立临时目录完整拷贝后，普通文件的写入前 hook 返回 0。模板和当前工作区两份手册内容一致，临时副本已清理。
