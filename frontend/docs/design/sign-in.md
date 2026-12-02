# 登录入口

沿用审批通过的第三版登录页布局。桌面展示庭院图和内容面板，窄屏将空间留给标题、状态和按钮。[获批原型](https://github.com/Oatelauser/jauth-hub/issues/12#issuecomment-7317649092)

| 范围 | 约定 |
| --- | --- |
| 页面结构 | 站点名称、登录标题、服务状态、重新检查 |
| 主题 | 页面画布 `--color-canvas`，内容面板 `--color-surface`，操作按钮 `--color-action` |
| 组件 | `App.vue`、Element Plus 按钮 |
| 文案 | `auth.login.*` |
| 图片 | 将批准原型的装饰图作为本地 WebP 资源打包，窄屏隐藏 |
| 接口 | 同域 `GET /actuator/health/readiness`。`src/api/readiness.ts` 将 Actuator JSON 转成页面状态 |
| 状态 | 请求中提示正在检查。成功且状态为 `UP` 显示已就绪。Actuator 报告未就绪时提示重试。网络超时、HTTP 错误或响应格式异常时提示无法连接 |
| 验收 | 核对桌面和窄屏、键盘可操作、就绪与无法连接状态。真实账号登录由后续业务接入票验收 |