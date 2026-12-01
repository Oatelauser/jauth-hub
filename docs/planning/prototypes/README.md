# JAuth Hub 交互原型

下载或双击 [单文件审核版](jauth-ui-review.html)。默认显示普通用户林知夏的账号概览。点右上角头像里的“预览身份与场景”，或从页脚的同名入口，可载入登录、普通用户、开发者或管理员样本。样本数据可操作，切换样本会重置该身份的演示操作。已保存的登录提供方配置在同一页面内跨身份保留，重新加载文件会还原样本。所有图片、图标和脚本均随文件提供，浏览器可以离线打开。

## 从任务开始走查

| 要完成的事 | 路径 | 可以核对的结果 |
|---|---|---|
| 收回一个应用的权限 | 账号概览 → 已授权应用 → 搜索“时序日历” → 查看详情 → 撤销 | 确认页显示影响范围。回到列表后，其他应用仍在。 |
| 检查一次登录授权 | 预览身份 → 登录 → 输入预填账号 → 按提示完成二次验证 → 调整可选权限 | 同意前可见应用与请求范围。结果页列出本次实际授予的权限。 |
| 修改一个业务网站的接入配置 | 预览身份 → 开发者 → 我的应用 → 选择应用 → 回调与权限 → 保存 → 接入配置 | 配置与所选应用关联，接入页反映修改。凭据单独管理。 |
| 处理账号删除 | 预览身份 → 管理员 → 管理概览 → 林小满的删除申请 | 核查关联应用并完成受控处理后，待办消失，可在审计中回看。 |
| 添加 Google 登录 | 管理员 → 上游登录配置 → 添加登录方式 → Google → 使用示例参数 → 审核并保存 → 预览登录页 | 启用后出现 Google 按钮，点击可体验第三方验证、返回和本地二次验证。停用并保存后，登录页移除该入口。 |

桌面顶部可直接进入常用页面，当前工作区名称旁可切换工作区。手机点右上角菜单浏览当前工作区的全部页面。已登录时可以用放大镜或 Ctrl+K（macOS 为 ⌘K）搜索当前身份有权访问的页面。浏览器的前进和后退可返回已访问页面。“预览身份与场景”里可切换开户、内网恢复、服务异常等样本。

## 第三方登录如何接入

管理员在网页中配置 GitHub、Google 或受信任的 OIDC 提供方。登录页读取启用项的标识和显示名称。真实部署时，需要先在 Google Cloud 创建 Web OAuth 客户端，将页面提示的认证中心 HTTPS 回调地址精确登记到 Google。用户在登录页选择 Google 后，由认证后端发起跳转，Google 回调认证后端，认证中心继续完成本地绑定检查、首次开户策略及 MFA，然后恢复原业务请求。Client Secret 由认证后端保管。[Google 登录接入文档](https://developers.google.com/identity/openid-connect/openid-connect) · [Spring Security 登录回调](https://docs.spring.io/spring-security/reference/servlet/oauth2/login/advanced.html#oauth2login-advanced-redirection-endpoint)

审核版使用本地模拟的上游确认页复现往返。配置页面提供“使用示例参数”，无需输入真实凭据。

## 界面预览

[桌面账号概览](review-account-desktop.png) · [手机账号概览](review-account-mobile.png) · [开发者工作台](review-developer-desktop.png) · [管理概览](review-admin-desktop.png) · [上游配置](review-providers-desktop.png) · [桌面登录](review-login-desktop.png) · [手机登录](review-login-mobile.png)

## 设计参考

- 用户可从已授权应用列表查看单个应用的权限，并对该应用撤销授权。详情与确认页将影响范围放在操作按钮附近。[GitHub 授权应用管理](https://docs.github.com/en/apps/oauth-apps/using-oauth-apps/reviewing-your-authorized-oauth-apps) · [Google 第三方连接管理](https://support.google.com/accounts/answer/13533235?hl=zh-Hans)
- 开发者先选择应用，再在应用内维护标识、回调、凭据与接入参数。用户同意页把开发者身份和请求范围列在一起。[Auth0 应用设置](https://auth0.com/docs/get-started/applications/application-settings) · [GitHub 应用授权](https://docs.github.com/en/apps/oauth-apps/using-oauth-apps/authorizing-oauth-apps)
- Google Account 将安全、已连接应用和个人设置作为独立任务。本原型把用户自己的账号放在首页，将查看设备、管理登录方式和撤销应用放在对应对象旁。[Google Account](https://www.google.com/account/about/)
- Linear 的界面改版介绍了怎样减少导航和面板的视觉干扰。这里用顶栏替代旧的深色侧栏。管理工具按身份提供，演示控制收进头像菜单和页脚。[Linear 界面改版](https://linear.app/now/how-we-redesigned-the-linear-ui)
- 品牌图形、颜色和照片共用一套视觉语言。石拱庭院图是为本稿生成的装饰图，保存在项目内，登录表单在手机上单列显示。[Dropbox 品牌设计指引](https://brand.dropbox.com/)

## 验证与构建

Chromium 已验证新增 Google、预览登录、取消后保持匿名、完成本地 MFA 返回业务授权页，以及停用后登录入口消失。登录页截图展示已启用 Google 的样本。另已验证选择性授权、单应用撤销、应用创建与配置保存、管理员待办与审计联动。新版账号首页已在 320、390、768、1280 和 1440 像素视口复查，均无整页横向滚动。390 像素下实测了 Google 登录、二次验证、单应用撤销、修改回调地址和进入安全审计。上一轮验证了键盘搜索、历史前进后退以及普通身份直接打开管理链接时的受限页面。手机检查使用 Chromium 视口模拟。

[源文件入口](auth-journeys.prototype.html) 引用本目录的样式、脚本与插图。在仓库根目录运行 `node docs/planning/prototypes/build-review.mjs` 可重新生成审核版。原型的账号、凭据、审计和服务状态都在浏览器内模拟。生产 Vue 前端、后端权限和真实第三方登录将在人工审核后实施及验收。[原型人工审核票](https://github.com/Oatelauser/jauth-hub/issues/12)
