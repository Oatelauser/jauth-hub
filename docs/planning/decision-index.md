# 决策票索引

唯一正式地图：[认证基础设施重新实现：OAuth 2.1 / OIDC 产品与架构决策地图](https://github.com/Oatelauser/jauth-hub/issues/1)。实时状态、认领和前置阻塞以GitHub为准。这里仅提供便于检索的链接；正文与答案保存在对应Issue。

十张决策已完成，用户已亲自批准第三版界面。首版后端交付以 Java 25 JVM 为准，最新范围以[交付与验收契约](release-acceptance.md)为准。[第三版原型审核](https://github.com/Oatelauser/jauth-hub/issues/12) · [第三版交互原型](https://github.com/Oatelauser/jauth-hub/blob/724b62fa003341e99a56d6d1e191b97ae691c18c/docs/planning/prototypes/jauth-ui-review.html)

| 决策票 | 类型 | 前置 |
|---|---|---|
| [核实 Spring 当前授权服务器 API、版本兼容与原生能力](https://github.com/Oatelauser/jauth-hub/issues/2) | research | 无 |
| [逐项对照 GitHub 真实能力与候选 OAuth 2.1 / OIDC 清单](https://github.com/Oatelauser/jauth-hub/issues/3) | research | 无 |
| [评估公共库、独立认证中心与前后端分离的可复用边界](https://github.com/Oatelauser/jauth-hub/issues/4) | research | 无 |
| [确定统一认证基础设施的产品形态与接入契约](https://github.com/Oatelauser/jauth-hub/issues/5) | grilling | [核实 Spring 当前授权服务器 API、版本兼容与原生能力](https://github.com/Oatelauser/jauth-hub/issues/2)；[评估公共库、独立认证中心与前后端分离的可复用边界](https://github.com/Oatelauser/jauth-hub/issues/4) |
| [筛选首发功能与后续能力，明确标准和产品承诺](https://github.com/Oatelauser/jauth-hub/issues/6) | grilling | [核实 Spring 当前授权服务器 API、版本兼容与原生能力](https://github.com/Oatelauser/jauth-hub/issues/2)；[逐项对照 GitHub 真实能力与候选 OAuth 2.1 / OIDC 清单](https://github.com/Oatelauser/jauth-hub/issues/3)；[确定统一认证基础设施的产品形态与接入契约](https://github.com/Oatelauser/jauth-hub/issues/5) |
| [确定账号、第三方身份绑定与登录会话的安全规则](https://github.com/Oatelauser/jauth-hub/issues/7) | grilling | [确定统一认证基础设施的产品形态与接入契约](https://github.com/Oatelauser/jauth-hub/issues/5)；[筛选首发功能与后续能力，明确标准和产品承诺](https://github.com/Oatelauser/jauth-hub/issues/6) |
| [确定授权同意、令牌生命周期与撤销一致性](https://github.com/Oatelauser/jauth-hub/issues/8) | grilling | [筛选首发功能与后续能力，明确标准和产品承诺](https://github.com/Oatelauser/jauth-hub/issues/6)；[核实 Spring 当前授权服务器 API、版本兼容与原生能力](https://github.com/Oatelauser/jauth-hub/issues/2) |
| [确认前后端分离的核心页面、路由与完整交互](https://github.com/Oatelauser/jauth-hub/issues/9) | prototype | [筛选首发功能与后续能力，明确标准和产品承诺](https://github.com/Oatelauser/jauth-hub/issues/6)；[确定账号、第三方身份绑定与登录会话的安全规则](https://github.com/Oatelauser/jauth-hub/issues/7)；[确定授权同意、令牌生命周期与撤销一致性](https://github.com/Oatelauser/jauth-hub/issues/8) |
| [确定可发布的验收标准、部署责任与质量门禁](https://github.com/Oatelauser/jauth-hub/issues/10) | grilling | [确定统一认证基础设施的产品形态与接入契约](https://github.com/Oatelauser/jauth-hub/issues/5)；[确定授权同意、令牌生命周期与撤销一致性](https://github.com/Oatelauser/jauth-hub/issues/8)；[确认前后端分离的核心页面、路由与完整交互](https://github.com/Oatelauser/jauth-hub/issues/9) |
| [最后技术收口：公共库适配与实现细节](https://github.com/Oatelauser/jauth-hub/issues/11) | grilling | [核实 Spring 当前授权服务器 API、版本兼容与原生能力](https://github.com/Oatelauser/jauth-hub/issues/2)；[逐项对照 GitHub 真实能力与候选 OAuth 2.1 / OIDC 清单](https://github.com/Oatelauser/jauth-hub/issues/3)；[评估公共库、独立认证中心与前后端分离的可复用边界](https://github.com/Oatelauser/jauth-hub/issues/4)；[确定统一认证基础设施的产品形态与接入契约](https://github.com/Oatelauser/jauth-hub/issues/5)；[筛选首发功能与后续能力，明确标准和产品承诺](https://github.com/Oatelauser/jauth-hub/issues/6)；[确定账号、第三方身份绑定与登录会话的安全规则](https://github.com/Oatelauser/jauth-hub/issues/7)；[确定授权同意、令牌生命周期与撤销一致性](https://github.com/Oatelauser/jauth-hub/issues/8)；[确认前后端分离的核心页面、路由与完整交互](https://github.com/Oatelauser/jauth-hub/issues/9)；[确定可发布的验收标准、部署责任与质量门禁](https://github.com/Oatelauser/jauth-hub/issues/10) |
