# JAuth Hub 的 Vue 组件选型与 Liquid Glass、Material 3 Expressive 支持情况

核验日期为 2026-12-14。本次核对了项目配置、上游源码、npm 元数据和发布包内容，并在隔离工程中验证 Rio 的类型和构建。尚未运行完整应用集成、读屏或真机测试。

## 选型结论

**优先在登录后原型中直接使用 Rio 的 Vue 组件。** 导航、按钮、开关和底部面板已有实现。项目的玻璃材质可用于导航和浮层，数据表格、权限清单和长表单保留高遮盖度底色。已有 Element Plus 页面可先保留，原型评审后再确定迁移范围。

**Vue 有可复用的第三方 Material 3 Expressive 实现。** Google 的 Web 开发文档和官方组件仓库未列出 Google 发布的 Vue 原生库。Rio 和 Loom 均面向 Vue 3。Vuetify 4 提供 MD3 预设及部分 Expressive 样式，适合作为备选。指定的 Liquid Glass Vue 则是源码示例，同名 npm 包缺少入口文件。

当前项目的 [package.json](../../frontend/package.json) 固定 Vue 3.5.46、Vite 8.4.1、`@vitejs/plugin-vue` 6.1.1、TypeScript 5.9.3 和 Element Plus 2.14.9，[tsconfig.json](../../frontend/tsconfig.json) 启用 `strict`。工作区的 `frontend/docs/design/liquid-glass.md` 要求正文对比度至少 4.5∶1，触屏主操作至少 44px。

## Vue 原生组件的接入证据

| 候选 | 可复用部分 | 需要验证的边界 |
| --- | --- | --- |
| [Rio 0.15.0 发布包](https://registry.npmjs.org/@rio-m3e/vue/-/vue-0.15.0.tgz) · [文档](https://legenlee.github.io/rio/) | Apache-2.0，Vue `^3.5.0`。压缩包包含 `LICENSE`、`NOTICE`、JS、样式和 `dist/index.d.ts`。可按名称导入导航轨、底部导航、搜索、按钮组、输入框、开关和弹层。 | README 提醒 1.0 之前次版本可能有破坏性变化。原型建议锁定版本。其样式使用 `rio` 级联层，项目未分层的全局规则可能覆盖组件。图标需单独配置，须检查中文字体、主题色、禁用状态与键盘焦点。 |
| [Loom 0.1.1 发布包](https://registry.npmjs.org/@southneuhof/loom-m3-vue/-/loom-m3-vue-0.1.1.tgz) · [元数据](https://registry.npmjs.org/@southneuhof%2floom-m3-vue/0.1.1) | Apache-2.0，Vue `^3.5.39`。`src/index.ts` 导出导航、搜索、按钮、输入、菜单和弹窗等 Vue 组件。 | 分发 TypeScript 和 Vue 源码，依赖 `@ui-sdk/core`、`@ui-sdk/vue` 的 beta 版本及 `tailwind-merge`。已核对发布物，尚未在当前构建链实测。 |

隔离工程使用 Node 25.0.0、npm 11.6.2、项目同版本的 Vue、Vite、Vue 插件、TS、`vue-tsc` 和 Node 类型，继承项目的 `strict` 配置。只启用 Vite Vue 插件。用 `createRio()` 注册主题，在同一 SFC 引用 `RioNavigationRail`、`RioNavigationBar`、`RioSwitch`、`RioButton` 和 `RioBottomSheet`，开关和底部面板绑定布尔状态。

- `npm install --ignore-scripts --no-audit --no-fund` 安装隔离工程依赖，固定 `@rio-m3e/vue@0.15.0`。
- `vue-tsc --noEmit` 通过。`vite build` 转换 179 个模块，生成 JS 227.56 kB、CSS 42.25 kB，gzip 后分别为 72.70 kB、6.38 kB。数值包含 Vue 和示例入口，不能用于估算业务包增量。
- 上述检查仅证明可导入、可编译。导航高亮、焦点恢复、动画降级、图标显示和登录页样式隔离仍需浏览器验证。

## 玻璃材质的使用范围

[Liquid Glass Widgets](https://github.com/David1024Smith/liquid_glass_widgets#grouped-widgets-recommended-for-multiple-glass-elements) 的 Flutter 组件将连续控件分组共享材质。Vue 可让导航容器承担整层模糊，列表行仅处理选中和焦点状态。[LiquidGlass UI](https://idhdi.github.io/LiquidGlass-UI/#) 的[基础样式](https://idhdi.github.io/LiquidGlass-UI/glass.css)使用透光描边、内侧高光和阴影。可将这些效果限制在外壳与浮层，避免背景动画干扰权限识别。

## Liquid Glass Vue 能直接接入吗

### 仓库与同名发布包

| 核对项 | 一手证据与影响 |
| --- | --- |
| 指定仓库 | [README](https://github.com/mianbeishiwole/Liquid-Glass-Vue/blob/ec75b19ea710fb6883901d34b195f071d1cec72f/README.md) 使用本地相对路径 `./liquid-glass.js`。仓库 [package.json](https://github.com/mianbeishiwole/Liquid-Glass-Vue/blob/ec75b19ea710fb6883901d34b195f071d1cec72f/package.json) 为 `0.1.0`、`private: true`，只有 `dev`、`build`、`preview`，未声明库入口或类型。运行时只列 `vue: ^3.4.0`，开发环境为 Vite `^5.4.0` 和 Vue 插件 `^5.0.0`。 |
| npm 同名包 | [注册表记录](https://registry.npmjs.org/liquid-glass-vue) 显示 `latest` 为 `0.0.1`，发布于 2025-06-13，早于[指定仓库](https://api.github.com/repos/mianbeishiwole/Liquid-Glass-Vue)的创建日期 2026-06-16。元数据缺少仓库链接，`exports`、`main`、`module` 指向 `./src/index.ts`。[发布压缩包](https://registry.npmjs.org/liquid-glass-vue/-/liquid-glass-vue-0.0.1.tgz)中只有 `package/package.json` 和 `package/README.md`。 |
| 维护及测试 | 截至查询时，[主分支 4 次提交](https://github.com/mianbeishiwole/Liquid-Glass-Vue/commits/ec75b19ea710fb6883901d34b195f071d1cec72f/)均在 2026-06-16。[文件树](https://api.github.com/repos/mianbeishiwole/Liquid-Glass-Vue/git/trees/ec75b19ea710fb6883901d34b195f071d1cec72f?recursive=1)中仅见部署工作流，未见测试文件、类型声明或测试配置。当前 Vue 版本满足上游声明，Vite 8 和严格 TS 下的源码接入仍需实测。 |
| 许可 | 仓库 README 标注 MIT，文件树未见独立 `LICENSE`，仓库 `package.json` 未声明许可证。同名包的许可不能证明指定仓库的授权范围。如需分发上游源码，建议先向作者确认版权声明和完整许可文本，按 [MIT 条款](https://opensource.org/license/mit)保留通知。 |

本次用以下命令核对了发布包文件清单，未解压到工作区。

```powershell
curl.exe -fsSL https://registry.npmjs.org/liquid-glass-vue/-/liquid-glass-vue-0.0.1.tgz | tar -tzf -
```

### 组件、API 和交互质量

README 宣称有 30 多个组件。[实际入口](https://github.com/mianbeishiwole/Liquid-Glass-Vue/blob/ec75b19ea710fb6883901d34b195f071d1cec72f/src/liquid-glass.js) 导出 27 个 Vue 单文件组件，包括 3 个容器、8 个交互控件、6 个输入控件、4 个浮层、5 个导航组件和共享的 `GlassLayer`。另有 `useGlassSettings`、`provideGlassLayer` 和 `defaultSettings` 三个 JS 导出。没有数据表格、树、分页器或成套表单校验组件。

- [GlassLayer](https://github.com/mianbeishiwole/Liquid-Glass-Vue/blob/ec75b19ea710fb6883901d34b195f071d1cec72f/src/components/shared/GlassLayer.vue) 接收 `settings`，[useGlass.js](https://github.com/mianbeishiwole/Liquid-Glass-Vue/blob/ec75b19ea710fb6883901d34b195f071d1cec72f/src/composables/useGlass.js) 通过 Vue 依赖注入和 CSS 变量组织模糊度、底色、饱和度和高光。建议把需要的参数映射到工作区的 `frontend/src/styles/liquid-glass.css`。直接全局加载上游 [glass.css](https://github.com/mianbeishiwole/Liquid-Glass-Vue/blob/ec75b19ea710fb6883901d34b195f071d1cec72f/src/styles/glass.css) 会重置 `*` 和 `body`，其中未见减少动效、高对比度或不支持 `backdrop-filter` 时的降级处理。
- [GlassDialog](https://github.com/mianbeishiwole/Liquid-Glass-Vue/blob/ec75b19ea710fb6883901d34b195f071d1cec72f/src/components/overlays/GlassDialog.vue) 通过 `v-model` 开关，提供 `title`、默认内容和 `actions` 插槽。`persistent` 控制点遮罩能否关闭。组件有 `role="dialog"`，但未处理初始焦点、Tab 焦点范围、Esc、焦点归还和 `aria-modal`。参见 [WAI-ARIA 模态对话框模式](https://www.w3.org/WAI/ARIA/apg/patterns/dialog-modal/)。项目的 [PortalActionDialog.vue](../../frontend/src/pages/PortalActionDialog.vue) 已调用原生 `showModal()` 并管理焦点，替换时容易丢失现有行为。
- [GlassPasswordField](https://github.com/mianbeishiwole/Liquid-Glass-Vue/blob/ec75b19ea710fb6883901d34b195f071d1cec72f/src/components/input/GlassPasswordField.vue) 支持 `v-model`，但未将 `id`、`name`、`autocomplete` 等透传到内层 `input`。按 [Vue 透传规则](https://vuejs.org/guide/components/attrs.html)，这些属性默认落到外层 `div`。显隐按钮也缺少可访问名称。登录和改密页应保留正确的标签关联与浏览器自动填充语义。
- [GlassSwitch](https://github.com/mianbeishiwole/Liquid-Glass-Vue/blob/ec75b19ea710fb6883901d34b195f071d1cec72f/src/components/interactive/GlassSwitch.vue) 有 `role="switch"` 和 `aria-checked`，但 `disabled` 只改变透明度与指针事件。原生按钮未绑定 `disabled`，点击处理也未检查禁用状态，键盘仍可能触发切换。应对禁用状态、可见焦点和表单内按键提交做回归测试。

## Material 3 Expressive 的 Vue 选择

[Google Material Web 开发文档](https://m3.material.io/develop/web) 指向跨框架的 Web Components。官方 [@material/web 2.5.0](https://registry.npmjs.org/@material%2fweb/2.5.0) 使用 Apache-2.0，依赖 Lit、`@lit/context` 和 `tslib`。[版本记录](https://github.com/material-components/material-web/releases/tag/v2.5.0) 将 Expressive 按钮、拆分按钮、菜单和系统样式等列在 Labs。[该版本 README](https://github.com/material-components/material-web/blob/v2.5.0/README.md) 仍提示项目处于等待新维护者的维护模式。Vue 可按[官方自定义元素接入说明](https://vuejs.org/guide/extras/web-components.html)使用它，需处理模板编译识别、属性和事件绑定、类型声明等适配。对本项目而言，更适合验证单个控件。

| 候选 | 对项目的价值 | 限制和接入成本 |
| --- | --- | --- |
| **Vuetify** [4.4.0](https://registry.npmjs.org/vuetify/4.4.0)，MIT | 有 [MD3 blueprint](https://vuetifyjs.com/en/features/blueprints/)、[服务端数据表](https://vuetifyjs.com/en/components/data-tables/server-side-tables/)和 [OTP 输入浏览器测试](https://github.com/vuetifyjs/vuetify/blob/v4.4.0/packages/vuetify/src/components/VOtpInput/__tests__/VOtpInput.spec.browser.tsx)。项目 Vue、TS 和 Vite 版本符合该包及 [vite-plugin-vuetify 2.1.3](https://registry.npmjs.org/vite-plugin-vuetify/2.1.3) 声明的范围。 | [Expressive 按钮及图标按钮尺寸](https://vuetifyjs.com/en/features/md3-button-sizes/)从 4.3 起可用，需要配置 Sass。仅开启 MD3 预设不能证明全套 Expressive 覆盖。最小两档 32px、40px 用于触屏主操作时要额外保证点击区域。 |
| **Quasar** [2.36.0](https://registry.npmjs.org/quasar/2.36.0)，MIT | [QTable](https://quasar.dev/vue-components/table/)支持服务端请求及窄屏网格视图，[QTree](https://quasar.dev/vue-components/tree/)有键盘导航。项目版本符合 [@quasar/vite-plugin 2.0.2](https://registry.npmjs.org/@quasar%2fvite-plugin/2.0.2) 的 Vue、Vite 和插件要求。 | 适合优先处理桌面与移动布局的管理端。所查文档中未找到完整 Expressive 预设，品牌、形状和动效仍需定制。 |
| **PrimeVue** | [DataTable](https://primevue.org/datatable/) 提供筛选、选择和键盘操作。[Material 预设文档](https://primevue.org/theming/styled/)标明遵循 MD2。 | [4.5.5 许可](https://cdn.jsdelivr.net/npm/primevue@4.5.5/LICENSE.md)为 MIT，[5.0.6 许可](https://cdn.jsdelivr.net/npm/primevue@5.0.6/LICENSE.md)已改为社区或商业许可，要求有效许可密钥。允许第三方基于再分发软件进行开发时涉及 OEM 条款。公开脚手架应先确认[许可范围](https://primeui.dev/licenses)，不建议作为默认依赖。 |

## 对 OAuth 管理端的建议

1. **按场景复用。** 新原型直接使用 Rio 的导航和操作控件。以现有 [Element Plus 按钮与输入框](../../frontend/src/pages/AdminCatalogForm.vue)作为表单回归基线，重点检查两套样式共存时的影响。只有多个页面存在一致的业务行为时再提取公共组件。
2. **评估新组件库时，用实际流程比较。** [审计页](../../frontend/src/pages/AdminAuditView.vue)依赖 `nextCursor` 加载后续记录，加载完成会把焦点移到首条新增记录。服务端表格若预设按页码跳转和总条数，需改用受控的“加载更多”，避免在接口不支持时显示跳页。再用应用编辑表单和撤销确认弹窗验证长地址、错误关联、重复提交保护与关闭后焦点归还。
3. **分开验证构建和可用性。** 候选方案在项目中接入后再运行 `npm run typecheck` 与 `npm run build`。覆盖桌面键鼠、纯键盘、窄屏触控、减少动效与透明度、模糊失效、长文本和空数据。
