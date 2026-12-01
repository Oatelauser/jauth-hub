/* 交互原型使用固定的演示输入，所有账号状态只存在当前页面内存中。 */
window.reviewAccount = (() => {
  'use strict';

  const loginPassword = 'Demo-only-01';
  const resetPassword = 'Demo-only-02';
  const totpCode = '240681';
  const samplePin = 'DEMO-RESET';
  const identity = {
    member: 'demo.user@example.invalid', developer: 'demo.dev@example.invalid',
    admin: 'demo.admin@example.invalid'
  };
  let profiles = new Map();
  let lastRoute = '';
  let transient = {};
  let resetRequest = null;
  let nextRequest = 1;

  function profile(actor = state.actor) {
    if (!profiles.has(actor)) profiles.set(actor, {
      password: loginPassword, generation: 0, codes: new Set(['DEMO-R0-A']), deletePending: false
    });
    return profiles.get(actor);
  }

  function reset() {
    profiles = new Map();
    resetRequest = null;
    nextRequest = 1;
    lastRoute = '';
    transient = {};
  }

  function observe(s) {
    const route = [s.actor, s.area, s.page].join('/');
    if (lastRoute !== route) {
      transient = {};
      lastRoute = route;
    }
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
  const card = (heading, description, content) =>
    `<div class="card auth-card">${title(heading, description)}${content}</div>`;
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
    return card('登录你的账号', '使用本系统账号，或选择已绑定的外部账号。',
      form('login', field('login', '账号', sampleId()) +
        field('password', '密码', profile().password, 'password', '字段已填入演示凭据，请勿填写真实账号或密码。') +
        remember + submit('登录')) +
      `<div class="divider">其他登录方式</div><div class="stack">
       ${['GitHub', 'Google', '系统 A'].map(provider => button('使用 ' + provider + ' 登录', 'UPSTREAM', {provider})).join('')}</div>
       <div class="button-row">${button('忘记密码', 'FORGOT')}${state.localSignup ? navButton('注册账号', 'register', 'auth') : ''}</div>`);
  }

  function registrationPage(external) {
    const enabled = external ? state.externalSignup : state.localSignup;
    const label = external ? '在本系统创建账号' : '注册账号';
    const back = navButton('返回登录', 'login', 'auth');
    if (!enabled) return card(label, '当前部署已关闭此类开户。',
      note('如已有账号，请使用已绑定的登录方式；如需开户，请联系部署管理员。') + back);
    if (external && !state.externalPending) return card(label, '先使用外部账号登录，再确认开户。', back);
    const upstream = external ? note(`已确认来自 ${esc(state.provider)} 的演示身份。创建后，账号与权限由本系统独立管理。`) : '';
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

  function securityPage() {
    return title('安全设置', '管理密码、验证器、恢复方式和账号状态。') + '<div class="card">' +
      row('登录密码', '修改或重置后须重新登录所有设备。', navButton('管理密码', 'change-password', 'account')) +
      row('验证器', state.mfaEnrolled ? '已启用' : '尚未启用', navButton('验证器设置', 'totp', 'account')) +
      row('一次性恢复码', '可生成新码并使旧码失效。', navButton('管理恢复码', 'recovery', 'account')) +
      row('账号删除', profile().deletePending ? '申请已提交，等待管理员处理。' : '提交后由管理员核验、停用并处置关联应用。', navButton('查看删除申请', 'delete-request', 'account')) + '</div>';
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
      const views = {login: loginPage, register: () => registrationPage(false), external: () => registrationPage(true),
        verify: verifyPage, mfa: mfaPage, forgot: forgotPage, reset: resetPage};
      return views[s.page]?.() ?? null;
    }
    if (s.area !== 'account') return null;
    if (s.page === 'totp') return totpPage();
    if (!AuthModel.known(s)) return null;
    const views = {security: securityPage, recovery: recoveryPage, 'change-password': changePasswordPage, 'delete-request': deletePage};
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

  function handleClick(key) {
    if (state.service !== 'up') return showNotice('服务暂不可用。请在恢复连接后重新发起操作。');
    switch (key) {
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
    if (el && !el.disabled) handleClick(el.dataset.accountAction);
  });
  return {page, observe, reset};
})();
