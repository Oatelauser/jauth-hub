# OAuth 2.1 / OIDC 重新实现：规划入口

更新日期：2026-12-02。

唯一正式决策地图：[认证基础设施重新实现：OAuth 2.1 / OIDC 产品与架构决策地图](https://github.com/Oatelauser/jauth-hub/issues/1)。已解决事项的详细答案只保存在各研究/决策票的 resolution comment；本地文件提供页面候选和检索入口，不复制票据结论。

用户明确要求：以后新项目统一使用本项目的认证与登录；从零建设 OAuth 2.1 + OIDC，不做旧JWT迁移，不参考旧jauth-hub代码；Java25 + Boot4.x；独立前端与明确可操作页面；最终功能发布GitHub。

- [决策票索引](decision-index.md)
- [首版技术实施契约](technical-implementation-contract.md)
- [Java 25 规约门禁预验](java25-quality-probe.md)
- [核心前端页面候选](frontend-pages.md)
- [领域词汇表](../../GLOSSARY.md)

产品、安全、技术和交付决策已确定。[第三版 UI 已通过用户审核](https://github.com/Oatelauser/jauth-hub/issues/12#issuecomment-7317649092)。正式开发从[建立可运行的独立 OAuth 2.1 / OIDC 开发基线](https://github.com/Oatelauser/jauth-hub/issues/13)开始。首版按 [Java 25 JVM 交付与验收](https://github.com/Oatelauser/jauth-hub/issues/10#issuecomment-7317717698) 执行。[最后技术收口：公共库适配与实现细节](https://github.com/Oatelauser/jauth-hub/issues/11)按模块评估用户提供的 [spring-plus-framework](https://github.com/Oatelauser/spring-plus-framework/tree/v1.1.0) 及其 Maven Central 发行物。用户已确认没有本地授权服务器 demo。研究分支为独立资料资产，不开PR、不合并到实现分支。旧远端main与代码历史保留。
