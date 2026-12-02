const zh = {
  auth: {
    login: {
      title: '登录账号',
      description: '当前页面用于验证认证服务能否正常启动。账号登录将在下一阶段开放。',
      service: '认证服务',
      refresh: '重新检查',
      status: {
        checking: '正在检查服务状态…',
        ready: '认证服务已就绪',
        notReady: '服务暂未就绪，请稍后重试。',
        unreachable: '暂时无法连接认证服务，请稍后重试。',
      },
    },
  },
}

const en: typeof zh = {
  auth: {
    login: {
      title: 'Sign in',
      description: 'Use this page to check whether the authentication service is ready. Account sign-in will be available in the next stage.',
      service: 'Authentication service',
      refresh: 'Check again',
      status: {
        checking: 'Checking service status…',
        ready: 'Authentication service is ready',
        notReady: 'The service is not ready yet. Try again in a moment.',
        unreachable: 'Could not reach the authentication service. Try again in a moment.',
      },
    },
  },
}

export const loginMessages = { 'zh-CN': zh, 'en-US': en }
export const messages = loginMessages['zh-CN']