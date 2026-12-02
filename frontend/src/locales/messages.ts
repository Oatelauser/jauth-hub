const zh = {
  auth: {
    login: {
      title: '登录账号',
      description: '使用你的 JAuth Hub 账号登录。',
      username: '账号',
      password: '密码',
      submit: '登录',
      signingIn: '正在登录…',
      retry: '重新检查',
      loading: '正在准备登录…',
      invalid: '账号或密码有误，请重试。',
      expired: '登录请求已过期。请回到发起登录的应用重新开始。',
      signedIn: '你已登录。可以回到之前的应用。',
      failed: '暂时无法连接认证服务，请稍后重试。',
      notReady: '认证服务暂未就绪，请稍后重试。',
    },
    consent: {
      title: '授权应用访问',
      requestSuffix: '请求使用以下权限。',
      permissionList: '本次请求的权限',
      required: '登录所需',
      previouslyGranted: '此前已授权',
      newPermission: '新增权限',
      selectionNote: '可取消选中的可选权限。你的选择适用于这次授权。',
      approve: '允许访问',
      deny: '拒绝授权',
      sending: '正在处理…',
      loading: '正在读取授权请求…',
      retry: '重新检查',
      errors: {
        expired: '这次授权请求已失效。请回到应用重新发起登录。',
        unauthorized: '登录状态已失效。请回到应用重新登录。',
        unreachable: '暂时无法读取授权请求，请稍后重试。',
        empty: '这次请求没有可授予的权限。请回到应用重新开始。',
      },
    },
  },
}

const en: typeof zh = {
  auth: {
    login: {
      title: 'Sign in',
      description: 'Sign in with your JAuth Hub account.',
      username: 'Username',
      password: 'Password',
      submit: 'Sign in',
      signingIn: 'Signing in…',
      retry: 'Check again',
      loading: 'Preparing sign-in…',
      invalid: 'The username or password is incorrect. Try again.',
      expired: 'This sign-in request expired. Return to the app and start again.',
      signedIn: 'You are signed in. You can return to the previous app.',
      failed: 'Could not reach the authentication service. Try again in a moment.',
      notReady: 'The authentication service is still starting. Try again in a moment.',
    },
    consent: {
      title: 'Authorize app access',
      requestSuffix: 'requests the permissions below.',
      permissionList: 'Requested permissions',
      required: 'Needed to sign in',
      previouslyGranted: 'Previously allowed',
      newPermission: 'New permission',
      selectionNote: 'You can clear optional permissions. Your choices apply to this authorization.',
      approve: 'Allow access',
      deny: 'Deny access',
      sending: 'Processing…',
      loading: 'Loading the authorization request…',
      retry: 'Check again',
      errors: {
        expired: 'This authorization request expired. Return to the app and start again.',
        unauthorized: 'Your sign-in expired. Return to the app and sign in again.',
        unreachable: 'Could not load the authorization request. Try again in a moment.',
        empty: 'This request has no available permissions. Return to the app and start again.',
      },
    },
  },
}

export const loginMessages = { 'zh-CN': zh, 'en-US': en }
export const messages = loginMessages['zh-CN']
