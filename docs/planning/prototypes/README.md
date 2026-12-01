# JAuth Hub 交互原型

下载或双击 [单文件审核版](jauth-ui-review.html)。默认显示普通用户林知夏的账号概览。右上角“预览身份”可载入登录、普通用户、开发者或管理员样本。样本数据可操作，切换样本会重置本轮改动。所有图片、图标和脚本均随文件提供，浏览器可以离线打开。

## 从任务开始走查

| 要完成的事 | 路径 | 可以核对的结果 |
|---|---|---|
| 收回一个应用的权限 | 账号概览 → 已授权应用 → 搜索“时序日历” → 查看详情 → 撤销 | 确认页显示影响范围。回到列表后，其他应用仍在。 |
| 检查一次登录授权 | 预览身份 → 登录 → 输入预填账号 → 按提示完成二次验证 → 调整可选权限 | 同意前可见应用与请求范围。结果页列出本次实际授予的权限。 |
| 修改一个业务网站的接入配置 | 预览身份 → 开发者 → 我的应用 → 选择应用 → 回调与权限 → 保存 → 接入配置 | 配置与所选应用关联，接入页反映修改。凭据单独管理。 |
| 处理账号删除 | 预览身份 → 管理员 → 管理概览 → 林小满的删除申请 | 核查关联应用并完成受控处理后，待办消失，可在审计中回看。 |
| 检查身份来源 | 管理概览 → 上游登录配置 | 可区分网页维护和部署只读来源，查看启用状态并进入对应配置。 |

桌面使用分组侧栏。手机点左上角菜单切换页面。已登录时可以用放大镜或 Ctrl+K（macOS 为 ⌘K）搜索当前身份有权访问的页面。浏览器的前进和后退可返回已访问页面。“预览与场景”里仍可切换开户、内网恢复、服务异常等样本。

## 界面预览

[桌面账号概览](review-account-desktop.png) · [手机账号概览](review-account-mobile.png) · [开发者工作台](review-developer-desktop.png) · [管理概览](review-admin-desktop.png) · [上游配置](review-providers-desktop.png) · [桌面登录](review-login-desktop.png) · [手机登录](review-login-mobile.png)

## 设计参考

- 用户可从已授权应用列表查看单个应用的权限，并对该应用撤销授权。详情与确认页将影响范围放在操作按钮附近。[GitHub 授权应用管理](https://docs.github.com/en/apps/oauth-apps/using-oauth-apps/reviewing-your-authorized-oauth-apps) · [Google 第三方连接管理](https://support.google.com/accounts/answer/13533235?hl=zh-Hans)
- 开发者先选择应用，再在应用内维护标识、回调、凭据与接入参数。用户同意页把开发者身份和请求范围列在一起。[Auth0 应用设置](https://auth0.com/docs/get-started/applications/application-settings) · [GitHub 应用授权](https://docs.github.com/en/apps/oauth-apps/using-oauth-apps/authorizing-oauth-apps)
- 桌面同时呈现导航和内容，小屏按当前任务展示，导航由菜单呼出。实现采用本地 HTML、CSS 与 JavaScript。[Primer 页面布局示例](https://github.com/primer/react/blob/b417a8fa564eafce70ee4633cbcb5a01d41d83fb/packages/react/src/PageLayout/PageLayout.examples.stories.tsx) · [Primer 导航可访问性](https://primer.style/product/components/nav-list/accessibility/)

## 验证与构建

Chromium 已验证选择性授权、单应用撤销、应用创建与配置保存、管理员待办与审计联动。390、1280、1440 像素的三类工作区概览均已检查，390 像素另查了 13 个子页面，未发现整页横向溢出。实测了菜单、键盘搜索、历史前进后退以及普通身份直接打开管理链接时的受限页面。手机通过视口模拟检查。

[源文件入口](auth-journeys.prototype.html) 引用本目录的样式、脚本与插图。在仓库根目录运行 `node docs/planning/prototypes/build-review.mjs` 可重新生成审核版。原型的账号、凭据、审计和服务状态都在浏览器内模拟。生产 Vue 前端、后端权限和真实第三方登录将在人工审核后实施及验收。[原型人工审核票](https://github.com/Oatelauser/jauth-hub/issues/12)
