/* 交互原型使用固定的演示输入，所有账号状态只存在当前页面内存中。 */
window.reviewAccount = (() => {
  const atriumArt = "review-atrium.webp";
  'use strict';

  const loginPassword = 'Demo-only-01';
  const resetPassword = 'Demo-only-02';
  const totpCode = '240681';
  const samplePin = 'DEMO-RESET';
  const identity = {
    member: 'demo.user@example.invalid', developer: 'demo.dev@example.invalid',
    admin: 'demo.admin@example.invalid'
  };
  const catalog = {
    workspace: {icon: 'layers-3', name: '云帆工作台', owner: '云帆协作团队', mark: '帆', style: 'sail', summary: '团队协作与项目进度', callback: 'workspace.example.invalid', since: 42, last: 12},
    calendar: {icon: 'calendar-days', name: '时序日历', owner: '时序产品组', mark: '时', style: 'time', summary: '个人日历与会议安排', callback: 'calendar.example.invalid', since: 21, last: 84},
    notes: {icon: 'book-open', name: '青笺笔记', owner: '青笺工作室', mark: '笺', style: 'note', summary: '笔记和团队知识库', callback: 'notes.example.invalid', since: 8, last: 1430}
  };
  const scopeLabels = {openid: ['识别你的身份', '使用独立用户标识确认这是你的账号。'],
    profile: ['读取基本资料', '向应用提供你的显示名称和头像。'],
    email: ['读取联系邮箱', '向应用提供你的邮箱和验证状态。']};
  const minute = 60000;
  const day = 1440 * minute;
  const since = duration => Date.now() - duration;
  const shortDate = stamp => new Intl.DateTimeFormat('zh-CN',{month:'short',day:'numeric'}).format(stamp);
  const time = stamp => new Intl.DateTimeFormat('zh-CN',{hour:'2-digit',minute:'2-digit',hourCycle:'h23'}).format(stamp);
  function eventTime(stamp) {
    const today = new Date();
    const value = new Date(stamp);
    const date = today.toDateString() === value.toDateString() ? '今天' :
      new Date(Date.now() - day).toDateString() === value.toDateString() ? '昨天' : shortDate(stamp);
    return date + ' ' + time(stamp);
  }
  const glyph = (name, size = 18) => window.suiteIcon?.(name, size) || '';
  const heading = (label, desc) => `<header class="acct-heading"><h1>${esc(label)}</h1><p>${esc(desc)}</p></header>`;
  const mark = (app, small = false) => `<span aria-hidden="true" class="acct-mark acct-mark-${app.style}${small?' acct-mark-sm':''}">${glyph(app.icon,small ? 20 : 27) || esc(app.mark)}</span>`;
  const jump = (label, page, className = 'acct-text-link') => `<button type="button" class="${className}" data-action="NAV" data-area="account" data-page="${page}">${esc(label)}${glyph('chevron-right',15)}</button>`;
  const people = () => '林知夏';
  let profiles = new Map();
  let lastRoute = '';
  let transient = {};
  let resetRequest = null;
  let upstreamAttempt = null;
  const providerLabels = new Map();
  let nextRequest = 1;

  function profile(actor = state.actor) {
    if (!profiles.has(actor)) {
      const freshAccount = state.createdAccounts > 0;
      profiles.set(actor, {
        password: loginPassword, generation: 0, codes: new Set(freshAccount ? [] : ['DEMO-R0-A']),
        deletePending: false, birth: Date.now(), freshAccount,
        grants: freshAccount ? {} : {calendar: ['openid','email'], notes: ['openid','profile']},
        usedAt: {}, grantedAt: {}, activity: freshAccount ? [] : [
          {kind:'monitor', text:'新设备登录', detail:'Chrome · Windows', at:since(12*minute)},
          {kind:'apps', text:'同意时序日历访问邮箱', detail:'已授权应用', at:since(84*minute)},
          {kind:'key', text:'启用验证器', detail:'账号安全', at:since(4*day)}
        ], lastSecurity: null
      });
    }
    return profiles.get(actor);
  }

  function reset() {
    profiles = new Map();
    resetRequest = null;
    upstreamAttempt = null;
    nextRequest = 1;
    lastRoute = '';
    transient = {};
  }

  function observe(s) {
    if (s.area !== 'auth' || s.page !== 'upstream') upstreamAttempt = null;
    const p = profile(s.actor);
    if (s.createdAccounts > 0 && !p.freshAccount) {
      profiles.delete(s.actor);
      profile(s.actor);
    }
    const owner = profile(s.actor);
    const previous = owner.lastSecurity;
    if (previous && previous.phase !== 'authenticated' && s.phase === 'authenticated') addActivity('monitor','登录账号','当前浏览器');
    if (previous && previous.mfa !== s.mfaEnrolled) addActivity('key', s.mfaEnrolled ? '启用验证器' : '重置验证器','账号安全');
    if (previous && previous.primary.length && !s.consent.length) {
      delete owner.grantedAt.workspace;
      addActivity('apps','撤销云帆工作台授权','已授权应用');
    }
    if (previous && !previous.primary.length && s.consent.length) owner.grantedAt.workspace = Date.now();
    if (previous && s.accessCount > previous.accessCount && s.result === 'authorized') {
      owner.usedAt.workspace = Date.now();
      addActivity('apps','同意云帆工作台请求的权限','已授权应用');
    }
    if (previous && previous.bindings !== s.bindings.join(',')) addActivity('link','更新第三方登录绑定','登录方式');
    owner.lastSecurity = {phase:s.phase,mfa:s.mfaEnrolled,primary:[...s.consent],accessCount:s.accessCount,bindings:s.bindings.join(',')};
    const route = [s.actor, s.area, s.page].join('/');
    if (lastRoute !== route) {
      transient = {};
      lastRoute = route;
    }
  }
  function addActivity(kind, text, detail) {
    const rows = profile().activity;
    rows.unshift({kind,text,detail,at:Date.now()});
    if (rows.length > 20) rows.length = 20;
  }
  function grants() {
    const records = {...profile().grants};
    if (state.consent.length) records.workspace = [...state.consent];
    return Object.keys(catalog).filter(key => records[key]?.length).map(id => ({
      id, ...catalog[id], scopes: records[id], lastUsed: profile().usedAt[id] || profile().birth - catalog[id].last * minute,
      granted: profile().grantedAt[id] || profile().birth - catalog[id].since * day
    }));
  }

  const action = (key, label, primary = false) =>
    `<button type="button" data-account-action="${key}"${primary ? ' class="primary"' : ''}>${esc(label)}</button>`;
  const submit = label => `<button type="submit" class="primary">${esc(label)}</button>`;
  const field = (name, label, value = '', type = 'text', hint = '') =>
    `<div class="field"><label for="account-${name}">${esc(label)}</label>
       <input id="account-${name}" name="${name}" type="${type}" value="${esc(value)}"
        autocomplete="off" autocapitalize="none" spellcheck="false" maxlength="100"
        ${hint ? `aria-describedby="hint-${name}"` : ''} required>
       ${hint ? `<small id="hint-${name}">${esc(hint)}</small>` : ''}</div>`;
  const form = (name, content) =>
    `<form method="dialog" autocomplete="off" data-account-form="${name}">${content}
       <div role="alert" class="account-error" data-account-error></div></form>`;
  const card = (name, description, content) =>
    `<div class="card auth-card acct-form-card">${heading(name,description)}${content}</div>`;
  const row = (name, detail, control) =>
    `<div class="row"><div><strong>${esc(name)}</strong><small>${esc(detail)}</small></div>${control}</div>`;
  const sampleId = () => identity[state.actor] || identity.member;

  function showNotice(message) {
    state.notice = message;
    render();
  }

  function go(pageName, area, message = '') {
    if (message) state.notice = message;
    dispatch({type: 'NAV', area, page: pageName});
  }

  function invalidateAccess(message) {
    Object.assign(state, {
      phase: 'anonymous', sessionCount: 0, accessCount: 0, refreshCount: 0, codeCount: 0,
      authRequest: false, reauth: false, intent: null, dialog: null, secretVisible: false
    });
    go('login', 'auth', message);
  }

  function loginPage() {
    const remember = state.actor === 'admin' ? '' :
      `<label class="check"><input type="checkbox" name="remember" ${state.remember ? 'checked' : ''}>保持登录</label>`;
    return `<article class="acct-auth acct-login"><div class="acct-login-photo" aria-hidden="true"><img src="${atriumArt}" alt=""></div>
      <div class="acct-login-form"><header><h1>登录账号</h1><p>${state.authRequest ? '继续前往云帆工作台。' : '访问你的 JAuth Hub 账号。'}</p></header>` +
      form('login', field('login', '账号', sampleId()) +
        field('password', '密码', profile().password, 'password') +
        `<div class="acct-login-options">${remember}${button('忘记密码？', 'FORGOT')}</div>` + submit('登录')) +
      providerButtons() + `
       ${state.localSignup ? '<p class="acct-signup">还没有本系统账号？' + navButton('注册账号', 'register', 'auth') + '</p>' : ''}
       <small class="acct-preview-note">预览环境，请使用预填的示例账号和密码。</small></div></article>`;
  }

  const bindingKey = source => source.kind === 'OIDC' ? source.id : source.kind;
  function loginSources() {
    const sources = window.reviewAdmin?.loginProviders?.() || [];
    for (const source of sources) providerLabels.set(bindingKey(source), source.name);
    return sources;
  }

  function providerButtons() {
    const sources = loginSources();
    if (!sources.length) return '';
    const buttons = sources.map(source =>
      `<button type="button" data-account-action="start-upstream" data-account-id="${esc(source.id)}">${socialMark(source.kind)}<span>${esc(source.name)}</span></button>`).join('');
    return `<div class="acct-or"><span>其他登录方式</span></div><div class="acct-providers">${buttons}</div>`;
  }

  function upstreamPage() {
    const source = loginSources().find(item => item.id === upstreamAttempt);
    if (!source) return card('登录请求已失效','请返回登录页，选择当前可用的方式。',action('cancel-upstream','返回登录'));
    return `<article class="acct-auth acct-upstream"><p class="acct-preview-label">第三方登录预览</p>
      <header><h1 tabindex="-1">使用 ${esc(source.name)} 登录</h1><p>正式接入时将在 ${esc(source.name)} 完成身份确认，再返回本系统。</p></header>
      <div class="acct-requester"><span class="acct-avatar-sm">${glyph('circle-user-round',18)}</span><span>${esc(people())}<small>演示账号</small></span></div>
      <div class="acct-upstream-actions">${action('finish-upstream','使用演示账号继续',true)}${action('cancel-upstream','取消并返回')}</div></article>`;
  }

  function socialMark(kind) {
    if (kind === 'OIDC') return glyph('network',16);
    if (kind === 'GitHub') return `<span class="acct-github" aria-hidden="true">${glyph('github',18) || 'G'}</span>`;
    return `<span aria-hidden="true" class="acct-social acct-social-${kind==='Google'?'g':'a'}">${kind==='Google'?'G':'A'}</span>`;
  }

  function consentPage() {
    const isReady = state.authRequest && AuthModel.known(state);
    if (!isReady) return card('授权请求已失效', '重新发起请求后，才能向应用授予访问权限。',button('重新发起请求','NEW_AUTH',{},true));
    const scopes = ['openid','profile','email'].map(scope => {
      const [label, description] = scopeLabels[scope];
      const fixed = scope === 'openid';
      return `<label class="acct-scope"><input type="checkbox" data-scope="${scope}" ${state.selectedScopes.includes(scope)?'checked':''} ${fixed?'disabled':''}>
        <span><strong>${label}</strong><small>${description}</small></span><em>${state.consent.includes(scope)?'已同意':fixed?'必需':'新增'}</em></label>`;
    }).join('');
    return `<article class="acct-auth acct-consent">${mark(catalog.workspace)}
      <header><h1>授权云帆工作台</h1><p>${catalog.workspace.owner}开发的应用请求访问你的账号。</p></header>
      <div class="acct-requester"><span class="acct-avatar-sm">${esc(people().slice(-1))}</span><span>${esc(people())}<small>${esc(sampleId())}</small></span></div>
      <h2>请求的权限</h2>${scopes}
      <div class="acct-consent-target">${glyph('link',15)}<span>授权后返回 <strong>${catalog.workspace.callback}</strong></span></div>
      <div class="acct-consent-actions">${button('拒绝','DENY')}${button('同意所选权限','AUTHORIZE',{},true)}</div></article>`;
  }

  function resultPage() {
    if (state.result === 'authorized') {
      return card('已授权云帆工作台','应用可使用本次获准的权限。',
        note(state.issuedScopes.map(scope => esc(scopeLabels[scope]?.[0] || scope)).join('、')) +
        '<div class="button-row">'+navButton('查看已授权应用','applications','account') + button('重新发起授权','NEW_AUTH')+'</div>');
    }
    return card(state.result === 'denied' ? '已拒绝授权' : '尚无授权结果',
      state.result === 'denied' ? '本次未向云帆工作台授予访问权限。' : '先从接入应用发起授权请求。',
      button('重新发起授权','NEW_AUTH',{},true));
  }

  function registrationPage(external) {
    const enabled = external ? state.externalSignup : state.localSignup;
    const label = external ? '在本系统创建账号' : '注册账号';
    const back = navButton('返回登录', 'login', 'auth');
    if (!enabled) return card(label, '当前部署已关闭此类开户。',
      note('如已有账号，请使用已绑定的登录方式；如需开户，请联系部署管理员。') + back);
    if (external && !state.externalPending) return card(label, '先使用外部账号登录，再确认开户。', back);
    const upstream = external ? note(`已确认来自 ${esc(state.providerDisplayName || state.provider)} 的演示身份。创建后，账号与权限由本系统独立管理。`) : '';
    const fields = (external ? '' : field('name', '用户名', 'demo.new') + field('pass', '设置演示密码', loginPassword, 'password')) +
      (state.mailPolicy === 'required' ? field('email', '联系邮箱', 'demo.new@example.invalid', 'email', '本页只接受预填的演示邮箱。') : '');
    return card(label, state.mailPolicy === 'none' ? '此部署允许无邮箱账号。' : '联系邮箱须完成验证。',
      upstream + form('signup', fields + submit(external ? '确认创建独立账号' : '创建账号')) +
      `<div class="button-row">${external && state.mailPolicy === 'required' && !state.emailVerified ?
        button('体验可信上游已验证邮箱', 'TRUST_EMAIL') : ''}${back}</div>`);
  }

  function verifyPage() {
    return card('验证联系邮箱', '打开演示邮箱中收到的验证消息，完成本地开户。',
      form('verify', field('code', '邮箱验证码', '', 'text', '本次演示使用 MAIL-DEMO。') +
        submit('验证邮箱')) + action('resend', '重新发送验证说明'));
  }

  function mfaPage() {
    if (state.phase !== 'pending' || !state.mfaEnrolled) return card('二次验证', '当前没有待验证的登录请求。', navButton('返回登录', 'login', 'auth'));
    const recoveryMode = Boolean(transient.useBackup);
    const hint = recoveryMode ? (profile().generation === 0 ? '初始样本可用 DEMO-R0-A 验证一次。' : '使用你在生成时看到并保存的演示恢复码。') :
      '本次演示动态码为 ' + totpCode + '。';
    return card('验证你的身份', recoveryMode ? '输入一枚尚未使用的恢复码。' : '输入验证器显示的六位动态码。',
      form('mfa', field('mfa', recoveryMode ? '一次性恢复码' : '验证器动态码', '', 'text', hint) + submit('继续')) +
      `<div class="button-row">${action('change-factor', recoveryMode ? '使用验证器' : '使用恢复码')}
         ${action('factor-help', '无法使用这两种方式')}</div>` +
      (transient.factorHelp ? note('联系管理员核验身份并发起受控 MFA 重置。密码找回会保留当前验证器要求。') : ''));
  }

  function totpPage() {
    if (!AuthModel.known(state) && state.phase !== 'pending') return null;
    if (state.mfaEnrolled && !transient.replace) return card('验证器设置', '你的账号已启用二次验证。',
      row('验证器动态码', '当前验证器正在使用', action('start-replace', '更换验证器')) +
      row('一次性恢复码', '每枚仅限使用一次', navButton('管理恢复码', 'recovery', 'account')));
    const pending = state.mfaEnrolled;
    return card(pending ? '更换验证器' : '启用验证器', '使用演示设置标识登记设备，再输入动态码确认。',
      note('设置标识：DEMO-DEVICE。此标识只供体验，无法配置真实验证器。') +
      (pending ? note('更换将使旧恢复码、全部本地会话、令牌和未兑换授权码失效。新验证器确认前，原验证器继续可用。') : '') +
      form('enroll', (pending ? field('old-factor', '验证当前身份', '', 'text', '输入现有验证器的演示码 ' + totpCode + '。') : '') +
        field('new-factor', '新验证器动态码', '', 'text', '新设备演示码为 760231。') +
        submit(pending ? '确认更换并重新登录' : '验证并启用')));
  }

  function recoveryPage() {
    if (!AuthModel.known(state)) return null;
    if (!state.mfaEnrolled) return card('一次性恢复码', '先设置验证器，再生成恢复码。', navButton('设置验证器', 'totp', 'account'));
    if (transient.visibleCodes) return card('保存一次性恢复码', '每枚可代替一次动态码。关闭此页后，无法再次显示这一组。',
      `<ul class="secret-demo">${transient.visibleCodes.map(code => `<li><code>${esc(code)}</code></li>`).join('')}</ul>` +
      action('hide-codes', '已保存，关闭展示', true));
    if (transient.confirmCodes) return card('生成新的恢复码', '原恢复码将在生成时全部失效。',
      form('generate', field('factor', '验证器动态码', '', 'text', '本次演示使用 ' + totpCode + '。') + submit('验证并生成')) +
      action('cancel-codes', '取消'));
    return card('一次性恢复码', '验证器不可用时，可以使用一枚未消费的恢复码登录。',
      row('可用数量', profile().codes.size + ' 枚。旧码只显示数量。', action('start-codes', '生成新的一组')) +
      navButton('返回安全设置', 'security', 'account'));
  }

  function forgotPage() {
    const offline = state.mailPolicy === 'none';
    const back = navButton('返回登录', 'login', 'auth');
    if (transient.requested) {
      const actions = offline ? navButton('我已收到重置凭据', 'reset', 'auth') : action('mail-link', '打开演示邮箱中的重置链接', true);
      return card(offline ? '已提交恢复申请' : '请查看恢复说明', offline ?
        '请按部署方公布的方式联系管理员并核验身份。管理员核验通过后，将通过受控渠道交付一次性凭据。' :
        '若账号符合条件，你将收到一次性重置说明。演示不会发送邮件。',
        `<div class="button-row">${actions}${back}</div>`);
    }
    return card('找回密码', offline ? '当前为无邮件部署。提交申请后由管理员核验你的身份。' : '输入账号，我们将提供恢复说明。',
      form('forgot', field('login', '账号', sampleId(), 'text', '请使用当前演示账号。') +
        submit(offline ? '提交恢复申请' : '发送恢复说明')) +
      `<div class="button-row">${offline ? navButton('我已收到重置凭据', 'reset', 'auth') : ''}${back}</div>`);
  }

  function resetPage() {
    const direct = resetRequest && resetRequest.receiver === state.actor && resetRequest.delivered && !resetRequest.used && !resetRequest.expired;
    return card('重置密码', '重置成功后，须使用新密码和既有二次验证重新登录。',
      form('reset', field('pin', '一次性重置凭据', direct ? samplePin + '-' + resetRequest.number : '', 'text',
        direct ? '已从本次演示交付中带入。' : '请输入受控渠道交付给你的演示凭据。') +
        field('new-password', '新密码', '', 'password', '仅使用演示值 ' + resetPassword + '。') +
        field('confirm-password', '确认新密码', '', 'password') + submit('设置新密码')) +
      `<div class="button-row">${button('重新申请恢复', 'FORGOT')}${navButton('返回登录', 'login', 'auth')}
      ${direct ? action('expire-reset', '体验凭据过期') : ''}</div>`);
  }

  function adminRecovery() {
    if (!AuthModel.admin(state)) return null;
    if (!resetRequest || resetRequest.kind !== 'admin' || resetRequest.used) return card('核验账号恢复申请',
      '此处仅处理受控恢复。由管理员在独立渠道核实申请人的身份。', action('sample-request', '载入待处理演示申请') + navButton('返回用户管理', 'users', 'admin'));
    const description = resetRequest.approved ? '核验完成，待交付一次性重置凭据。' : '尚未核验。核验前不会签发重置凭据。';
    return card('核验账号恢复申请', description, row('申请账号', identity[resetRequest.receiver], '') +
      (resetRequest.approved ? action('handoff', '切换至申请人体验受控交付', true) :
        form('approve', '<label class="check"><input name="operator-check" type="checkbox" required>已通过独立渠道核对申请人身份（演示）</label>' +
          field('factor', '管理员验证器动态码', '', 'text', '请使用演示码 ' + totpCode + '。') + submit('核验并签发一次性重置凭据'))) +
      navButton('返回用户管理', 'users', 'admin'));
  }

  function overviewPage() {
    const records = grants();
    const methods = loginSources().filter(source => state.bindings.includes(bindingKey(source))).map(source => source.name);
    if (state.passwordUsable) methods.unshift('密码');
    const securityTitle = state.mfaEnrolled ? '双重验证已开启' : '双重验证待开启';
    const securityCopy = state.mfaEnrolled ? (profile().codes.size ? '使用密码或第三方账号登录后，还需验证你的身份。' : '验证器已启用，建议补充一次性恢复码。') : '用验证器为你的登录添加第二步身份检查。';
    const shortcut = (pageName, icon, label, detail, value) =>
      `<button type="button" data-action="NAV" data-page="${pageName}" data-area="account" class="acct-summary">
        <span class="acct-summary-icon">${glyph(icon,21)}</span><span class="acct-summary-copy"><strong>${label}</strong><small>${esc(detail)}</small></span>
        <span class="acct-summary-value">${value}</span>${glyph('chevron-right',15)}</button>`;
    const displayName = state.displayName || (state.createdAccounts ? '' : people());
    return `<div class="acct-workspace acct-home">
      <header class="acct-security-card"><img class="acct-security-art" src="${atriumArt}" alt="">
        <div class="acct-security-copy"><h1>${displayName ? esc(displayName) + '的账号' : '我的账号'}</h1>
          <p class="acct-security-status">${glyph(state.mfaEnrolled?'shield-check':'shield',17)}${securityTitle}</p>
          <p class="acct-security-description">${securityCopy}</p>
          ${jump(state.mfaEnrolled?'安全设置':'设置验证器',state.mfaEnrolled?'security':'totp','acct-hero-link')}</div></header>
      <div class="acct-dashboard-bottom">
        <section class="acct-panel"><div class="acct-panel-head"><h2>已授权应用 <span>${records.length}</span></h2>${jump('查看全部','applications')}</div>
          ${records.length ? records.slice(0,3).map(app => appRow(app,true)).join('') : '<p class="acct-none">尚未授权任何应用。</p>'}</section>
        <section class="acct-panel acct-quick"><div class="acct-panel-head"><h2>登录与安全</h2></div>
          ${shortcut('connections','key-round','登录方式',methods.join('、') || '暂无绑定',methods.length+' 种')}
          ${shortcut('sessions','monitor-smartphone','登录设备',state.sessionCount>1?'当前设备及其他会话':'当前浏览器',state.sessionCount+' 台')}</section>
      </div>
      <section class="acct-panel acct-recent"><div class="acct-panel-head"><h2>最近活动</h2></div>${timeline()}</section>
    </div>`;
  }

  function timeline() {
    const rows = profile().activity.slice(0,4);
    if (!rows.length) return '<p class="acct-none">暂无安全活动。</p>';
    return `<ol class="acct-timeline">${rows.map(entry => `<li>
      <span class="acct-timeline-dot">${glyph(entry.kind,14)}</span>
      <div><strong>${esc(entry.text)}</strong><small>${esc(entry.detail)}</small></div>
      <time datetime="${new Date(entry.at).toISOString()}">${esc(eventTime(entry.at))}</time></li>`).join('')}</ol>`;
  }

  function appRow(app, compact) {
    return `<button class="acct-app-row${compact?' acct-app-compact':''}" type="button" data-account-action="app-detail" data-account-id="${app.id}" aria-label="查看${esc(app.name)}的授权">
      ${mark(app,true)}<span class="acct-app-name"><strong>${esc(app.name)}</strong><small>${esc(compact?app.summary:app.owner)}</small></span>
      ${compact ? '' : `<span class="acct-app-permissions">${app.scopes.length} 项权限</span><time class="acct-app-time">${esc(eventTime(app.lastUsed))}</time>`}
      <span class="acct-chevron">${glyph('chevron-right',16) || '›'}</span></button>`;
  }

  function filteredGrants() {
    const query = (transient.query || '').trim().toLocaleLowerCase();
    return grants().filter(app => [app.name,app.owner,app.summary,...app.scopes].join(' ').toLocaleLowerCase().includes(query));
  }
  function appListing() {
    const rows = filteredGrants();
    return rows.length ? rows.map(app=>appRow(app,false)).join('') :
      `<div class="acct-empty">${glyph('search',23)}<strong>${transient.query?'没有匹配的应用':'尚未授权任何应用'}</strong>
      <p>${transient.query?'可以搜索应用名称、发布者或权限。':'使用本账号授权的应用会显示在这里。'}</p>
      ${transient.query?action('clear-query','清空搜索'):''}</div>`;
  }
  function applicationsPage() {
    const selected = grants().find(app => app.id === transient.app);
    if (selected) return applicationDetail(selected);
    return `<div class="acct-workspace">${heading('已授权应用','查看哪些应用可以访问你的账号，并管理已授予的权限。')}
      <section class="acct-panel acct-directory"><div class="acct-panel-head"><h2>应用列表 <span>${grants().length}</span></h2>
        <label class="acct-search">${glyph('search',16)}<input type="search" data-acct-search autocomplete="off" placeholder="搜索应用或发布者" aria-label="搜索已授权应用" value="${esc(transient.query || '')}"></label></div>
        <div class="acct-list-label"><span>应用与发布者</span><span>已授权范围</span><span>最近使用</span></div>
        <div data-acct-results>${appListing()}</div></section></div>`;
  }
  function applicationDetail(app) {
    const scopes = app.scopes.map(scope => `<li><span class="acct-check-icon">${glyph('check',15) || '✓'}</span>
      <div><strong>${esc(scopeLabels[scope]?.[0] || scope)}</strong><small>${esc(scopeLabels[scope]?.[1] || '')}</small></div><code>${esc(scope)}</code></li>`).join('');
    return `<div class="acct-workspace"><button type="button" class="acct-back" data-account-action="app-back">‹ 返回已授权应用</button>
      <header class="acct-detail-head">${mark(app)}<div><h1 tabindex="-1">${esc(app.name)}</h1><p>${esc(app.owner)} · ${esc(app.summary)}</p></div></header>
      <div class="acct-detail-grid"><section class="acct-panel"><div class="acct-panel-head"><h2>已授权权限</h2></div><ul class="acct-permission-list">${scopes}</ul></section>
      <section class="acct-panel"><div class="acct-panel-head"><h2>授权信息</h2></div><dl class="acct-metadata">
        <dt>发布者</dt><dd>${esc(app.owner)}</dd><dt>应用域名</dt><dd>${esc(app.callback)}</dd>
        <dt>首次授权</dt><dd>${shortDate(app.granted)}</dd><dt>最近使用</dt><dd>${eventTime(app.lastUsed)}</dd></dl></section></div>
      <section class="acct-danger"><div><h2>${transient.revoke?'确认撤销此应用？':'撤销授权'}</h2>
        <p>${transient.revoke ? esc(app.name)+' 的现有令牌、未完成的授权码与授权同意将失效。应用保存的数据须在应用内管理。' : '撤销后，此应用须重新取得你的同意才能继续访问。'}</p></div>
        <div class="acct-actions">${transient.revoke ? action('cancel-app-revoke','保留授权') + action('confirm-app-revoke','确认撤销') : action('ask-app-revoke','撤销授权')}</div></section></div>`;
  }

  function devicesPage() {
    const devices = [
      {icon:'monitor', name:'Windows 电脑', browser:'Chrome', location:'上海', stamp:'正在使用'},
      {icon:'smartphone', name:'iPhone',browser:'Safari',location:'上海',stamp:eventTime(since(196*minute))}
    ].slice(0, state.sessionCount);
    const rows = devices.map((item,index)=>`<div class="acct-item"><span class="acct-item-icon">${glyph(item.icon,22)}</span>
      <div><strong>${item.name}</strong><small>${item.browser} · ${item.location} · ${item.stamp}</small></div>
      ${index===0?'<span class="acct-chip">当前设备</span>':''}</div>`).join('');
    return `<div class="acct-workspace">${heading('登录设备','查看当前账号仍然有效的本系统登录会话。')}
      <section class="acct-panel"><div class="acct-panel-head"><h2>活跃设备 <span>${state.sessionCount}</span></h2></div>${rows || '<p class="acct-none">暂无活跃设备。</p>'}</section>
      <section class="acct-panel acct-settings-list">${row('退出当前设备','结束当前浏览器的本系统会话。',button('退出当前设备','LOGOUT'))}
      ${row('退出所有设备','全部本地会话、令牌及未兑换授权码将失效。',button('退出所有设备','SENSITIVE',{intent:'logout-all'}))}</section></div>`;
  }

  function connectionsPage() {
    const sources = loginSources();
    const available = new Map(sources.map(source => [bindingKey(source), source]));
    const keys = new Set([...available.keys(), ...state.bindings]);
    const rows = [...keys].map(key => {
      const source = available.get(key);
      const name = source?.name || providerLabels.get(key) || key;
      const kind = source?.kind || (['Google','GitHub'].includes(key) ? key : 'OIDC');
      const bound = state.bindings.includes(key);
      const status = bound ? (source ? '已绑定，可以用于登录' : '已绑定，当前登录来源未启用') : '尚未绑定';
      return `<div class="acct-item"><span class="acct-item-icon">${socialMark(kind)}</span><div><strong>${esc(name)}</strong>
        <small>${status}</small></div><button type="button" data-account-action="manage-provider" data-account-id="${esc(key)}">${bound?'解绑':'绑定'} ${esc(name)}</button></div>`;
    }).join('') || '<p class="acct-none">当前没有可绑定的第三方登录方式。</p>';
    const manage = transient.provider;
    const manageLabel = available.get(manage)?.name || providerLabels.get(manage) || manage;
    const bound = state.bindings.includes(manage);
    const offlineGuard = !state.passwordUsable && !state.bindings.some(key => key !== manage && available.has(key));
    const proof = state.mfaEnrolled ? field('proof','验证当前账号身份','','text','动态码演示值为 '+totpCode+'。') :
      '<label class="check"><input type="checkbox" required name="auth-proof">已重新验证当前登录方式（演示）</label>';
    const extra = manage ? `<section class="acct-panel acct-confirm"><h2>${bound?'解绑':'绑定'} ${esc(manageLabel)}</h2>
      <p>${bound?'解绑后，你的全部本地会话、令牌与未兑换授权码将失效。':'确认当前账号并验证外部身份后，才会绑定两者。'}</p>
      ${bound&&offlineGuard ? note('这是最后一种可用登录方式。绑定其他方式后再试。') :
        form('provider',proof + `<label class="check"><input type="checkbox" name="provider-checked" required>${bound?'已验证保留的其他登录方式可用':'已完成外部身份验证'}（演示）</label>` + submit(bound?'确认解绑并重新登录':'确认绑定'))}
      ${action('cancel-provider','取消')}</section>` : '';
    return `<div class="acct-workspace">${heading('登录方式','管理已绑定的外部身份，或使用本地密码登录。')}
      <section class="acct-panel"><div class="acct-panel-head"><h2>第三方身份</h2></div>${rows}</section>${extra}
      <section class="acct-panel acct-settings-list">${row('本地密码',state.passwordUsable?'已设置，可用于登录当前账号。':'当前账号没有本地密码。',jump('管理密码','change-password'))}</section></div>`;
  }

  function securityPage() {
    return '<div class="acct-workspace">'+heading('安全设置', '管理密码、验证器及账号恢复方式。') + '<section class="acct-panel acct-settings-list"><div class="acct-panel-head"><h2>身份验证</h2></div>' +
      row('登录密码', '修改或重置后须重新登录所有设备。', navButton('管理密码', 'change-password', 'account')) +
      row('验证器', state.mfaEnrolled ? '已启用' : '尚未启用', navButton('验证器设置', 'totp', 'account')) +
      row('一次性恢复码', '可生成新码并使旧码失效。', navButton('管理恢复码', 'recovery', 'account')) +
      '</section><section class="acct-panel acct-settings-list">'+row('账号删除', profile().deletePending ? '申请已提交，等待管理员处理。' : '提交后由管理员核验、停用并处置关联应用。', navButton('查看删除申请', 'delete-request', 'account')) + '</section></div>';
  }

  function changePasswordPage() {
    if (!state.passwordUsable) return card('管理密码', '此账号使用外部身份登录，未设本地密码。', navButton('返回安全设置', 'security', 'account'));
    return card('修改登录密码', '保存后，所有设备上的本地会话及凭据将失效。',
      form('change-password', field('password', '当前密码', '', 'password', '当前演示值为 ' + profile().password + '。') +
        field('new-password', '新密码', '', 'password', '请使用演示值 ' + (profile().password === resetPassword ? loginPassword : resetPassword) + '。') +
        field('confirm-password', '确认新密码', '', 'password') +
        (state.mfaEnrolled ? field('factor', '验证器动态码', '', 'text', '演示值为 ' + totpCode + '。') : '') + submit('保存并重新登录')) +
      navButton('取消', 'security', 'account'));
  }

  function deletePage() {
    if (profile().deletePending) return card('账号删除申请', '已提交，等待管理员处理。',
      note('申请阶段可以继续使用账号。管理员处理时先停用、撤销访问，并安排所拥有应用的处置。') + navButton('返回安全设置', 'security', 'account'));
    return card('申请删除账号', '管理员将在收到申请后核验。提交申请不会立即删除账号。',
      form('delete-request', '<label class="check"><input type="checkbox" name="ack" required>我了解将由管理员处理账号和关联应用。</label>' +
        submit('提交删除申请')) + navButton('取消', 'security', 'account'));
  }

  function page(s) {
    observe(s);
    if (s.area === 'admin' && s.page === 'account-recovery') return adminRecovery();
    if (s.area === 'auth') {
      const views = {login: loginPage, upstream: upstreamPage, register: () => registrationPage(false), external: () => registrationPage(true),
        verify: verifyPage, mfa: mfaPage, forgot: forgotPage, reset: resetPage, consent: consentPage, result: resultPage};
      return views[s.page]?.() ?? null;
    }
    if (s.area !== 'account') return null;
    if (s.page === 'totp') return totpPage();
    if (!AuthModel.known(s)) return null;
    const views = {overview: overviewPage, applications: applicationsPage, sessions: devicesPage, connections: connectionsPage,
      security: securityPage, recovery: recoveryPage, 'change-password': changePasswordPage, 'delete-request': deletePage};
    return views[s.page]?.() ?? null;
  }

  function report(formElement, name, message) {
    const target = formElement.elements.namedItem(name);
    target?.setAttribute('aria-invalid', 'true');
    formElement.querySelector('[data-account-error]').textContent = message;
    target?.focus();
  }

  function generateCodes() {
    const owner = profile();
    owner.generation++;
    const group = ['A', 'B', 'C'].map(suffix => 'DEMO-R' + owner.generation + '-' + suffix);
    owner.codes = new Set(group);
    return group;
  }

  function newRequest(receiver, kind) {
    resetRequest = {receiver, kind, number: nextRequest++, approved: false, delivered: false, used: false, expired: false};
  }

  function handleForm(el) {
    const inputs = new FormData(el);
    const value = name => String(inputs.get(name) ?? '').trim();
    const fail = (name, msg) => report(el, name, msg);
    if (state.service !== 'up') return fail('', '连接暂不可用，请恢复连接后重新操作。');
    switch (el.dataset.accountForm) {
      case 'provider': {
        if (!AuthModel.known(state) || state.area !== 'account' || state.page !== 'connections' || !transient.provider) return;
        if (state.mfaEnrolled ? value('proof') !== totpCode : !inputs.has('auth-proof')) return fail(state.mfaEnrolled?'proof':'auth-proof','请验证当前身份。');
        if (!inputs.has('provider-checked')) return fail('provider-checked','请完成外部身份或保留登录方式验证。');
        const source = transient.provider;
        const available = loginSources();
        const label = providerLabels.get(source) || source;
        if (state.bindings.includes(source)) {
          if (!state.passwordUsable && !available.some(item => bindingKey(item) !== source && state.bindings.includes(bindingKey(item)))) return fail('provider-checked','请先添加另一种登录方式。');
          state.bindings = state.bindings.filter(name => name !== source);
          return invalidateAccess('已解绑 '+label+'。请使用保留的方式重新登录。');
        }
        if (!available.some(item => bindingKey(item) === source)) return fail('provider-checked','此登录来源已停用，请重新选择。');
        state.bindings.push(source);
        delete transient.provider;
        return showNotice('已绑定 '+label+'，下次登录时可以使用。');
      }
      case 'login':
        if (value('login') !== sampleId() || value('password') !== profile().password) return fail('login', '账号或密码不匹配，请使用预填的演示账号与密码。');
        state.remember = state.actor !== 'admin' && inputs.has('remember');
        return dispatch({type:'LOGIN'});
      case 'signup': {
        const external = state.page === 'external';
        if (!external && (value('name') !== 'demo.new' || value('pass') !== loginPassword)) return fail('name', '请使用预填的演示用户名和密码。');
        if (state.mailPolicy === 'required' && value('email') !== 'demo.new@example.invalid') return fail('email', '请使用预填的演示邮箱。');
        return dispatch({type:external ? 'EXTERNAL_CREATE' : 'LOCAL_CREATE'});
      }
      case 'verify':
        if (value('code') !== 'MAIL-DEMO' || !state.draft) return fail('code', '验证码或开户上下文已失效，请重新发起注册。');
        return dispatch({type:'VERIFY_EMAIL'});
      case 'mfa':
        if (state.phase !== 'pending' || !state.mfaEnrolled) return fail('mfa', '本次登录已失效，请返回登录。');
        if (transient.useBackup) {
          if (!profile().codes.delete(value('mfa').toUpperCase())) return fail('mfa', '恢复码无效或已经使用，请换一枚未使用的恢复码。');
        } else if (value('mfa') !== totpCode) return fail('mfa', '动态码未通过，请检查演示值后重试。');
        return dispatch({type:'MFA'});
      case 'enroll': {
        if (state.phase !== 'pending' && !AuthModel.known(state)) return;
        const replace = state.mfaEnrolled;
        if (replace && value('old-factor') !== totpCode) return fail('old-factor', '请先验证当前身份。');
        if (value('new-factor') !== '760231') return fail('new-factor', '新设备动态码有误。原有设置仍然有效。');
        if (replace) {
          profile().codes.clear();
          return invalidateAccess('验证器已更换，旧恢复码与全部本地会话、令牌及授权码已失效。请重新登录。');
        }
        profile().codes.clear();
        dispatch({type:'ENROLL'});
        const resume = {area: state.area, page: state.page};
        go('recovery','account');
        transient.resume = resume;
        transient.visibleCodes = generateCodes();
        return render();
      }
      case 'generate':
        if (!AuthModel.known(state) || !state.mfaEnrolled) return;
        if (value('factor') !== totpCode) return fail('factor', '动态码未通过，原恢复码仍然有效。');
        transient.confirmCodes = false;
        transient.visibleCodes = generateCodes();
        return showNotice('新恢复码已生成，旧组全部失效。');
      case 'forgot':
        transient.requestNumber = null;
        if (value('login') === sampleId()) {
          newRequest(state.actor, state.mailPolicy === 'none' ? 'admin' : 'mail');
          transient.requestNumber = resetRequest.number;
        }
        transient.requested = true;
        return dispatch({type:'RECOVERY_SENT'});
      case 'approve':
        if (!AuthModel.admin(state) || !resetRequest || resetRequest.kind !== 'admin' || resetRequest.used) return;
        if (!inputs.has('operator-check') || value('factor') !== totpCode) return fail('factor', '请完成身份核验并输入管理员演示动态码。');
        resetRequest.approved = true;
        return showNotice('已核验申请人并签发一次性重置凭据。申请人仍须设置新密码并重新登录。');
      case 'reset':
        if (!resetRequest || resetRequest.receiver !== state.actor || resetRequest.used || resetRequest.expired || !resetRequest.delivered ||
            value('pin') !== samplePin + '-' + resetRequest.number) return fail('pin', '凭据无效、尚未交付、已过期或已被使用。请核对或重新申请。');
        if (value('new-password') !== resetPassword) return fail('new-password', '请输入提示中的演示新密码。');
        if (value('confirm-password') !== value('new-password')) return fail('confirm-password', '两次输入的密码不一致。');
        resetRequest.used = true;
        profile().password = resetPassword;
        state.passwordUsable = true;
        return invalidateAccess('密码已重置。全部本地会话、令牌和未兑换授权码已失效，二次验证要求保留。');
      case 'change-password': {
        if (!AuthModel.known(state) || !state.passwordUsable) return;
        const next = profile().password === resetPassword ? loginPassword : resetPassword;
        if (value('password') !== profile().password) return fail('password', '当前密码未通过验证。');
        if (value('new-password') !== next) return fail('new-password', '请输入提示中的演示新密码。');
        if (value('confirm-password') !== next) return fail('confirm-password', '两次输入的密码不一致。');
        if (state.mfaEnrolled && value('factor') !== totpCode) return fail('factor', '验证器动态码不匹配。');
        profile().password = next;
        if (resetRequest?.receiver === state.actor) resetRequest.used = true;
        return invalidateAccess('密码已修改。请在此设备和其他设备上使用新密码重新登录。');
      }
      case 'delete-request':
        if (!AuthModel.known(state) || !inputs.has('ack')) return;
        profile().deletePending = true;
        return showNotice('已提交账号删除申请，等待管理员处理。');
    }
  }

  function handleClick(key, id) {
    if (state.service !== 'up') return showNotice('服务暂不可用。请在恢复连接后重新发起操作。');
    switch (key) {
      case 'start-upstream':
        if (state.area !== 'auth' || state.page !== 'login') return;
        if (!loginSources().some(source => source.id === id)) return showNotice('该登录方式已停用，请选择其他方式。');
        upstreamAttempt = id;
        go('upstream','auth');
        return document.querySelector('.acct-upstream h1')?.focus({preventScroll:true});
      case 'cancel-upstream':
        if (state.area !== 'auth' || state.page !== 'upstream') return;
        upstreamAttempt = null;
        return go('login','auth','已返回登录页，可重新选择登录方式。');
      case 'finish-upstream': {
        if (state.area !== 'auth' || state.page !== 'upstream') return;
        const source = loginSources().find(item => item.id === upstreamAttempt);
        upstreamAttempt = null;
        if (!source) return go('login','auth','该登录方式已停用或请求已失效，请重新选择。');
        return dispatch({type:'UPSTREAM',registrationId:source.id,provider:bindingKey(source)});
      }
      case 'app-detail':
        if (!AuthModel.known(state) || !grants().some(app => app.id === id)) return;
        if (state.page !== 'applications') go('applications','account');
        transient.app = id;
        transient.revoke = false;
        render();
        return document.querySelector('.acct-detail-head h1')?.focus();
      case 'app-back':
        transient.app = null;
        transient.revoke = false;
        break;
      case 'clear-query':
        transient.query = '';
        render();
        return document.querySelector('[data-acct-search]')?.focus();
      case 'ask-app-revoke':
      case 'cancel-app-revoke':
        transient.revoke = key === 'ask-app-revoke';
        render();
        return document.querySelector(transient.revoke?'[data-account-action=cancel-app-revoke]':'[data-account-action=ask-app-revoke]')?.focus();
      case 'confirm-app-revoke': {
        if (!AuthModel.known(state) || !transient.revoke || !grants().some(app=>app.id===transient.app)) return;
        const app = transient.app;
        transient.app = null;
        transient.revoke = false;
        if (app === 'workspace') {
          state = AuthModel.reduce(state,{type:'SENSITIVE',intent:'revoke'});
          return dispatch({type:'CONFIRM'});
        }
        delete profile().grants[app];
        addActivity('apps','撤销'+catalog[app].name+'授权','已授权应用');
        return showNotice('已撤销'+catalog[app].name+'的授权。');
      }
      case 'manage-provider':
        if (!AuthModel.known(state) || state.area !== 'account' || state.page !== 'connections') return;
        if (!state.bindings.includes(id) && !loginSources().some(item => bindingKey(item) === id)) return;
        transient.provider = id; break;
      case 'cancel-provider': delete transient.provider; break;
      case 'change-factor': transient.useBackup = !transient.useBackup; break;
      case 'factor-help': transient.factorHelp = true; break;
      case 'start-replace': transient.replace = true; break;
      case 'start-codes': transient.confirmCodes = true; break;
      case 'cancel-codes': transient.confirmCodes = false; break;
      case 'hide-codes': {
        const resume = transient.resume;
        delete transient.visibleCodes;
        delete transient.resume;
        if (resume) return go(resume.page, resume.area);
        return showNotice('已关闭一次性展示。此页只保留可用数量。');
      }
      case 'resend':
        return showNotice(state.draft ? '已模拟重发验证说明。请使用页面中的演示码。' : '本次开户上下文已失效，请重新发起注册。');
      case 'mail-link':
        if (state.mailPolicy !== 'required' || resetRequest?.kind !== 'mail' ||
            resetRequest.receiver !== state.actor || resetRequest.number !== transient.requestNumber ||
            resetRequest.used || resetRequest.expired) return showNotice('演示邮箱没有可用的重置说明。');
        resetRequest.delivered = true;
        return go('reset', 'auth');
      case 'expire-reset':
        if (resetRequest?.receiver !== state.actor || !resetRequest.delivered) return;
        resetRequest.expired = true;
        return showNotice('一次性重置凭据已过期。请重新申请恢复。');
      case 'sample-request':
        if (!AuthModel.admin(state)) return;
        newRequest('member', 'admin');
        return showNotice('已载入普通用户的待核验演示申请。');
      case 'handoff':
        if (!AuthModel.admin(state) || resetRequest?.kind !== 'admin' || !resetRequest.approved || resetRequest.used) return;
        resetRequest.delivered = true;
        state = {...AuthModel.initial(), actor: resetRequest.receiver, mailPolicy: 'none', authRequest: false};
        return go('reset', 'auth', '当前为收到一次性凭据的演示申请人，尚未登录。');
    }
    render();
  }

  document.addEventListener('submit', event => {
    const el = event.target.closest('form[data-account-form]');
    if (!el) return;
    event.preventDefault();
    handleForm(el);
  });
  document.addEventListener('click', event => {
    const el = event.target.closest('[data-account-action]');
    if (el && !el.disabled) handleClick(el.dataset.accountAction,el.dataset.accountId);
  });
  document.addEventListener('input',event=>{
    if (!event.target.matches('[data-acct-search]') || state.page !== 'applications') return;
    transient.query = event.target.value;
    const results = document.querySelector('[data-acct-results]');
    if (results) results.innerHTML = appListing();
  });
  return {page, observe, reset};
})();
