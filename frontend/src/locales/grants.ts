const zh = {
  applications: {
    title: '已授权应用',
    description: '查看哪些应用获得了你的授权，以及它们可以使用的权限。',
    loading: '正在读取已授权应用…',
    empty: '你还没有授权任何应用。授权后，应用会显示在这里。',
    permissions: '已授予权限',
    noPermissions: '没有已登记的权限。',
    clientId: '应用 ID',
    lastUsed: '最近使用',
    noUsage: '暂无使用记录',
    revoke: '撤销授权',
    revokeTitle: '撤销「{app}」的授权？',
    revokeImpact: '为此应用签发的令牌和待兑换授权码将失效。应用再次访问时，需要你重新授权。',
    revokeConfirm: '撤销此应用授权',
    revoking: '正在撤销…',
    revoked: '应用授权已撤销。',
    errors: {
      unauthorized: '请先登录，再查看已授权应用。',
      unreachable: '暂时无法读取已授权应用。请稍后重试。',
      unavailable: '暂时无法撤销授权。请稍后重试。',
      expired: '这项授权已变更。请选择当前列表中的应用重新操作。',
    },
  },
  sessions: {
    title: '登录会话',
    everywhere: '退出所有设备',
    confirmTitle: '退出所有设备？',
    impact: '这会结束你在 JAuth Hub 上的所有登录会话，并撤销你的令牌和待兑换授权码。重新登录后仍可使用已有应用授权。',
    signingOut: '正在退出所有设备…',
    signedOut: '已退出所有 JAuth Hub 设备，你的令牌和待兑换授权码已失效。应用授权记录可供下次登录使用。第三方应用的登录由各自应用管理。',
    errors: {
      unavailable: '暂时无法退出所有设备。请稍后重试。',
      expired: '这次退出请求已失效。请重新登录后重试。',
    },
  },
  cancel: '取消',
}

const en: typeof zh = {
  applications: {
    title: 'Authorized applications',
    description: 'Review which applications you authorized and the permissions they can use.',
    loading: 'Loading authorized applications…',
    empty: 'You have not authorized any applications. They will appear here after you grant access.',
    permissions: 'Granted permissions',
    noPermissions: 'No permissions are recorded.',
    clientId: 'Application ID',
    lastUsed: 'Last used',
    noUsage: 'No activity recorded',
    revoke: 'Revoke access',
    revokeTitle: 'Revoke access for “{app}”?',
    revokeImpact: 'Tokens and pending authorization codes issued for this application will become invalid. The application will need your consent to access your account again.',
    revokeConfirm: 'Revoke this application’s access',
    revoking: 'Revoking access…',
    revoked: 'Application access was revoked.',
    errors: {
      unauthorized: 'Sign in to view your authorized applications.',
      unreachable: 'Authorized applications are temporarily unavailable. Try again later.',
      unavailable: 'Access could not be revoked. Try again later.',
      expired: 'This application’s grant changed. Choose an application from the current list to try again.',
    },
  },
  sessions: {
    title: 'Sign-in sessions',
    everywhere: 'Sign out all devices',
    confirmTitle: 'Sign out all devices?',
    impact: 'This ends all your JAuth Hub sessions and revokes your tokens and pending authorization codes. Your application grants can be used again after signing in.',
    signingOut: 'Signing out all devices…',
    signedOut: 'You signed out of all JAuth Hub devices. Your tokens and pending authorization codes are invalid. Your grants can be used again after signing in. External applications manage their own sign-ins.',
    errors: {
      unavailable: 'All-device sign-out is temporarily unavailable. Try again later.',
      expired: 'This sign-out request expired. Sign in and try again.',
    },
  },
  cancel: 'Cancel',
}

export const grantsMessages = { 'zh-CN': zh, 'en-US': en }
